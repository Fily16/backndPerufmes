package org.example.backendbvaberiaperfumes.service;

import org.example.backendbvaberiaperfumes.dto.ReviewRequest;
import org.example.backendbvaberiaperfumes.model.*;
import org.example.backendbvaberiaperfumes.repository.OrderRepository;
import org.example.backendbvaberiaperfumes.repository.ReviewRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Opiniones de compradores: solo entra quien demuestra un pedido entregado, y solo se ve lo que el panel publica. */
@Service
public class ReviewService {

    /** Dato que falta o no vale; {@code field} es el campo que la web marca. */
    public static class InvalidReview extends RuntimeException {
        public final String field;
        InvalidReview(String field, String message) { super(message); this.field = field; }
    }

    /** El pedido es suyo, pero ahora no puede opinar. {@code code}: NO_ENTREGADO | YA_OPINO. */
    public static class NotNow extends RuntimeException {
        public final String code;
        public NotNow(String code, String message) { super(message); this.code = code; }
    }

    /** Codigo inexistente o celular equivocado: quien llama responde lo mismo en los dos casos. */
    public static class NotYours extends RuntimeException {}

    public record PublicReview(Long id, String name, String place, String month, String bought, int rating, String text,
                               String reply, String productSlug, Long productId) {}

    public record Published(Double average, int count, Map<Integer, Long> stars, List<PublicReview> reviews) {}

    /**
     * No hay un estado «entregado» por pedido. Estos son los ultimos: PAGADO (por encargo, pago final hecho) y VERIFICADO
     * (en stock, aceptado; o pago completo). Un pedido por encargo con saldo pendiente todavia no opina.
     */
    private static final Set<String> DONE = Set.of("PAGADO", "VERIFICADO");
    private static final Set<String> HIDE_REASONS = Set.of("INSULTOS", "DATOS_PERSONALES", "NO_ES_DE_LA_COMPRA");
    private static final Set<String> PARTICLES = Set.of("de", "del", "la", "las", "los", "y");
    private static final int MAX_TEXT = 600, MAX_LIST = 100;

    private final ReviewRepository repo;
    private final OrderRepository orders;

    public ReviewService(ReviewRepository repo, OrderRepository orders) {
        this.repo = repo;
        this.orders = orders;
    }

