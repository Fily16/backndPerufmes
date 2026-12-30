package org.example.backendbvaberiaperfumes.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.backendbvaberiaperfumes.model.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;

/**
 * Reparto en Lima y Callao: en qué distritos se puede pagar al recibir y desde qué monto el envío es gratis.
 * La lista (envios-lima.json) se GENERA desde envios.json de la web con herramientas/precios-servidor.mjs.
 */
@Service
public class DeliveryRates {

    private final boolean payOnDelivery;
    /** Distrito sin tildes ni mayúsculas → monto de belleza desde el que no paga envío. */
    private final Map<String, Double> freeFrom = new HashMap<>();
    /** Distrito → precio del envío. Vacío si la web no tiene precio fijo. */
    private final Map<String, Double> price = new HashMap<>();
    /** Precio a provincia hasta {@link #provinceUnits} unidades; null si no hay precio fijo. */
    private final Double provincePrice;
    private final int provinceUnits;

    @Autowired
    public DeliveryRates(ObjectMapper json) throws IOException { this(json, new ClassPathResource("envios-lima.json").getInputStream()); }

    DeliveryRates(ObjectMapper json, InputStream rates) throws IOException {
        try (InputStream in = rates) {
            JsonNode root = json.readTree(in);
            payOnDelivery = root.path("pagoAlRecibir").asBoolean(false);
            JsonNode province = root.path("provincia");
            // Igual que leerCostos() de la web: si falta un solo precio, no hay precio fijo para nadie.
            boolean fixed = root.path("precioFijo").asBoolean(false) && province.path("precio").asDouble(0) > 0;
            for (JsonNode range : root.path("rangos")) fixed &= range.path("precio").asDouble(0) > 0;
            provincePrice = fixed ? province.path("precio").asDouble() : null;
            provinceUnits = province.path("hastaUnidades").asInt(5);
            for (JsonNode range : root.path("rangos")) {
                double from = range.path("gratisDesde").asDouble(0);
                if (from <= 0) throw new IllegalStateException("envios-lima.json tiene un rango sin gratisDesde.");
                for (JsonNode d : range.path("distritos")) {
                    freeFrom.put(plain(d.asText()), from);
                    if (fixed) price.put(plain(d.asText()), range.path("precio").asDouble());
                }
            }
        }
        if (freeFrom.isEmpty()) throw new IllegalStateException("envios-lima.json no trae distritos.");
    }

    /**
     * Fija en el pedido el envío gratis y el pago al recibir. {@code asked}: lo que pidió el cliente; null = no lo dijo
     * (al sumar a un pedido conserva lo que ya tenía, si el destino lo sigue permitiendo).
     */
    public void applyTo(Order order, Boolean asked) {
        boolean beauty = !order.getBeautyItems().isEmpty();
        boolean lima = "LIMA".equalsIgnoreCase(order.getDeliveryMethod());
        Double from = lima ? freeFrom.get(plain(order.getShippingAddress())) : null;
        order.setFreeShipping(beauty && from != null && order.beautyTotal() >= from);

        // Por encargo solo cubre la belleza; con perfumes en stock (canal STOCK), todo el pedido.
        boolean covered = beauty || "STOCK".equals(order.getChannel());
        if (Boolean.TRUE.equals(asked)) {
            if (!payOnDelivery) throw new IllegalArgumentException("El pago al recibir no está disponible por ahora. Elige pagar antes del envío.");
            if (!covered) throw new IllegalArgumentException("Los perfumes por encargo no se pagan al recibir: se separan con un adelanto.");
            if (!lima) throw new IllegalArgumentException("El pago al recibir es solo en Lima y Callao. A provincia se paga antes del envío.");
            if (from == null) throw new IllegalArgumentException("En ese distrito no hay pago al recibir. Revisa el distrito o elige pagar antes del envío.");
        }
        boolean wants = asked != null ? asked : order.isPayOnDelivery();
        order.setPayOnDelivery(wants && payOnDelivery && covered && from != null);
    }

    /** Precio del envío: el mismo que la web muestra en la bolsa. {@code units}: todo lo que viaja, con los perfumes de cada pack. */
    public void priceShipping(Order order, int units) {
        String method = order.getDeliveryMethod() == null ? "" : order.getDeliveryMethod().toUpperCase(java.util.Locale.ROOT);
        order.setShippingPen(order.isFreeShipping() ? Double.valueOf(0) : switch (method) {
            case "LIMA" -> price.get(plain(order.getShippingAddress()));
            case "SHALOM", "PROVINCIA" -> units <= provinceUnits ? provincePrice : null;
            default -> null;
        });
    }

    /** Igual que normalizar() de la web: «Rímac » y «rimac» son el mismo distrito. */
    private static String plain(String s) {
        return s == null ? "" : Normalizer.normalize(s.toLowerCase(java.util.Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9]+", " ").trim();
    }
}
