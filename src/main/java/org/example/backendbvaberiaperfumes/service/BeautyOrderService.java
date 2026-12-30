package org.example.backendbvaberiaperfumes.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.backendbvaberiaperfumes.dto.OrderRequest;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.model.OrderBeautyItem;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Productos de belleza de un pedido. El precio lo pone SIEMPRE esta lista, nunca el navegador: según el total de
 * unidades de belleza del pedido (1 a 5, 6 a 11, 12 o más), todas las unidades pagan el precio de ese tramo.
 *
 * La lista (belleza-precios.json) se GENERA desde belleza.json de la web con herramientas/precios-servidor.mjs.
 */
@Service
public class BeautyOrderService {

    /** Mismo tope que la bolsa de la web. */
    public static final int MAX_UNITS = 120;

    /** Precios por unidad; null si el producto se consulta (no se puede pedir por la web). */
    public record Entry(String slug, String name, double[] prices) {}

    private final Map<String, Entry> list = new LinkedHashMap<>();

    public BeautyOrderService(ObjectMapper json) throws IOException {
        try (InputStream in = new ClassPathResource("belleza-precios.json").getInputStream()) {
            for (JsonNode p : json.readTree(in).path("productos")) {
                JsonNode pr = p.path("precios");
                double[] prices = pr.isMissingNode() ? null
                        : new double[]{ pr.path("desde1").asDouble(), pr.path("desde6").asDouble(), pr.path("desde12").asDouble() };
                Entry e = new Entry(p.path("slug").asText(), p.path("nombre").asText(), prices);
                boolean bad = e.slug().isBlank() || e.name().isBlank()
                        || prices != null && !(prices[2] > 0 && prices[1] >= prices[2] && prices[0] >= prices[1]);
                // Mejor no arrancar que cobrar mal: Render deja la versión anterior funcionando.
                if (bad || list.put(e.slug(), e) != null) {
                    throw new IllegalStateException("belleza-precios.json tiene un producto mal escrito: " + p);
                }
            }
        }
        if (list.isEmpty()) throw new IllegalStateException("belleza-precios.json no trae productos.");
    }

    public Map<String, Entry> priceList() { return java.util.Collections.unmodifiableMap(list); }

    public static boolean has(OrderRequest request) {
        return request.getBeautyItems() != null && !request.getBeautyItems().isEmpty();
    }

    /**
     * Agrega los renglones al pedido (sumando a los que ya tenía) y recalcula el precio con el total de unidades.
     * Un renglón ya congelado nunca sube de precio: si la lista subió después, conserva el que tenía.
     */
    public void addTo(Order order, List<OrderRequest.BeautyLineRequest> lines) {
        Map<String, Long> asked = new LinkedHashMap<>();
        for (OrderRequest.BeautyLineRequest l : lines) {
            Entry e = l == null || l.getSlug() == null ? null : list.get(l.getSlug());
            if (e == null) {
                throw new IllegalArgumentException("Uno de los productos de belleza ya no está a la venta. Actualiza la página y revisa tu bolsa.");
            }
            if (e.prices() == null) {
                throw new IllegalArgumentException(e.name() + " no se puede pedir por la web: consúltanos su precio por WhatsApp y quítalo de tu bolsa.");
            }
            if (l.getQuantity() == null || l.getQuantity() < 1) {
                throw new IllegalArgumentException("La cantidad de " + e.name() + " debe ser 1 o más.");
            }
            asked.merge(e.slug(), (long) l.getQuantity(), Long::sum);
        }

        long units = asked.values().stream().mapToLong(Long::longValue).sum()
                + order.getBeautyItems().stream().mapToLong(OrderBeautyItem::getQuantity).sum();
        if (units > MAX_UNITS) {
            throw new IllegalArgumentException("Un pedido lleva hasta " + MAX_UNITS + " unidades de belleza. Para más, escríbenos por WhatsApp.");
        }
        int tier = units >= 12 ? 2 : units >= 6 ? 1 : 0;

        // Lo que ya estaba: suma lo nuevo y baja al precio del tramo si le conviene.
        for (OrderBeautyItem it : order.getBeautyItems()) {
            Entry e = list.get(it.getSlug());
            long extra = asked.getOrDefault(it.getSlug(), 0L);
            asked.remove(it.getSlug());
            double price = e == null || e.prices() == null ? it.getUnitPricePen()
                    : Math.min(it.getUnitPricePen(), e.prices()[tier]);
            it.price((int) (it.getQuantity() + extra), price);
        }
        asked.forEach((slug, qty) -> {
            Entry e = list.get(slug);
            OrderBeautyItem it = new OrderBeautyItem(order, slug);
            it.setProductName(e.name());
            it.price(qty.intValue(), e.prices()[tier]);
            order.getBeautyItems().add(it);
        });
    }
}