    @Transactional
    public Review write(ReviewRequest r) {
        if (r.rating() == null || r.rating() < 1 || r.rating() > 5) throw new InvalidReview("rating", "Elige de 1 a 5 estrellas.");
        String text = clean(r.text());
        if (text.length() < 10) throw new InvalidReview("text", "Cuéntanos un poco más: mínimo 10 letras.");
        if (text.length() > MAX_TEXT) throw new InvalidReview("text", "Tu opinión es muy larga: máximo " + MAX_TEXT + " letras.");
        if (clean(r.orderCode()).isEmpty()) throw new InvalidReview("orderCode", "Escribe el código de tu pedido.");
        String phone = phone(r.phone());
        if (phone.isEmpty()) throw new InvalidReview("phone", "Escribe el celular con el que compraste.");

        Order order = orders.findByOrderCode(r.orderCode().trim().toUpperCase(Locale.ROOT)).orElseThrow(NotYours::new);
        if (!phone.equals(phone(order.getClientPhone()))) throw new NotYours();
        if (!DONE.contains(order.getPaymentStatus())) {
            throw new NotNow("NO_ENTREGADO", "Podrás dejar tu opinión cuando tu pedido esté entregado y pagado.");
        }

        Review review = new Review();
        String slug = clean(r.productSlug());
        if (!slug.isEmpty()) {
            OrderBeautyItem line = order.getBeautyItems().stream().filter(b -> b.getSlug().equals(slug)).findFirst()
                    .orElseThrow(() -> new InvalidReview("productSlug", "Ese producto no está en tu pedido."));
            review.setProductSlug(slug);
            review.setTarget("belleza:" + slug);
            review.setBought(line.getProductName());
        } else if (r.productId() != null) {
            Product p = order.getItems().stream().map(OrderItem::getProduct).filter(x -> x.getId().equals(r.productId())).findFirst()
                    .orElseThrow(() -> new InvalidReview("productId", "Ese producto no está en tu pedido."));
            review.setProductId(p.getId());
            review.setTarget("perfume:" + p.getId());
            review.setBought(label(p));
        } else {
            review.setTarget("tienda");
            review.setBought(summary(order));
        }
        review.setBought(cut(review.getBought(), 400));

        for (Review old : repo.findByOrderId(order.getId())) {
            // Tras fusionar perfumes el productId cambia y el target no: se miran los dos.
            boolean same = old.getTarget().equals(review.getTarget())
                    || review.getProductId() != null && review.getProductId().equals(old.getProductId());
            if (!same) continue;
            if (old.getRating() == r.rating() && old.getText().equals(text)) return old; // la web reintento
            throw alreadyWritten();
        }
        review.setOrderId(order.getId());
        review.setOrderCode(order.getOrderCode());
        review.setRating(r.rating());
        review.setText(text);
        String chosen = shortName(r.displayName());
        review.setName(cut(chosen.isEmpty() ? Optional.of(shortName(order.getClientName())).filter(n -> !n.isEmpty()).orElse("Cliente") : chosen, 60));
        review.setPlace(cut(place(order), 60));
        review.setCreatedAt(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        return repo.saveAndFlush(review);
    }

    public static NotNow alreadyWritten() {
        return new NotNow("YA_OPINO", "Ya recibimos tu opinión sobre esta compra. Gracias.");
    }

    public Published ofSlug(String slug) { return published(repo.findByStatusAndProductSlugOrderByCreatedAtDescIdDesc(Review.PUBLISHED, slug)); }
    public Published ofProduct(Long id) { return published(repo.findByStatusAndProductIdOrderByCreatedAtDescIdDesc(Review.PUBLISHED, id)); }
    /** Todas las publicadas: de la tienda y de cada producto. */
    public Published all() { return published(repo.findByStatusOrderByCreatedAtDescIdDesc(Review.PUBLISHED)); }

    /** El promedio sale de todas las publicadas, aunque la lista se corte. */
    private static Published published(List<Review> list) {
        Map<Integer, Long> stars = new LinkedHashMap<>();
        for (int s = 5; s >= 1; s--) { int n = s; stars.put(s, list.stream().filter(r -> r.getRating() == n).count()); }
        Double average = list.isEmpty() ? null : Math.round(list.stream().mapToInt(Review::getRating).average().orElseThrow() * 10) / 10.0;
        return new Published(average, list.size(), stars, list.stream().limit(MAX_LIST).map(r -> new PublicReview(r.getId(), r.getName(), r.getPlace(),
                YearMonth.from(r.getCreatedAt().atZone(Claim.LIMA)).toString(), r.getBought(), r.getRating(), r.getText(), r.getReply(),
                r.getProductSlug(), r.getProductId())).toList());
    }

    // --- Panel ---

    public List<Review> forPanel() { return repo.findAllByOrderByCreatedAtDescIdDesc(); }
    public long pending() { return repo.countByStatus(Review.PENDING); }

    public Review publish(Long id) {
        Review r = find(id);
        r.setStatus(Review.PUBLISHED);
        r.setHideReason(null);
        return repo.save(r);
    }

    /** Solo por estos motivos: esconder una opinion porque es mala enganaria a los compradores. */
    public Review hide(Long id, String reason) {
        if (reason == null || !HIDE_REASONS.contains(reason)) throw new InvalidReview("reason", "Elige el motivo para ocultarla.");
        Review r = find(id);
        r.setStatus(Review.HIDDEN);
        r.setHideReason(reason);
        return repo.save(r);
    }

    /** Respuesta de la tienda; vacia la quita. */
    public Review reply(Long id, String text) {
        String t = clean(text);
        if (t.length() > MAX_TEXT) throw new InvalidReview("text", "La respuesta es muy larga: máximo " + MAX_TEXT + " letras.");
        Review r = find(id);
        r.setReply(t.isEmpty() ? null : t);
        return repo.save(r);
    }

    private Review find(Long id) { return repo.findById(id).orElseThrow(NoSuchElementException::new); }

    // --- Lo que se muestra ---

    /** «Ana Maria Perez Soto» -> «Ana P.»: nunca sale un nombre completo, tampoco el que escriba el cliente. */
    static String shortName(String full) {
        List<String> words = Arrays.stream((full == null ? "" : full).split("[^\\p{L}\\p{M}'-]+"))
                .filter(w -> w.codePoints().anyMatch(Character::isLetter) && !PARTICLES.contains(w.toLowerCase(Locale.ROOT))).toList();
        if (words.isEmpty()) return "";
        String first = capital(words.get(0));
        // Con cuatro palabras o mas suelen ser dos nombres y dos apellidos.
        return words.size() == 1 ? first : first + " " + capital(words.get(words.size() >= 4 ? 2 : 1)).charAt(0) + ".";
    }

    private static String place(Order o) {
        if ("LIMA".equalsIgnoreCase(o.getDeliveryMethod())) return "Lima";
        String d = clean(o.getShippingDepartment());
        return d.isEmpty() ? null : Arrays.stream(d.split(" "))
                .map(w -> PARTICLES.contains(w.toLowerCase(Locale.ROOT)) && !d.toLowerCase(Locale.ROOT).startsWith(w.toLowerCase(Locale.ROOT)) ? w.toLowerCase(Locale.ROOT) : capital(w))
                .collect(Collectors.joining(" "));
    }

    private static String summary(Order o) {
        List<String> all = Stream.of(o.getBeautyItems().stream().map(OrderBeautyItem::getProductName),
                o.getItems().stream().map(i -> label(i.getProduct())), o.getPromos().stream().map(OrderPromo::getPromoName)).flatMap(s -> s).toList();
        return all.isEmpty() ? "Pedido en Nurevia" : all.get(0) + (all.size() > 1 ? " y " + (all.size() - 1) + " más" : "");
    }

    private static String label(Product p) { return clean((p.getBrand() == null ? "" : p.getBrand()) + " " + p.getName()); }
    private static String capital(String w) { return w.substring(0, 1).toUpperCase(Locale.ROOT) + w.substring(1).toLowerCase(Locale.ROOT); }
    private static String cut(String s, int max) { return s == null || s.length() <= max ? s : s.substring(0, max); }
    /** Un solo parrafo, sin caracteres invisibles. */
    private static String clean(String s) { return s == null ? "" : s.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").trim(); }
    /** Ultimos 9 digitos: con o sin +51 es el mismo celular. */
    private static String phone(String s) {
        String d = s == null ? "" : s.replaceAll("\\D", "");
        return d.length() > 9 ? d.substring(d.length() - 9) : d;
    }
}
