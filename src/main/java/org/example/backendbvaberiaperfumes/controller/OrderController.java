package org.example.backendbvaberiaperfumes.controller;

import org.example.backendbvaberiaperfumes.config.CurrentAdminProvider;
import org.example.backendbvaberiaperfumes.dto.OrderRequest;
import org.example.backendbvaberiaperfumes.model.Admin;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.model.OrderItem;
import org.example.backendbvaberiaperfumes.repository.OrderItemRepository;
import org.example.backendbvaberiaperfumes.repository.OrderRepository;
import org.example.backendbvaberiaperfumes.service.ConsolidadoService;
import org.example.backendbvaberiaperfumes.service.EmailService;
import org.example.backendbvaberiaperfumes.service.nso.NsoBlockedException;
import org.example.backendbvaberiaperfumes.util.HourlyLimit;
import org.example.backendbvaberiaperfumes.util.Phones;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final ConsolidadoService consolidadoService;
    private final OrderRepository orderRepo;
    private final OrderItemRepository orderItemRepo;
    private final CurrentAdminProvider currentAdmin;
    private final EmailService emailService;
    private final OrderPublicAccess publicAccess;
    /** Pedidos nuevos por conexión. Los reintentos y los rechazados no cuentan. */
    private final HourlyLimit newOrders;

    public OrderController(ConsolidadoService consolidadoService, OrderRepository orderRepo,
                          OrderItemRepository orderItemRepo, CurrentAdminProvider currentAdmin,
                          EmailService emailService, OrderPublicAccess publicAccess,
                          @Value("${ORDERS_MAX_PER_HOUR:10}") int maxNewPerHour) {
        this.consolidadoService = consolidadoService;
        this.orderRepo = orderRepo;
        this.orderItemRepo = orderItemRepo;
        this.currentAdmin = currentAdmin;
        this.emailService = emailService;
        this.publicAccess = publicAccess;
        this.newOrders = new HourlyLimit(maxNewPerHour);
    }

    /** Marca qué vendedor (admin) gestionó el pedido y lo guarda. */
    private Order tagAttended(Order order) {
        Admin admin = currentAdmin.current();
        if (admin != null && order != null) {
            order.setAttendedBy(admin.getName());
            order.setAttendedById(admin.getId());
            return orderRepo.save(order);
        }
        return order;
    }

    // Public: client creates an order
    @PostMapping
    public ResponseEntity<?> createOrder(@Valid @RequestBody OrderRequest request, HttpServletRequest http) {
        // Sumar a un pedido prueba código + celular: comparte el límite de intentos de la consulta.
        String existing = request.getExistingOrderCode();
        boolean adding = existing != null && !existing.isBlank();
        if (adding && publicAccess.isBlocked(http)) return publicAccess.tooMany();
        String origin = ClaimController.origin(http);
        boolean counted = false, done = false;
        try {
            // Reintento del mismo intento de compra (el navegador se quedó sin respuesta): mismo pedido, sin otro correo.
            java.util.Optional<Order> already = consolidadoService.findByRequestKey(request.getRequestKey());
            if (already.isPresent()) return ResponseEntity.ok(repeated(already.get(), request));

            if (!adding && !OrderPublicAccess.hasSession()) {
                if (!newOrders.take(origin)) {
                    return ResponseEntity.status(429).body(Map.of("message", "Se hicieron muchos pedidos desde esta conexión. Espera una hora o escríbenos por WhatsApp y lo registramos."));
                }
                counted = true;
            }
            Order order = consolidadoService.createOrder(request);
            done = true;
            // Notificar por correo cuando el cliente finaliza su pedido.
            emailService.sendNewOrderNotification(order.getId());
            return ResponseEntity.ok(publicAccess.view(order));
        } catch (ConsolidadoService.DuplicateRequestException | org.springframework.dao.DataIntegrityViolationException e) {
            // Dos envíos del mismo intento a la vez: el segundo choca con la clave única y recibe el pedido del primero.
            return consolidadoService.findByRequestKey(request.getRequestKey())
                    .<ResponseEntity<?>>map(o -> ResponseEntity.ok(repeated(o, request)))
                    .orElseGet(() -> ResponseEntity.status(500).body(Map.of("message", "Error interno al procesar el pedido.")));
        } catch (NsoBlockedException e) {
            // Perfumes que ya no se venden: el carrito los quita usando unavailableProductIds.
            return ResponseEntity.status(400).body(blockedBody(e));
        } catch (IllegalArgumentException e) {
            // Si hay un error (ej. el código no existe o el celular no coincide), devolvemos un 400 amigable
            if (adding) publicAccess.record(http, existing, request.getClientPhone());
            return ResponseEntity.status(400).body(Map.of("message", e.getMessage()));
        } catch (Exception e) {
            // Error general del servidor
            return ResponseEntity.status(500).body(Map.of("message", "Error interno al procesar el pedido."));
        } finally {
            if (counted && !done) newOrders.giveBack(origin);
        }
    }

    /** Falta el nombre o el celular. */
    @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
    ResponseEntity<?> incomplete() { return ResponseEntity.badRequest().body(Map.of("message", "Completa tu nombre y número de WhatsApp.")); }

    /** Cuerpo que no es un pedido, o un número que no entra. */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    ResponseEntity<?> unreadable() { return ResponseEntity.badRequest().body(Map.of("message", "No pudimos leer el pedido. Actualiza la página e inténtalo otra vez.")); }

    /** Reintento: el pedido ya guardado + si los datos de entrega cambiaron desde entonces (la web avisa sin recibirlos). */
    private Object repeated(Order o, OrderRequest r) {
        boolean lima = "LIMA".equalsIgnoreCase(r.getDeliveryMethod());
        boolean same = Phones.same(o.getClientPhone(), r.getClientPhone()) && same(o.getDeliveryMethod(), r.getDeliveryMethod())
                && (r.getPayOnDelivery() == null || r.getPayOnDelivery() == o.isPayOnDelivery())
                && (lima ? same(o.getShippingAddress(), r.getShippingAddress()) : (same(o.getShippingAgency(), r.getShippingAgency()) && same(o.getShippingName(), r.getShippingName())
                        && same(o.getShippingPhone(), r.getShippingPhone()) && same(o.getShippingDni(), r.getShippingDni())));
        return publicAccess.viewWith(o, "detailsChanged", !same);
    }

    private static boolean same(String a, String b) {
        return a == null || a.replaceAll("\\s+", "").equals(b == null ? "" : b.replaceAll("\\s+", ""));
    }

    // Admin: get all orders (con filtros opcionales del ERP)
    @GetMapping
    public ResponseEntity<?> getAll(@RequestParam(required = false) String status,
                              @RequestParam(required = false) String deliveryMethod,
                              @RequestParam(required = false) String seller,
                              @RequestParam(required = false) Long consolidadoId) {
        if (status != null && status.chars().anyMatch(c -> c < 32)) return ResponseEntity.badRequest().body(Map.of("message", "Ese estado no existe."));
        List<Order> list = (status != null) ? orderRepo.findByPaymentStatus(status) : orderRepo.findAll();
        return ResponseEntity.ok(list.stream()
                .filter(o -> deliveryMethod == null || deliveryMethod.equalsIgnoreCase(o.getDeliveryMethod()))
                .filter(o -> seller == null || seller.equalsIgnoreCase(o.getAttendedBy()))
                .filter(o -> consolidadoId == null || consolidadoId.equals(o.getConsolidadoId()))
                .collect(Collectors.toList()));
    }

    // Admin: get order by id
    @GetMapping("/{id}")
    public ResponseEntity<Order> getById(@PathVariable Long id) {
        return orderRepo.findById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }

    // Public: get order by code (client looks up their order)
    @GetMapping("/code/{code}")
    public ResponseEntity<?> getByCode(@PathVariable String code,
                                       @RequestHeader(name = OrderPublicAccess.PHONE_HEADER, required = false) String phone,
                                       HttpServletRequest http) {
        return publicAccess.lookup(code, phone, http);
    }

    // Admin: verify deposit (separación)
    @PutMapping("/{id}/verify-deposit")
    public ResponseEntity<Order> verifyDeposit(@PathVariable Long id, @RequestBody Map<String, String> body) {
        Order order = consolidadoService.verifyDeposit(id, body.get("yapeReference"));
        return ResponseEntity.ok(tagAttended(order));
    }

    // Admin: verify rest payment (pago final)
    @PutMapping("/{id}/verify-rest")
    public ResponseEntity<Order> verifyRestPayment(@PathVariable Long id, @RequestBody Map<String, String> body) {
        Order order = consolidadoService.verifyRestPayment(id, body.get("yapeReference"));
        return ResponseEntity.ok(tagAttended(order));
    }

    // Admin: verify Yape payment (legacy/generic)
    @PutMapping("/{id}/verify")
    public ResponseEntity<Order> verifyPayment(@PathVariable Long id, @RequestBody Map<String, String> body) {
        Order order = consolidadoService.verifyPayment(id, body.get("yapeReference"));
        return ResponseEntity.ok(tagAttended(order));
    }

    // Admin: reject payment
    @PutMapping("/{id}/reject")
    public ResponseEntity<Order> rejectPayment(@PathVariable Long id) {
        Order order = consolidadoService.rejectPayment(id);
        return ResponseEntity.ok(tagAttended(order));
    }

    // Admin: picking — marcar un ítem del pedido como verificado/comprado
    @PutMapping("/item/{itemId}/picked")
    public ResponseEntity<?> setItemPicked(@PathVariable Long itemId, @RequestBody Map<String, Object> body) {
        OrderItem item = orderItemRepo.findById(itemId)
                .orElseThrow(() -> new RuntimeException("Item not found: " + itemId));
        item.setPicked(Boolean.TRUE.equals(body.get("picked")));
        orderItemRepo.save(item);
        return ResponseEntity.ok(Map.of("id", itemId, "picked", item.isPicked()));
    }

    // Admin: picking agregado — marcar TODOS los ítems de un producto dentro de un consolidado
    @PutMapping("/consolidado/{consolidadoId}/pick-product/{productId}")
    public ResponseEntity<?> pickProductInConsolidado(@PathVariable Long consolidadoId,
                                                       @PathVariable Long productId,
                                                       @RequestBody Map<String, Object> body) {
        boolean picked = Boolean.TRUE.equals(body.get("picked"));
        List<OrderItem> items = orderItemRepo.findByProductInConsolidado(productId, consolidadoId);
        for (OrderItem it : items) it.setPicked(picked);
        orderItemRepo.saveAll(items);
        return ResponseEntity.ok(Map.of("updated", items.size(), "picked", picked));
    }

    // Public: client edits their own order
    @PutMapping("/edit-by-client")
    public ResponseEntity<?> editByClient(@Valid @RequestBody OrderRequest request, HttpServletRequest http) {
        if (publicAccess.isBlocked(http)) return publicAccess.tooMany();
        try {
            if (request.getExistingOrderCode() == null || request.getExistingOrderCode().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Se requiere el código de pedido."));
            }
            Order order = consolidadoService.editOrderByClient(
                    request.getExistingOrderCode(),
                    request.getClientPhone(),
                    request.getItems());
            return ResponseEntity.ok(publicAccess.view(order));
        } catch (NsoBlockedException e) {
            return ResponseEntity.status(400).body(blockedBody(e));
        } catch (IllegalArgumentException e) {
            publicAccess.record(http, request.getExistingOrderCode(), request.getClientPhone());
            return ResponseEntity.status(400).body(Map.of("message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("message", "Error al editar el pedido."));
        }
    }

    /** 400 del contrato para pedidos con perfumes no disponibles: {message, unavailableProductIds}. */
    private static Map<String, Object> blockedBody(NsoBlockedException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", e.getMessage());
        body.put("unavailableProductIds", e.getUnavailableProductIds());
        return body;
    }

    // Admin: update client info (name, phone)
    @PutMapping("/{id}/update-client")
    public ResponseEntity<Order> updateClient(@PathVariable Long id, @RequestBody Map<String, String> body) {
        Order order = orderRepo.findById(id)
                .orElseThrow(() -> new RuntimeException("Order not found: " + id));
        if (body.containsKey("clientName")) order.setClientName(body.get("clientName"));
        if (body.containsKey("clientPhone")) order.setClientPhone(body.get("clientPhone"));
        return ResponseEntity.ok(tagAttended(order));
    }

    // Admin: delete rejected or separated order
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteOrder(@PathVariable Long id) {
        Order order = orderRepo.findById(id)
                .orElseThrow(() -> new RuntimeException("Order not found: " + id));
        String status = order.getPaymentStatus();
        if (!"RECHAZADO".equals(status) && !"SEPARADO".equals(status)) {
            return ResponseEntity.badRequest().build();
        }
        Long consolidadoId = order.getConsolidadoId(); // null: pedido solo de belleza sin consolidado
        orderRepo.delete(order);
        if (consolidadoId != null) consolidadoService.recalculateConsolidado(consolidadoId);
        return ResponseEntity.ok().build();
    }
}