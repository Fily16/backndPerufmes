package org.example.backendbvaberiaperfumes.service;

import jakarta.persistence.EntityManager;
import org.example.backendbvaberiaperfumes.dto.ClaimRequest;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.repository.ClaimRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Libro de Reclamaciones virtual. Obligatorio solo lo que la norma pide como minimo (art. 5: nombre, documento,
 * domicilio o correo, y detalle): exigir mas seria poner trabas a quien reclama.
 */
@Service
public class ClaimService {

    /** Dato que falta o no vale; {@code field} es el nombre del campo para que la web lo marque. */
    public static class InvalidClaim extends RuntimeException {
        public final String field;
        InvalidClaim(String field, String message) { super(message); this.field = field; }
    }

    private static final String EMAIL = "[^\\s@<>,;\"]+@[^\\s@<>,;\"]+\\.[^\\s@<>,;\"]{2,}";

    private final ClaimRepository repo;
    private final EmailService email;
    private final EntityManager em;

    public ClaimService(ClaimRepository repo, EmailService email, EntityManager em) {
        this.repo = repo;
        this.email = email;
        this.em = em;
    }

    /** Hoja ya guardada con esta clave de envio (reintento de la web), o null. */
    public Claim findRepeated(String requestKey) {
        String key = key(requestKey);
        return key == null ? null : repo.findByRequestKey(key).orElse(null);
    }

    public List<Claim> all() { return repo.findAllByOrderBySheetNumberDesc(); }

    /** Valida, numera y guarda. Despues avisa por correo: si el correo falla, la hoja ya esta guardada. */
    public Claim register(ClaimRequest r) {
        Claim saved;
        synchronized (this) {
            // Dos envios iguales a la vez (doble toque): el segundo recibe la misma hoja, sin otro correo.
            Claim repeated = findRepeated(r.requestKey());
            if (repeated != null) return repeated;
            saved = save(r);
        }
        try {
            email.sendClaim(saved);
        } catch (RuntimeException e) {
            System.err.println("[Libro] Hoja " + saved.getCode() + " guardada, pero no salio el correo: " + e.getClass().getSimpleName());
        }
        return saved;
    }

    /** Se llama de a uno para que el correlativo no salte; si otra instancia toma el numero, se prueba con el siguiente. */
    private Claim save(ClaimRequest r) {
        for (int attempt = 1; ; attempt++) {
            Claim c = build(r);
            c.setSheetNumber(repo.lastNumber() + 1);
            try {
                return repo.saveAndFlush(c);
            } catch (DataIntegrityViolationException e) {
                em.clear();
                Claim repeated = findRepeated(r.requestKey());
                if (repeated != null) return repeated;
                if (attempt == 5) throw e;
            }
        }
    }

    private static Claim build(ClaimRequest r) {
        Claim c = new Claim();
        c.setCreatedAt(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        c.setRequestKey(key(r.requestKey()));
        // Sin marcar nada se atiende como reclamo (art. 6).
        c.setType(option("type", r.type(), "RECLAMO", Set.of("RECLAMO", "QUEJA")));
        c.setConsumerName(need("consumerName", text("consumerName", r.consumerName(), 150), "Escribe tu nombre completo."));
        c.setDocumentType(option("documentType", r.documentType(), "DNI", Set.of("DNI", "CE", "PASAPORTE")));
        c.setDocumentNumber(document(c.getDocumentType(), r.documentNumber()));
        c.setAddress(text("address", r.address(), 250));
        c.setPhone(phone("phone", r.phone()));
        c.setEmail(email("email", r.email()));
        c.setResponseChannel(option("responseChannel", r.responseChannel(), "CORREO", Set.of("CORREO", "CARTA")));
        if ("CARTA".equals(c.getResponseChannel())) need("address", c.getAddress(), "Escribe tu domicilio para enviarte la carta.");
        else need("email", c.getEmail(), "Escribe tu correo para responderte.");

        c.setMinor(Boolean.TRUE.equals(r.minor()));
        if (c.isMinor()) {
            c.setGuardianName(need("guardianName", text("guardianName", r.guardianName(), 150), "Escribe el nombre del padre, madre o representante."));
            c.setGuardianAddress(text("guardianAddress", r.guardianAddress(), 250));
            c.setGuardianPhone(phone("guardianPhone", r.guardianPhone()));
            c.setGuardianEmail(email("guardianEmail", r.guardianEmail()));
            if (c.getGuardianEmail() == null) need("guardianPhone", c.getGuardianPhone(), "Escribe el celular o el correo del representante.");
        }

        c.setItemType(option("itemType", r.itemType(), "PRODUCTO", Set.of("PRODUCTO", "SERVICIO")));
        c.setItemDescription(text("itemDescription", r.itemDescription(), 300));
        c.setOrderCode(text("orderCode", r.orderCode(), 30));
        Double amount = r.amountPen();
        if (amount != null && !(amount >= 0 && amount <= 1_000_000)) throw new InvalidClaim("amountPen", "Revisa el monto.");
        c.setAmountPen(amount == null ? null : Math.round(amount * 100) / 100.0);
        c.setDetail(need("detail", text("detail", r.detail(), 3000), "Cuéntanos qué pasó."));
        c.setRequest(text("request", r.request(), 1500));
        // En el libro virtual reemplaza a la firma.
        if (!Boolean.TRUE.equals(r.conformity())) throw new InvalidClaim("conformity", "Marca que estás conforme con lo que escribiste.");
        return c;
    }

    private static String text(String field, String value, int max) {
        if (value == null) return null;
        // Sin caracteres de control (Postgres rechaza el nulo); los saltos de linea se quedan.
        String s = value.replace("\r\n", "\n").replaceAll("[\\p{Cntrl}&&[^\n\t]]", "").trim();
        if (s.length() > max) throw new InvalidClaim(field, "El texto es muy largo: máximo " + max + " caracteres.");
        return s.isEmpty() ? null : s;
    }

    private static String need(String field, String value, String message) {
        if (value == null) throw new InvalidClaim(field, message);
        return value;
    }

    private static String option(String field, String value, String fallback, Set<String> allowed) {
        if (value == null || value.isBlank()) return fallback;
        String s = value.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(s)) throw new InvalidClaim(field, "Elige una de las opciones.");
        return s;
    }

    private static String document(String type, String value) {
        String s = value == null ? "" : value.replaceAll("[\\s.-]", "").toUpperCase(Locale.ROOT);
        if ("DNI".equals(type) && !s.matches("\\d{8}")) throw new InvalidClaim("documentNumber", "El DNI tiene 8 números.");
        if (!s.matches("[0-9A-Z]{5,15}")) throw new InvalidClaim("documentNumber", "Revisa el número de documento.");
        return s;
    }

    private static String phone(String field, String value) {
        String s = text(field, value, 20);
        if (s != null && !s.matches("\\+?[\\d ()-]{6,20}")) throw new InvalidClaim(field, "Revisa el número de teléfono.");
        return s;
    }

    private static String email(String field, String value) {
        String s = text(field, value, 150);
        if (s != null && !s.matches(EMAIL)) throw new InvalidClaim(field, "Revisa el correo.");
        return s;
    }

    private static String key(String value) {
        return value != null && value.matches("[A-Za-z0-9-]{16,64}") ? value : null;
    }
}
