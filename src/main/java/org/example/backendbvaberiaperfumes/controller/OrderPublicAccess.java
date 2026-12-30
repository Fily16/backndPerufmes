package org.example.backendbvaberiaperfumes.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.repository.OrderRepository;
import org.example.backendbvaberiaperfumes.util.Phones;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lo que un visitante SIN sesion del panel puede ver de un pedido, y cuantas veces puede probar codigos. El codigo es
 * correlativo (AS-0001, AS-0002...): sin esto, recorrerlos daba DNI, telefonos y direcciones de todos los clientes.
 */
@Component
public class OrderPublicAccess {

    /** Celular del pedido en la consulta por codigo: cabecera y no URL, para que no quede en los registros. */
    public static final String PHONE_HEADER = "X-Order-Phone";

    // Listas de lo permitido: un campo nuevo del pedido no sale al publico hasta agregarlo aqui.
    private static final List<String> FIELDS = List.of("id", "orderCode", "channel", "paymentStatus", "totalPen",
            "depositAmountPen", "remainingPen", "items", "promos", "beautyItems", "payOnDelivery", "freeShipping", "shippingPen", "createdAt");
    private static final Map<String, List<String>> LINE_FIELDS = Map.of(
            "items", List.of("id", "product", "quantity", "unitPricePen", "subtotalPen"),
            "promos", List.of("id", "promotionId", "promoName", "quantity", "unitPricePen", "subtotalPen"));
    private static final long WINDOW_MS = 3_600_000;

    private final OrderRepository orderRepo;
    private final ObjectMapper json;
    /** Segunda etapa (ORDERS_REQUIRE_PHONE=true): encender SOLO con la web que manda el celular ya publicada. */
    private final boolean requirePhone;
    private final int maxPerOrigin;

    /**
     * Intentos distintos de cada origen en la hora en curso. Sin tope general a proposito: llenarlo dejaria sin
     * consulta a todos los clientes. MAX_ORIGINS solo cuida la memoria (al llegar, se empieza de cero).
     */
    private static final int MAX_ORIGINS = 20_000;
    private final Map<String, Set<Integer>> attempts = new HashMap<>();
    private long windowStart = System.currentTimeMillis();

    public OrderPublicAccess(OrderRepository orderRepo, ObjectMapper json,
                             @Value("${ORDERS_REQUIRE_PHONE:false}") boolean requirePhone,
                             @Value("${ORDERS_LOOKUP_MAX:10}") int maxPerOrigin) {
        this.orderRepo = orderRepo;
        this.json = json;
        this.requirePhone = requirePhone;
        this.maxPerOrigin = maxPerOrigin;
    }

    /** GET por codigo. Codigo inexistente y celular equivocado responden igual. */
    public ResponseEntity<?> lookup(String code, String phone, HttpServletRequest http) {
        Order order = orderRepo.findByOrderCode(code.trim()).orElse(null);
        if (hasSession()) return order != null ? ResponseEntity.ok(order) : notFound();
        if (isBlocked(http)) return tooMany();

        String typed = digits(phone);
        if (typed.isEmpty()) {
            if (requirePhone) return ResponseEntity.badRequest().body(Map.of("message", "Se requiere el celular del pedido."));
            // Web publicada antes de este cambio: no manda el celular y lo compara COMPLETO en el navegador.
            // Mientras siga publicada, el celular tiene que viajar; el nombre va tapado.
            record(http, code, "");
            if (order == null) return notFound();
            ObjectNode body = publicFields(order);
            body.put("clientName", mask(order.getClientName()));
            body.put("clientPhone", order.getClientPhone());
            return ResponseEntity.ok(body);
        }
        if (order == null || !Phones.same(typed, order.getClientPhone())) {
            record(http, code, typed);
            return notFound();
        }
        return ResponseEntity.ok(ownerView(order));
    }

    /** Respuesta de crear/editar: con sesion el pedido entero; sin sesion solo lo que la tienda usa. */
    public Object view(Order order) {
        return hasSession() ? order : ownerView(order);
    }

    /** Igual que {@link #view}, con un dato mas para la tienda (con o sin sesion). */
    public ObjectNode viewWith(Order order, String field, boolean value) {
        ObjectNode body = hasSession() ? json.valueToTree(order) : ownerView(order);
        return body.put(field, value);
    }

    /** Quien acaba de crear el pedido o acerto su celular ve su nombre y si va a Lima o a provincia; el resto de datos personales nunca sale. */
    private ObjectNode ownerView(Order order) {
        ObjectNode body = publicFields(order);
        body.put("clientName", order.getClientName());
        body.put("deliveryMethod", order.getDeliveryMethod());
        return body;
    }

    private ObjectNode publicFields(Order order) {
        ObjectNode body = json.valueToTree(order);
        body.retain(FIELDS);
        LINE_FIELDS.forEach((list, fields) -> body.path(list).forEach(line -> ((ObjectNode) line).retain(fields)));
        return body;
    }

    /** Demasiados intentos en la hora desde el mismo origen. */
    public synchronized boolean isBlocked(HttpServletRequest http) {
        if (hasSession()) return false;
        if (System.currentTimeMillis() - windowStart > WINDOW_MS) {
            attempts.clear();
            windowStart = System.currentTimeMillis();
        }
        return attempts.getOrDefault(origin(http), Set.of()).size() >= maxPerOrigin;
    }

    /** Anota un intento. Repetir el mismo codigo con el mismo celular no suma. */
    public synchronized void record(HttpServletRequest http, String code, String phone) {
        if (attempts.size() >= MAX_ORIGINS) attempts.clear();
        Set<Integer> tried = attempts.computeIfAbsent(origin(http), k -> new HashSet<>());
        if (tried.size() < maxPerOrigin) tried.add((code.trim().toUpperCase() + "|" + digits(phone)).hashCode());
    }

    public ResponseEntity<?> tooMany() {
        return ResponseEntity.status(429).body(Map.of("message", "Demasiados intentos. Espera una hora o escríbenos por WhatsApp."));
    }

    static ResponseEntity<?> notFound() {
        return ResponseEntity.status(404).body(Map.of("message", "No encontramos un pedido con esos datos."));
    }

    /**
     * IP del visitante. En Render la pone Cloudflare en CF-Connecting-IP y rechaza (403) a quien mande la suya;
     * X-Forwarded-For NO sirve: el primer valor lo puede inventar cualquiera. En local no hay proxy.
     * https://render.com/articles/host-pocketbase-on-render
     */
    private static String origin(HttpServletRequest http) {
        String ip = http.getHeader("CF-Connecting-IP");
        if (ip == null || ip.isBlank()) return http.getRemoteAddr();
        ip = ip.trim();
        if (ip.length() > 45) return ip.substring(0, 45);
        if (!ip.contains(":") || !ip.matches("[0-9a-fA-F:.]+")) return ip;
        try {
            // IPv6: una sola conexion reparte millones de direcciones; cuenta el bloque /64 entero.
            byte[] b = InetAddress.getByName(ip).getAddress();
            return HexFormat.of().formatHex(b, 0, Math.min(8, b.length));
        } catch (UnknownHostException e) {
            return ip;
        }
    }

    static boolean hasSession() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken);
    }

    private static String digits(String s) { return s == null ? "" : s.replaceAll("\\D", ""); }

    private static String mask(String name) {
        return name == null || name.isBlank() ? name : name.trim().charAt(0) + "***";
    }
}
