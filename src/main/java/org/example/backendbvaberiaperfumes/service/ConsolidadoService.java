package org.example.backendbvaberiaperfumes.service;

import org.example.backendbvaberiaperfumes.dto.*;
import org.example.backendbvaberiaperfumes.model.*;
import org.example.backendbvaberiaperfumes.repository.*;
import org.example.backendbvaberiaperfumes.util.Phones;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class ConsolidadoService {

    public static final String COMPRA_TIENDA = "COMPRA TIENDA";

    /** Statuses that count as "active" orders in the consolidado */
    // Solo los pedidos ACEPTADOS (separados en adelante) cuentan para demanda, compra,
    // KPIs y faltantes. Los pendientes de separación y los rechazados NO cuentan: el admin
    // debe darle "Aceptar" a un pedido para que entre al consolidado.
    private static final Set<String> ACTIVE_STATUSES = Set.of(
            "SEPARADO", "PENDIENTE_RESTO", "PAGADO", "VERIFICADO"
    );

    private final ConsolidadoRepository consolidadoRepo;
    private final OrderRepository orderRepo;
    private final ProductRepository productRepo;
    private final PricingService pricing;
    private final RetailService retailService;
    private final PromotionRepository promotionRepo;
    private final CostBasisService costBasis;
    private final PurchasePlanRepository planRepo;
    private final org.example.backendbvaberiaperfumes.service.nso.NsoGate nsoGate;
    private final BeautyOrderService beauty;
    private final DeliveryRates deliveryRates;

    public ConsolidadoService(ConsolidadoRepository consolidadoRepo, OrderRepository orderRepo,
                              ProductRepository productRepo, PricingService pricing,
                              RetailService retailService, PromotionRepository promotionRepo,
                              CostBasisService costBasis, PurchasePlanRepository planRepo,
                              org.example.backendbvaberiaperfumes.service.nso.NsoGate nsoGate,
                              BeautyOrderService beauty,
                              DeliveryRates deliveryRates) {
        this.consolidadoRepo = consolidadoRepo;
        this.orderRepo = orderRepo;
        this.productRepo = productRepo;
        this.pricing = pricing;
        this.retailService = retailService;
        this.promotionRepo = promotionRepo;
        this.costBasis = costBasis;
        this.planRepo = planRepo;
        this.nsoGate = nsoGate;
        this.beauty = beauty;
        this.deliveryRates = deliveryRates;
    }

    private static double nz(Double v) { return v != null ? v : 0; }

    /**
     * LEGACY (solo flujos admin): el mas nuevo ABIERTO o crea uno vacio.
     * El publico ya NO pasa por aqui: /current y /active son de solo lectura;
     * los consolidados nuevos se abren explicitamente con openConsolidado().
     */
    public Consolidado getOrCreateActive() {
        return consolidadoRepo.findFirstByStatusOrderByCreatedAtDesc("ABIERTO")
                .orElseGet(() -> {
                    Consolidado c = new Consolidado();
                    c.setStatus("ABIERTO");
                    return consolidadoRepo.save(c);
                });
    }

    // =====================================================================
    // Ciclo de vida programado (consolidados v2)
    // =====================================================================

    /** ¿Acepta pedidos por encargo? ABIERTO y (sin plazo o plazo vigente). */
    public boolean isOpenForOrders(Consolidado c) {
        if (c == null || !"ABIERTO".equals(c.getStatus())) return false;
        return c.getEndsAt() == null || c.getEndsAt().isAfter(java.time.Instant.now());
    }

    /**
     * Estado publico para el aviso/countdown. NUNCA crea filas.
     * Prioriza ABIERTO/PROGRAMADO; si no hay, devuelve el mas nuevo de cualquier
     * status (para poder decir "cerrado, espera el proximo").
     */
    public ConsolidadoPublicDTO getCurrentPublic() {
        Consolidado c = consolidadoRepo
                .findFirstByStatusInOrderByCreatedAtDesc(List.of("ABIERTO", "PROGRAMADO"))
                .orElseGet(() -> consolidadoRepo.findFirstByOrderByCreatedAtDesc().orElse(null));
        ConsolidadoPublicDTO dto = new ConsolidadoPublicDTO();
        dto.serverNowMs = System.currentTimeMillis();
        if (c == null) {
            dto.status = "NONE";
            dto.open = false;
            return dto;
        }
        dto.id = c.getId();
        dto.status = c.getStatus();
        dto.title = c.getTitle();
        dto.description = c.getDescription();
        dto.startAtMs = c.getStartAt() != null ? c.getStartAt().toEpochMilli() : null;
        dto.endsAtMs = c.getEndsAt() != null ? c.getEndsAt().toEpochMilli() : null;
        dto.extended = Boolean.TRUE.equals(c.getExtended());
        dto.imageMediaId = c.getImageMediaId();
        dto.open = isOpenForOrders(c);
        return dto;
    }

    /**
     * Abre (o programa) un consolidado nuevo con fechas, titulo e imagen.
     * Falla si ya existe uno ABIERTO o PROGRAMADO.
     */
    @Transactional
    public Consolidado openConsolidado(String title, String description,
                                       Long startAtMs, Long endsAtMs, Long imageMediaId) {
        if (consolidadoRepo.countByStatusIn(List.of("ABIERTO", "PROGRAMADO")) > 0) {
            throw new IllegalStateException("Ya existe un consolidado abierto o programado.");
        }
        if (endsAtMs == null) {
            throw new IllegalArgumentException("La fecha de cierre es obligatoria.");
        }
        java.time.Instant now = java.time.Instant.now();
        java.time.Instant startAt = startAtMs != null ? java.time.Instant.ofEpochMilli(startAtMs) : now;
        java.time.Instant endsAt = java.time.Instant.ofEpochMilli(endsAtMs);
        if (!endsAt.isAfter(startAt)) {
            throw new IllegalArgumentException("El cierre debe ser posterior a la apertura.");
        }
        if (endsAt.isBefore(now)) {
            throw new IllegalArgumentException("El cierre no puede estar en el pasado.");
        }
        Consolidado c = new Consolidado();
        c.setTitle(title);
        c.setDescription(description);
        c.setStartAt(startAt);
        c.setEndsAt(endsAt);
        c.setImageMediaId(imageMediaId);
        c.setExtended(false);
        if (startAt.isAfter(now)) {
            c.setStatus("PROGRAMADO");
        } else {
            c.setStatus("ABIERTO");
            c.setOpenDate(LocalDateTime.now());
        }
        return consolidadoRepo.save(c);
    }

    /**
     * Configura plazo/titulo/imagen de un consolidado ABIERTO o PROGRAMADO.
     * Si esta ABIERTO y el nuevo cierre es POSTERIOR al anterior -> plazo extendido
     * (el aviso publico cambia a "¡Plazo extendido! Aprovecha").
     */
    @Transactional
    public Consolidado updateSchedule(Long id, String title, String description,
                                      Long startAtMs, Long endsAtMs, Long imageMediaId) {
        Consolidado c = getById(id);
        if (!"ABIERTO".equals(c.getStatus()) && !"PROGRAMADO".equals(c.getStatus())) {
            throw new IllegalStateException("Solo se puede configurar un consolidado abierto o programado.");
        }
        if (title != null) c.setTitle(title.isBlank() ? null : title.trim());
        if (description != null) c.setDescription(description.isBlank() ? null : description.trim());
        if (imageMediaId != null) c.setImageMediaId(imageMediaId <= 0 ? null : imageMediaId);
        if (startAtMs != null && "PROGRAMADO".equals(c.getStatus())) {
            c.setStartAt(java.time.Instant.ofEpochMilli(startAtMs));
        }
        if (endsAtMs != null) {
            java.time.Instant newEnds = java.time.Instant.ofEpochMilli(endsAtMs);
            if ("ABIERTO".equals(c.getStatus()) && c.getEndsAt() != null && newEnds.isAfter(c.getEndsAt())) {
                c.setExtended(true);
            }
            c.setEndsAt(newEnds);
        }
        if (c.getStartAt() != null && c.getEndsAt() != null && !c.getEndsAt().isAfter(c.getStartAt())) {
            throw new IllegalArgumentException("El cierre debe ser posterior a la apertura.");
        }
        return consolidadoRepo.save(c);
    }

    /** PROGRAMADO -> ABIERTO (lo invoca el scheduler al llegar la fecha de apertura). */
    @Transactional
    public Consolidado activateScheduled(Long id) {
        Consolidado c = getById(id);
        if (!"PROGRAMADO".equals(c.getStatus())) return c;
        c.setStatus("ABIERTO");
        c.setOpenDate(LocalDateTime.now());
        return consolidadoRepo.save(c);
    }

    /**
     * Reabre TEMPORALMENTE un consolidado CERRADO: vuelve a ABIERTO con un plazo corto
     * (endsAt = ahora + minutos). El scheduler lo vuelve a cerrar solo al vencer el rato,
     * así que no hay que re-cerrarlo a mano. Reutiliza el candado de pedidos, el countdown
     * y el aviso de "¡Plazo extendido! Aprovecha".
     * Falla si ya hay otro ABIERTO/PROGRAMADO: no pueden coexistir dos abiertos (el cliente
     * no sabría a cuál está pidiendo).
     */
    @Transactional
    public Consolidado reopenTemporarily(Long id, int minutes) {
        Consolidado c = getById(id);
        if (!"CERRADO".equals(c.getStatus())) {
            throw new IllegalStateException("Solo se puede reabrir un consolidado cerrado.");
        }
        if (consolidadoRepo.countByStatusIn(List.of("ABIERTO", "PROGRAMADO")) > 0) {
            throw new IllegalStateException("Ya hay un consolidado abierto o programado; ciérralo antes de reabrir este.");
        }
        int mins = Math.max(1, Math.min(1440, minutes)); // 1 min .. 24 h
        c.setStatus("ABIERTO");
        c.setEndsAt(java.time.Instant.now().plusSeconds(mins * 60L));
        c.setExtended(true);   // el aviso público muestra "¡Plazo extendido! Aprovecha"
        c.setCloseDate(null);  // vuelve a estar abierto; al re-cerrar, closeConsolidado lo sella de nuevo
        return consolidadoRepo.save(c);
    }

    public Consolidado getActiveOrNull() {
        return consolidadoRepo.findFirstByStatusOrderByCreatedAtDesc("ABIERTO").orElse(null);
    }

    public List<Consolidado> getAll() {
        return consolidadoRepo.findAll();
    }

    public Consolidado getById(Long id) {
        return consolidadoRepo.findById(id)
                .orElseThrow(() -> new RuntimeException("Consolidado not found: " + id));
    }

    // --- Client Order Creation (Con soporte para acumular pedidos) ---

    @Transactional
    public Order createOrder(OrderRequest request) {
        Order order;
        OrderRequestCheck.texts(request);
        OrderRequestCheck.lines(request);

        // 0. Resolver el canal PRIMERO: el gating del consolidado solo aplica a pedidos
        //    por encargo (CONSOLIDADO). Los de STOCK/promos nunca dependen del plazo.
        //    Un pedido que trae promociones (packs) es siempre canal STOCK.
        boolean hasPromos = request.getPromotions() != null && !request.getPromotions().isEmpty();
        String channel = (hasPromos || "STOCK".equalsIgnoreCase(request.getChannel())) ? "STOCK" : "CONSOLIDADO";

        // Solo productos de belleza: no dependen del plazo ni del consolidado, así que van como STOCK (el canal que
        // todos los cálculos del consolidado ya ignoran). Con perfumes, manda el canal de los perfumes.
        boolean onlyBeauty = BeautyOrderService.has(request) && !hasPromos
                && (request.getItems() == null || request.getItems().isEmpty());
        if (onlyBeauty) channel = "STOCK";

        String requestKey = cleanRequestKey(request.getRequestKey());
        boolean accepted = false; // ya estaba aceptado antes de sumarle

        // 1. ¿Agregar a un pedido existente?
        if (request.getExistingOrderCode() != null && !request.getExistingOrderCode().trim().isEmpty()) {
            order = orderRepo.findByOrderCodeForUpdate(request.getExistingOrderCode().trim())
                    .orElseThrow(() -> new IllegalArgumentException("El código de pedido ingresado no existe."));
            // Con el pedido ya tomado: si el mismo intento entró mientras esperaba, aquí se ve.
            if (requestKey != null && orderRepo.findByRequestKey(requestKey).isPresent()) throw new DuplicateRequestException();

            if (!Phones.same(order.getClientPhone(), request.getClientPhone())) {
                throw new IllegalArgumentException("El celular debe coincidir con el pedido original.");
            }

            if (onlyBeauty) {
                // La belleza se suma a cualquier tipo de pedido sin cambiarle el canal ni exigir plazo, pero solo
                // mientras no esté aceptado: después no hay cómo avisar que creció sin tocar su estado.
                if (!"PENDIENTE_SEPARACION".equals(order.getPaymentStatus())) {
                    throw new IllegalArgumentException("Ese pedido ya fue atendido. Desmarca «sumar a un pedido» y haz uno nuevo.");
                }
                channel = order.getChannel() != null ? order.getChannel() : channel;
            }

            // El canal de un pedido queda fijado al crearlo y NO se puede cambiar al
            // acumular: si no, un cliente podria mandar channel=STOCK sobre su pedido
            // por encargo y (a) saltarse el candado del plazo y (b) sacar del lote un
            // pedido ya pagado (los computos del consolidado ignoran el canal STOCK).
            if (order.getChannel() != null && !order.getChannel().equals(channel)) {
                throw new IllegalArgumentException(
                        "Este pedido es de " + ("STOCK".equals(order.getChannel()) ? "entrega inmediata" : "encargo")
                                + ". Haz un pedido aparte para el otro tipo de compra.");
            }
            channel = order.getChannel() != null ? order.getChannel() : channel;

            if (Boolean.TRUE.equals(request.getPayOnDelivery()) && !"PENDIENTE_SEPARACION".equals(order.getPaymentStatus())) {
                throw new IllegalArgumentException("Ese pedido ya fue atendido. Haz uno nuevo para pagar al recibir.");
            }

            // El candado de plazo aplica SOLO al canal por encargo: agregar a un pedido de
            // stock sigue permitido aunque el consolidado ya haya cerrado.
            if (!onlyBeauty && "CONSOLIDADO".equals(channel) && !isOpenForOrders(order.getConsolidado())) {
                throw new IllegalArgumentException("El consolidado de este pedido ya fue cerrado.");
            }

            accepted = !Set.of("PENDIENTE_SEPARACION", "RECHAZADO").contains(order.getPaymentStatus());
            String oldYape = order.getYapeReference() != null ? order.getYapeReference() : "Sin Voucher";
            String newYape = request.getYapeReference() != null ? request.getYapeReference() : "Sin Voucher";
            if (!onlyBeauty) {
                String both = oldYape + " | " + newYape; // al sumar muchas veces se queda lo último: la columna es de 255
                order.setYapeReference(both.length() > 255 ? both.substring(both.length() - 255) : both);
            }
            order.setPaymentStatus("PENDIENTE_SEPARACION");

        } else {
            // 2. Pedido totalmente nuevo
            OrderRequestCheck.mobile(request.getClientPhone());
            Consolidado anchor;
            if ("CONSOLIDADO".equals(channel)) {
                // Por encargo: exige consolidado ABIERTO con plazo vigente (fuente de verdad).
                anchor = consolidadoRepo.findFirstByStatusOrderByCreatedAtDesc("ABIERTO")
                        .filter(this::isOpenForOrders)
                        .orElseThrow(() -> new IllegalArgumentException(
                                "El consolidado está cerrado. Espera la apertura del próximo."));
            } else {
                // STOCK: venta inmediata. Se ancla al consolidado mas nuevo SIN importar su
                // status (los computos del consolidado ya excluyen el canal STOCK); un FK null
                // lo haria invisible en el panel admin.
                anchor = consolidadoRepo.findFirstByOrderByCreatedAtDesc().orElse(null);
                // Un pedido solo de belleza se registra igual aunque todavía no exista ningún consolidado.
                if (anchor == null && !onlyBeauty) throw new RuntimeException("No hay consolidado registrado.");
            }

            order = new Order();
            order.setConsolidado(anchor);
            order.setClientName(request.getClientName());
            order.setClientPhone(request.getClientPhone().trim());
            order.setYapeReference(request.getYapeReference());
            order.setPaymentStatus("PENDIENTE_SEPARACION");

            // Inicializar la lista si es nuevo
            order.setItems(new ArrayList<>());
        }
        if (requestKey != null) order.getRequestKeys().add(requestKey);

        // 3. Actualizar datos de envío si el cliente los cambió o los llenó por primera vez
        updateDelivery(order, request);

        order.setChannel(channel);

        // 4. Agregar los nuevos productos (y fusionarlos si ya existen)
        int newUnitsAdded = 0; // Contamos solo lo nuevo que entra en este carrito
        java.util.Map<Long, Integer> retailStock = retailService.getStockByProduct();

        List<OrderRequest.OrderItemRequest> itemReqs = request.getItems() != null
                ? request.getItems() : new ArrayList<>();
        java.util.Map<Long, Product> itemProducts = new LinkedHashMap<>();
        // El mismo perfume en varios renglones es uno solo: el stock se compara con la suma.
        java.util.Map<Long, Integer> asked = new LinkedHashMap<>();
        for (OrderRequest.OrderItemRequest itemReq : itemReqs) {
            Product product = productRepo.findById(itemReq.getProductId())
                    .orElseThrow(() -> new IllegalArgumentException("Uno de los perfumes ya no está a la venta. Actualiza la página y revisa tu bolsa."));
            itemProducts.putIfAbsent(product.getId(), product);
            OrderRequestCheck.total(asked.merge(product.getId(), itemReq.getQuantity(), Integer::sum));
        }
        java.util.Map<Long, Integer> sold = retailService.soldByOrder(order.getId());

        // Gate NSO: se revisan TODOS los perfumes del pedido de una vez (items + perfumes del catalogo dentro de
        // las promos) para que el error liste todos los no disponibles, no solo el primero. Gate apagado: no-op.
        if (nsoGate.isActive()) {
            List<Product> toCheck = new ArrayList<>(itemProducts.values());
            if (hasPromos) toCheck.addAll(promoCatalogProducts(request.getPromotions()));
            nsoGate.assertPurchasable(toCheck);
        }

        for (Map.Entry<Long, Integer> line : asked.entrySet()) {
            Product product = itemProducts.get(line.getKey());
            int quantity = line.getValue();
            newUnitsAdded += quantity;

            // Buscar si el perfume ya estaba en la orden
            OrderItem existingItem = null;
            if (order.getItems() != null) {
                for (OrderItem oi : order.getItems()) {
                    if (oi.getProduct().getId().equals(product.getId())) {
                        existingItem = oi;
                        break;
                    }
                }
            }

            // Precio por CANAL (el backend manda, no el cliente).
            // Lo que el pedido ya tenía y aún no descontó también sale del mismo stock (aceptado y sin ventas anotadas: es de antes, ya salió).
            int waiting = existingItem == null || accepted && sold.isEmpty() ? 0 : Math.max(0, existingItem.getQuantity() - sold.getOrDefault(product.getId(), 0));
            double unitPrice = backendUnitPrice(product, channel, quantity + waiting, retailStock);

            if (existingItem != null) {
                OrderRequestCheck.total(existingItem.getQuantity() + quantity);
                existingItem.setQuantity(existingItem.getQuantity() + quantity);
                existingItem.setUnitPricePen(unitPrice);
                snapshotCost(existingItem, product); // el precio se actualizo: el costo tambien
                existingItem.calculateSubtotal();
            } else {
                OrderItem item = new OrderItem();
                item.setOrder(order);
                item.setProduct(product);
                item.setQuantity(quantity);
                item.setUnitPricePen(unitPrice);
                snapshotCost(item, product);
                item.calculateSubtotal();
                order.getItems().add(item);
            }
        }

        // 4b. Agregar promociones (packs). Stock propio de la promo, independiente del retail.
        if (hasPromos) {
            java.util.Map<Long, Integer> packs = new LinkedHashMap<>();
            for (OrderRequest.PromoLineRequest pl : request.getPromotions()) {
                OrderRequestCheck.total(packs.merge(pl.getPromotionId(), pl.getQuantity(), Integer::sum));
            }
            for (Map.Entry<Long, Integer> pack : packs.entrySet()) {
                Promotion promo = promotionRepo.findById(pack.getKey())
                        .orElseThrow(() -> new IllegalArgumentException("La promoción seleccionada ya no existe."));
                int qty = pack.getValue();
                int waiting = accepted ? 0 : order.getPromos().stream().filter(x -> promo.getId().equals(x.getPromotionId()))
                        .mapToInt(x -> x.getQuantity() - x.getStockTaken()).sum();
                if (!Boolean.TRUE.equals(promo.getActive())
                        || promo.getStockQty() == null || promo.getStockQty() < qty + waiting) {
                    throw new IllegalArgumentException("La promoción \"" + promo.getName() + "\" ya no tiene stock suficiente.");
                }
                OrderPromo op = new OrderPromo();
                op.setOrder(order);
                op.setPromotionId(promo.getId());
                op.setPromoName(promo.getName());
                op.setUnitPricePen(promo.getPricePen());
                op.setQuantity(qty);
                op.setProfitPen(promo.getProfitPen());
                op.calculateSubtotal();
                order.getPromos().add(op);
                newUnitsAdded += qty;
            }
        }

        // 4c. Agregar productos de belleza. No suman a newUnitsAdded: la separación es solo de perfumes.
        if (BeautyOrderService.has(request)) beauty.addTo(order, request.getBeautyItems());
        boolean wasOnDelivery = order.isPayOnDelivery();
        deliveryRates.applyTo(order, request.getPayOnDelivery());
        deliveryRates.priceShipping(order, unitsToShip(order));

        order.recalculateTotal();

        // 5. Cobrar SOLO la separación de las unidades nuevas añadidas
        double currentDeposit = order.getDepositAmountPen() != null ? order.getDepositAmountPen() : 0.0;
        double addedDeposit = newUnitsAdded * pricing.getDepositPerUnit();
        double deposit = currentDeposit + addedDeposit;
        if ("STOCK".equals(channel)) {
            // Al recibir se paga todo: no hay separación. Si dejó de serlo, vuelve la de todas sus unidades.
            if (order.isPayOnDelivery()) deposit = 0;
            else if (wasOnDelivery) deposit = pricing.getDepositPerUnit() * (order.getItems().stream().mapToInt(OrderItem::getQuantity).sum()
                    + order.getPromos().stream().mapToInt(OrderPromo::getQuantity).sum());
        }
        order.setDepositAmountPen(deposit);
        order.setRemainingPen(order.getTotalPen() - order.getDepositAmountPen());

        Order saved = orderRepo.save(order);

        // 6. Generar el código AS-XXXX solo si es nuevo
        if (saved.getOrderCode() == null || saved.getOrderCode().isEmpty()) {
            saved.setOrderCode("AS-" + String.format("%04d", saved.getId()));
            saved = orderRepo.save(saved);
        } else {
            recalculateConsolidadoOf(saved);
        }

        orderRepo.flush(); // una clave repetida choca aquí y no al cerrar la transacción
        return saved;
    }

    /** Unidades que viajan. Un pack cuenta por los perfumes que trae, como en la bolsa de la web. */
    private int unitsToShip(Order order) {
        return order.getItems().stream().mapToInt(OrderItem::getQuantity).sum()
                + order.getBeautyItems().stream().mapToInt(OrderBeautyItem::getQuantity).sum()
                + order.getPromos().stream().mapToInt(p -> p.getQuantity() * (p.getPromotionId() == null ? 1
                        : promotionRepo.findById(p.getPromotionId()).map(x -> Math.max(1, x.getItems().size())).orElse(1))).sum();
    }

    /**
     * Datos de entrega de un pedido nuevo o al sumarle. Al sumar, lo vacío no borra lo guardado: la web publicada manda
     * «LIMA» y todo en blanco aunque el pedido vaya a provincia. Cambiar de verdad de forma de entrega trae sus datos.
     */
    private static void updateDelivery(Order order, OrderRequest r) {
        boolean blank = java.util.stream.Stream.of(r.getShippingName(), r.getShippingDni(), r.getShippingPhone(), r.getShippingAddress(),
                r.getShippingDepartment(), r.getShippingAgency()).allMatch(ConsolidadoService::isBlank);
        boolean had = !java.util.stream.Stream.of(order.getShippingName(), order.getShippingDni(), order.getShippingPhone(), order.getShippingAddress(),
                order.getShippingDepartment(), order.getShippingAgency()).allMatch(ConsolidadoService::isBlank);
        if (blank && had) return;
        String method = isBlank(r.getDeliveryMethod()) ? order.getDeliveryMethod() : r.getDeliveryMethod();
        boolean other = order.getDeliveryMethod() != null && !order.getDeliveryMethod().equalsIgnoreCase(method);
        order.setDeliveryMethod(method);
        order.setShippingName(kept(order.getShippingName(), r.getShippingName(), other));
        order.setShippingDni(kept(order.getShippingDni(), r.getShippingDni(), other));
        order.setShippingPhone(kept(order.getShippingPhone(), r.getShippingPhone(), other));
        order.setShippingAddress(kept(order.getShippingAddress(), r.getShippingAddress(), other));
        order.setShippingDepartment(kept(order.getShippingDepartment(), r.getShippingDepartment(), other));
        order.setShippingAgency(kept(order.getShippingAgency(), r.getShippingAgency(), other));
    }

    private static String kept(String saved, String sent, boolean otherMethod) {
        return sent == null || isBlank(sent) && !otherMethod && !isBlank(saved) ? saved : sent;
    }

    private static boolean isBlank(String s) { return s == null || s.isBlank(); }

    /** Un pedido solo de belleza puede no tener consolidado: entonces no hay nada que recalcular. */
    private void recalculateConsolidadoOf(Order order) {
        if (order.getConsolidado() != null) recalculateConsolidado(order.getConsolidado().getId());
    }

    /** Clave de intento del navegador; null si no vino. Corta o rara se rechaza: tiene que ser imposible de repetir por azar. */
    public static String cleanRequestKey(String key) {
        if (key == null || key.isBlank()) return null;
        if (!key.matches("[A-Za-z0-9-]{16,64}")) throw new IllegalArgumentException("No pudimos leer el pedido. Actualiza la página e inténtalo otra vez.");
        return key;
    }

    /** Pedido que ya se registró con esa clave (reintento del mismo intento de compra). */
    public Optional<Order> findByRequestKey(String key) {
        String k = cleanRequestKey(key);
        return k == null ? Optional.empty() : orderRepo.findByRequestKey(k);
    }

    /** El mismo intento ya se registró: quien llama debe devolver ese pedido, sin crear otro ni repetir el correo. */
    public static class DuplicateRequestException extends RuntimeException {}

    /**
     * Perfumes del catalogo que traen las promos del pedido (los items exclusivos, sin productId, no cuentan).
     * Promos inexistentes se saltan: el loop de promos da su propio error ("ya no existe").
     */
    private List<Product> promoCatalogProducts(List<OrderRequest.PromoLineRequest> lines) {
        java.util.Set<Long> ids = new LinkedHashSet<>();
        for (OrderRequest.PromoLineRequest pl : lines) {
            if (pl.getPromotionId() == null) continue;
            promotionRepo.findById(pl.getPromotionId()).ifPresent(promo -> {
                for (PromotionItem pi : promo.getItems()) {
                    if (pi.getProductId() != null) ids.add(pi.getProductId());
                }
            });
        }
        return ids.isEmpty() ? List.of() : productRepo.findAllById(ids);
    }

    // --- Payment Verification ---

    @Transactional
    public Order verifyDeposit(Long orderId, String yapeReference) {
        Order order = orderRepo.findByIdForUpdate(orderId)
                .orElseThrow(() -> new RuntimeException("Order not found: " + orderId));

        // Pedido de STOCK: aceptar = venta inmediata. Pasa a VERIFICADO, descuenta el
        // stock de tienda y registra la ganancia (precio venta − costo). No es del consolidado.
        if ("STOCK".equals(order.getChannel())) {
            takeStock(order);
            order.setPaymentStatus("VERIFICADO");
            if (yapeReference != null && !yapeReference.isBlank()) order.setYapeReference(yapeReference);
            return orderRepo.save(order);
        }

        order.setPaymentStatus("SEPARADO");
        order.setYapeReference(yapeReference);
        Order saved = orderRepo.save(order);
        recalculateConsolidadoOf(order);
        return saved;
    }

    /** Descuenta lo que el pedido de STOCK aún no descontó. Ya aceptado: nada (si se le suma algo, vuelve a pendiente). */
    private void takeStock(Order order) {
        if (!Set.of("PENDIENTE_SEPARACION", "RECHAZADO").contains(order.getPaymentStatus())) return;
        Map<Long, Integer> sold = retailService.soldByOrder(order.getId());
        for (OrderItem it : order.getItems()) {
            int left = it.getQuantity() - sold.getOrDefault(it.getProduct().getId(), 0);
            if (left <= 0) continue;
            try {
                retailService.registerSale(it.getProduct().getId(), left,
                        it.getUnitPricePen() != null ? it.getUnitPricePen() : 0, "TIENDA", order.getId());
            } catch (Exception ignored) { /* sin stock suficiente: no bloquear la aceptación */ }
        }
        // Promociones: descontar el stock propio del pack (independiente del retail).
        for (OrderPromo op : order.getPromos()) {
            if (op.getPromotionId() == null) continue;
            promotionRepo.findById(op.getPromotionId()).ifPresent(promo -> {
                int current = promo.getStockQty() != null ? promo.getStockQty() : 0;
                int take = Math.min(current, op.getQuantity() - op.getStockTaken());
                if (take <= 0) return;
                promo.setStockQty(current - take);
                promotionRepo.save(promo);
                op.setStockTaken(op.getStockTaken() + take);
            });
        }
    }

    /** Pedido de STOCK rechazado: vuelve lo que descontó y se borra su venta. */
    private void giveStockBack(Order order) {
        retailService.undoSalesOf(order.getId(), order.getOrderCode());
        for (OrderPromo op : order.getPromos()) {
            if (op.getPromotionId() == null || op.getStockTaken() == 0) continue;
            promotionRepo.findById(op.getPromotionId()).ifPresent(promo -> {
                promo.setStockQty((promo.getStockQty() != null ? promo.getStockQty() : 0) + op.getStockTaken());
                promotionRepo.save(promo);
            });
            op.setStockTaken(0);
        }
    }

    @Transactional
    public Order verifyRestPayment(Long orderId, String yapeReference) {
        Order order = orderRepo.findByIdForUpdate(orderId)
                .orElseThrow(() -> new RuntimeException("Order not found: " + orderId));
        if ("STOCK".equals(order.getChannel())) takeStock(order);
        // Encargo con belleza al recibir: pagar el resto cierra solo los perfumes. Queda VERIFICADO, y recién al marcarlo
        // otra vez («Entregado y cobrado») pasa a PAGADO.
        boolean beautyPending = !"STOCK".equals(order.getChannel()) && order.isPayOnDelivery() && !order.getItems().isEmpty()
                && !java.util.Set.of("VERIFICADO", "PAGADO").contains(order.getPaymentStatus());
        order.setPaymentStatus(beautyPending ? "VERIFICADO" : "PAGADO");
        if (!isBlank(yapeReference)) order.setYapeReference(yapeReference);
        Order saved = orderRepo.save(order);
        recalculateConsolidadoOf(order);
        return saved;
    }

    @Transactional
    public Order verifyPayment(Long orderId, String yapeReference) {
        Order order = orderRepo.findByIdForUpdate(orderId)
                .orElseThrow(() -> new RuntimeException("Order not found: " + orderId));
        if ("STOCK".equals(order.getChannel())) takeStock(order);
        order.setPaymentStatus("VERIFICADO");
        order.setYapeReference(yapeReference);
        Order saved = orderRepo.save(order);
        recalculateConsolidadoOf(order);
        return saved;
    }

    @Transactional
    public Order rejectPayment(Long orderId) {
        Order order = orderRepo.findByIdForUpdate(orderId)
                .orElseThrow(() -> new RuntimeException("Order not found: " + orderId));
        if ("STOCK".equals(order.getChannel())) giveStockBack(order);
        order.setPaymentStatus("RECHAZADO");
        Order saved = orderRepo.save(order);
        recalculateConsolidadoOf(order);
        return saved;
    }

    // --- Consolidado Management ---

    @Transactional
    public Consolidado closeConsolidado(Long id) {
        Consolidado c = getById(id);
        c.setStatus("CERRADO");
        c.setCloseDate(LocalDateTime.now());
        recalculateConsolidado(id);
        return consolidadoRepo.save(c);
    }

    @Transactional
    public Consolidado enableMerchandise(Long consolidadoId) {
        Consolidado c = getById(consolidadoId);

        List<Order> orders = orderRepo.findByConsolidado_Id(consolidadoId);

        for (Order order : orders) {
            boolean isStore = COMPRA_TIENDA.equals(order.getClientName());

            if (isStore && "VERIFICADO".equals(order.getPaymentStatus())) {
                // Move store purchases to retail inventory
                for (OrderItem item : order.getItems()) {
                    retailService.addStock(
                            item.getProduct().getId(),
                            item.getQuantity(),
                            item.getUnitPricePen(),
                            "Compra consolidado #" + consolidadoId);

                    // Auto-set retailPricePen if not set yet
                    Product product = item.getProduct();
                    if (product.getRetailPricePen() == null || product.getRetailPricePen() <= 0) {
                        double cost = item.getUnitPricePen() != null ? item.getUnitPricePen() : 0;
                        product.setRetailPricePen(Math.round(cost * 1.5 * 100.0) / 100.0);
                        productRepo.save(product);
                    }
                }
            }

            if (!isStore && "SEPARADO".equals(order.getPaymentStatus())) {
                // Enable second payment for clients
                order.setPaymentStatus("PENDIENTE_RESTO");
                orderRepo.save(order);
            }
        }

        // Refrescar totales/ganancia con la fórmula actual antes de sellar la entrega.
        recalculateConsolidado(consolidadoId);
        c.setStatus("ENTREGADO");
        if (c.getDeliveredAt() == null) c.setDeliveredAt(LocalDateTime.now());
        return consolidadoRepo.save(c);
    }

    @Transactional
    public void deleteConsolidado(Long id) {
        Consolidado c = getById(id);
        if ("ABIERTO".equals(c.getStatus())) {
            throw new RuntimeException("No se puede eliminar un consolidado abierto.");
        }
        List<Order> orders = orderRepo.findByConsolidado_Id(id);
        orderRepo.deleteAll(orders);
        consolidadoRepo.delete(c);
    }

    public List<Order> getOrdersByConsolidado(Long consolidadoId) {
        return orderRepo.findByConsolidado_Id(consolidadoId);
    }

    public Order getOrderByCode(String code) {
        return orderRepo.findByOrderCode(code)
                .orElseThrow(() -> new RuntimeException("Pedido no encontrado con código: " + code));
    }

    /**
     * Demanda agregada de CLIENTES (excluye COMPRA TIENDA) por producto, para el motor de asignacion.
     * Solo cuenta pedidos en estados activos. Transaccional para inicializar los items (lazy).
     */
    @Transactional(readOnly = true)
    public Map<Long, Integer> getActiveDemandByProduct(Long consolidadoId) {
        Map<Long, Integer> demand = new LinkedHashMap<>();
        for (Order order : orderRepo.findByConsolidado_Id(consolidadoId)) {
            if (!ACTIVE_STATUSES.contains(order.getPaymentStatus())) continue;
            if (COMPRA_TIENDA.equals(order.getClientName())) continue;
            if ("STOCK".equals(order.getChannel())) continue; // los de stock ya los tienes
            for (OrderItem item : order.getItems()) {
                if (item.getProduct() != null) {
                    demand.merge(item.getProduct().getId(), item.getQuantity(), Integer::sum);
                }
            }
        }
        return demand;
    }

    /**
     * Precio unitario PEN promedio YA COBRADO por producto (desde los snapshots de los
     * items activos). Es el ingreso real contra el que la asignacion mide el margen.
     * Transaccional para inicializar los items (lazy).
     */
    @Transactional(readOnly = true)
    public Map<Long, Double> getActiveAvgPriceByProduct(Long consolidadoId) {
        Map<Long, double[]> acc = new LinkedHashMap<>(); // pid -> [unidades, ingreso]
        for (Order order : orderRepo.findByConsolidado_Id(consolidadoId)) {
            if (!ACTIVE_STATUSES.contains(order.getPaymentStatus())) continue;
            if (COMPRA_TIENDA.equals(order.getClientName())) continue;
            if ("STOCK".equals(order.getChannel())) continue;
            for (OrderItem item : order.getItems()) {
                if (item.getProduct() == null || item.getSubtotalPen() == null) continue;
                double[] a = acc.computeIfAbsent(item.getProduct().getId(), k -> new double[2]);
                a[0] += item.getQuantity();
                a[1] += item.getSubtotalPen();
            }
        }
        Map<Long, Double> avg = new LinkedHashMap<>();
        for (Map.Entry<Long, double[]> e : acc.entrySet()) {
            if (e.getValue()[0] > 0) avg.put(e.getKey(), e.getValue()[1] / e.getValue()[0]);
        }
        return avg;
    }

    // --- Client self-edit order ---
    @Transactional
    public Order editOrderByClient(String orderCode, String clientPhone,
                                   List<OrderRequest.OrderItemRequest> newItems) {
        OrderRequestCheck.items(newItems);
        Order order = orderRepo.findByOrderCodeForUpdate(orderCode.trim())
                .orElseThrow(() -> new IllegalArgumentException("El código de pedido no existe."));

        if (!Phones.same(order.getClientPhone(), clientPhone)) {
            throw new IllegalArgumentException("El celular no coincide con el pedido.");
        }

        // Mismo candado que para crear, y con la misma excepcion: solo los pedidos por
        // encargo dependen del plazo. Un pedido de stock se ancla al consolidado mas
        // nuevo (aunque este cerrado), asi que bloquearlo por el plazo seria un bug.
        if ("CONSOLIDADO".equals(order.getChannel()) && !isOpenForOrders(order.getConsolidado())) {
            throw new IllegalArgumentException("El consolidado ya fue cerrado, no se puede editar.");
        }

        // Save old deposit and units BEFORE touching items
        double originalDeposit = order.getDepositAmountPen() != null ? order.getDepositAmountPen() : 0;
        int oldUnits = 0;
        for (OrderItem oi : order.getItems()) {
            oldUnits += oi.getQuantity();
        }

        // El precio lo manda el BACKEND, nunca el cliente (antes se confiaba en unitPricePen
        // del request y un cliente podia bajarse el precio). Reglas:
        //  - producto que YA estaba en el pedido: conserva su precio y costo guardados (snapshot)
        //  - producto nuevo: precio por canal, con la misma regla que createOrder
        // Cantidades del mismo producto repetido en el request se suman en una sola linea.
        String channel = "STOCK".equals(order.getChannel()) ? "STOCK" : "CONSOLIDADO";
        java.util.Map<Long, OrderItem> previousByProduct = new LinkedHashMap<>();
        for (OrderItem oi : order.getItems()) {
            if (oi.getProduct() != null) previousByProduct.putIfAbsent(oi.getProduct().getId(), oi);
        }
        java.util.Map<Long, Integer> requestedQty = new LinkedHashMap<>();
        List<OrderRequest.OrderItemRequest> reqItems = newItems != null ? newItems : new ArrayList<>();
        for (OrderRequest.OrderItemRequest itemReq : reqItems) {
            OrderRequestCheck.total(requestedQty.merge(itemReq.getProductId(), itemReq.getQuantity(), Integer::sum));
        }
        if (requestedQty.isEmpty() && order.getPromos().isEmpty() && order.getBeautyItems().isEmpty()) {
            throw new IllegalArgumentException("El pedido debe tener al menos un producto.");
        }
        java.util.Map<Long, Integer> retailStock = "STOCK".equals(channel)
                ? retailService.getStockByProduct() : java.util.Map.of();
        java.util.Map<Long, Integer> sold = retailService.soldByOrder(order.getId());

        // Gate NSO (antes de tocar nada): un perfume que ya no se puede importar se puede mantener o bajar, pero
        // no subir ni agregar. Se juntan TODOS los bloqueados para avisar de una sola vez. Gate apagado: no-op.
        if (nsoGate.isActive()) {
            List<Product> raisedOrAdded = new ArrayList<>();
            for (Map.Entry<Long, Integer> e : requestedQty.entrySet()) {
                OrderItem previous = previousByProduct.get(e.getKey());
                if (previous != null) {
                    int oldQty = previous.getQuantity() != null ? previous.getQuantity() : 0;
                    if (e.getValue() > oldQty) raisedOrAdded.add(previous.getProduct());
                } else {
                    productRepo.findById(e.getKey()).ifPresent(raisedOrAdded::add);
                }
            }
            nsoGate.assertPurchasable(raisedOrAdded);
        }

        List<OrderItem> resultItems = new ArrayList<>();
        List<OrderItem> addedItems = new ArrayList<>();
        int newTotalUnits = 0;
        for (Map.Entry<Long, Integer> e : requestedQty.entrySet()) {
            Long productId = e.getKey();
            int qty = e.getValue();
            OrderItem previous = previousByProduct.get(productId);

            if (previous != null) {
                // Ya estaba: se reusa la misma linea (conserva precio, costo y picking).
                int oldQty = previous.getQuantity() != null ? previous.getQuantity() : 0;
                if ("STOCK".equals(channel) && qty > oldQty) {
                    Integer stockQty = retailStock.get(productId);
                    // Lo que este pedido ya descontó no se vuelve a pedir.
                    if (stockQty == null || stockQty < qty - sold.getOrDefault(productId, 0)) {
                        Product p = previous.getProduct();
                        throw new IllegalArgumentException("No hay stock suficiente de " + p.getBrand() + " " + p.getName() + ".");
                    }
                }
                previous.setQuantity(qty);
                if (previous.getUnitPricePen() == null) {
                    // Linea antigua sin precio guardado: se toma el del backend.
                    previous.setUnitPricePen(backendUnitPrice(previous.getProduct(), channel, qty, retailStock));
                    snapshotCost(previous, previous.getProduct());
                }
                previous.calculateSubtotal();
                resultItems.add(previous);
            } else {
                Product product = productRepo.findById(productId)
                        .orElseThrow(() -> new IllegalArgumentException("Uno de los perfumes ya no está a la venta. Actualiza la página."));
                OrderItem item = new OrderItem();
                item.setOrder(order);
                item.setProduct(product);
                item.setQuantity(qty);
                item.setUnitPricePen(backendUnitPrice(product, channel, qty - sold.getOrDefault(productId, 0), retailStock));
                snapshotCost(item, product);
                item.calculateSubtotal();
                resultItems.add(item);
                addedItems.add(item);
            }
            newTotalUnits += qty;
        }

        // Quitar las lineas que ya no vienen (orphanRemoval=true las borra de la BD) y agregar las nuevas.
        java.util.Set<OrderItem> keep = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        keep.addAll(resultItems);
        order.getItems().removeIf(oi -> !keep.contains(oi));
        order.getItems().addAll(addedItems);

        order.recalculateTotal();
        deliveryRates.priceShipping(order, unitsToShip(order));

        // Deposit: recalculate based on current total units
        double depositPerUnit = pricing.getDepositPerUnit();
        boolean allOnDelivery = "STOCK".equals(channel) && order.isPayOnDelivery();
        double correctDeposit = allOnDelivery ? 0 : newTotalUnits * depositPerUnit;

        if (newTotalUnits > oldUnits) {
            // Client added more units → needs to pay extra, mark as pending
            order.setDepositAmountPen(correctDeposit);
            order.setPaymentStatus("PENDIENTE_SEPARACION");
        } else {
            // Same or fewer units → adjust deposit to match actual units
            order.setDepositAmountPen(correctDeposit);
        }
        order.setRemainingPen(order.getTotalPen() - order.getDepositAmountPen());

        Order saved = orderRepo.save(order);
        recalculateConsolidadoOf(order);
        return saved;
    }

    /**
     * Precio unitario que cobra el BACKEND por canal (unica regla para crear y editar pedidos):
     * STOCK = stockPricePen, exige precio de stock y unidades suficientes en tienda;
     * CONSOLIDADO = wholesalePricePen (0 si no tiene).
     */
    private double backendUnitPrice(Product product, String channel, int quantity,
                                    java.util.Map<Long, Integer> retailStock) {
        if ("STOCK".equals(channel)) {
            if (product.getStockPricePen() == null) {
                throw new IllegalArgumentException(product.getBrand() + " " + product.getName() + " no está disponible en stock.");
            }
            Integer stockQty = retailStock.get(product.getId());
            if (stockQty == null || stockQty < quantity) {
                throw new IllegalArgumentException("No hay stock suficiente de " + product.getBrand() + " " + product.getName() + ".");
            }
            return product.getStockPricePen();
        }
        return product.getWholesalePricePen() != null ? product.getWholesalePricePen() : 0;
    }

    /** Congela costo y peso del producto en el item (misma base que definio su precio). */
    private void snapshotCost(OrderItem item, Product product) {
        Double costUsd = costBasis.basisCostUsdOrLegacy(product);
        item.setUnitCostUsdSnapshot(costUsd);
        item.setWeightGSnapshot(product.getWeightG() != null ? product.getWeightG() : 600);
    }

    @Transactional
    public void recalculateConsolidado(Long consolidadoId) {
        Consolidado c = getById(consolidadoId);
        List<Order> activeOrders = orderRepo.findByConsolidado_Id(consolidadoId).stream()
                .filter(o -> ACTIVE_STATUSES.contains(o.getPaymentStatus()))
                .filter(o -> !"STOCK".equals(o.getChannel()))          // los de stock no son del consolidado
                .filter(o -> !COMPRA_TIENDA.equals(o.getClientName())) // compras internas tampoco son ingreso de cliente
                .toList();

        int totalUnits = 0;
        int totalWeightG = 0;
        double subtotalProductsUsd = 0;
        double totalRevenuePen = 0;
        double landedCostPen = 0; // costo puesto en Perú por unidad (misma fórmula única del precio)

        // Con plan de compra CONFIRMADO, el costo por producto es el REAL decidido
        // (proveedor elegido por el optimizador), no el asumido al publicar el precio.
        Map<Long, Double> planCost = new HashMap<>();
        planRepo.findFirstByConsolidadoIdAndStatusOrderByCreatedAtDesc(consolidadoId, "CONFIRMED")
                .ifPresent(plan -> {
                    for (PurchasePlanLine l : plan.getLines()) {
                        if (l.getUnitCostUsd() != null) planCost.put(l.getProductId(), l.getUnitCostUsd());
                    }
                });

        for (Order order : activeOrders) {
            for (OrderItem item : order.getItems()) {
                int qty = item.getQuantity();
                Product p = item.getProduct();
                // Costo: plan confirmado > snapshot del pedido > base de costo viva.
                Double fromPlan = planCost.get(p.getId());
                double priceUsd = fromPlan != null ? fromPlan
                        : (item.getUnitCostUsdSnapshot() != null
                            ? item.getUnitCostUsdSnapshot()
                            : nz(costBasis.basisCostUsdOrLegacy(p)));
                int weightG = item.getWeightGSnapshot() != null
                        ? item.getWeightGSnapshot()
                        : (p.getWeightG() != null ? p.getWeightG() : 0);
                totalUnits += qty;
                totalWeightG += weightG * qty;
                subtotalProductsUsd += priceUsd * qty;
                totalRevenuePen += item.getSubtotalPen() != null ? item.getSubtotalPen() : 0;
                landedCostPen += pricing.landedPen(priceUsd, weightG) * qty;
            }
        }

        // Ganancia = Σ (precio de venta − costo puesto en Perú) por unidad. Coincide con el +20/perfume
        // del modelo de precios (Consolidado) y es ROBUSTA a cambios de T/C/courier: usa la misma
        // fórmula única (PricingService.landedPen) que define el precio, no un courier agregado aparte.
        double courierCostUsd = totalUnits > 0
                ? pricing.calculateTotalCourierCostUsd(totalWeightG, totalUnits) : 0;
        double profitPen = totalRevenuePen - landedCostPen;

        c.setTotalWeightG(totalWeightG);
        c.setTotalCostUsd(subtotalProductsUsd);
        c.setCourierCostUsd(courierCostUsd);
        c.setTotalInvestmentPen(Math.round(landedCostPen * 100.0) / 100.0);
        c.setTotalRevenuePen(Math.round(totalRevenuePen * 100.0) / 100.0);
        c.setProjectedProfitPen(Math.round(profitPen * 100.0) / 100.0);
        consolidadoRepo.save(c);
    }

    // --- Stock Purchase (Compra para Tienda) ---

    @Transactional
    public Order createStockPurchase(StockPurchaseRequest request) {
        // La compra de tienda tambien se hace despues del cierre (antes de ENTREGADO).
        // NO usa getOrCreateActive(): crearia un ABIERTO fantasma sin fechas.
        Consolidado active = consolidadoRepo
                .findFirstByStatusInOrderByCreatedAtDesc(List.of("ABIERTO", "CERRADO"))
                .orElseThrow(() -> new IllegalStateException(
                        "No hay consolidado activo para la compra de tienda. Abre uno primero."));

        Order order = new Order();
        order.setConsolidado(active);
        order.setClientName(COMPRA_TIENDA);
        order.setClientPhone("ADMIN");
        order.setPaymentStatus("VERIFICADO");

        java.util.Map<Long, Product> products = stockPurchaseProducts(request);
        for (StockPurchaseRequest.StockItem itemReq : request.getItems()) {
            Product product = products.get(itemReq.getProductId());

            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setProduct(product);
            item.setQuantity(itemReq.getQuantity());

            double costUsd = nz(costBasis.basisCostUsdOrLegacy(product));
            double landedCost = pricing.calculateLandedCostUsd(costUsd,
                    product.getWeightG() != null ? product.getWeightG() : 0);
            double costPen = pricing.calculateCostPen(landedCost);
            item.setUnitPricePen(Math.round(costPen * 100.0) / 100.0);
            snapshotCost(item, product);
            item.calculateSubtotal();
            order.getItems().add(item);
        }

        order.recalculateTotal();
        Order saved = orderRepo.save(order);

        // Generate order code
        saved.setOrderCode("CT-" + String.format("%04d", saved.getId()));
        saved = orderRepo.save(saved);

        recalculateConsolidado(active.getId());

        return saved;
    }

    public BreakdownSection previewStockPurchase(StockPurchaseRequest request) {
        List<OrderItem> items = new ArrayList<>();
        java.util.Map<Long, Product> products = stockPurchaseProducts(request);
        for (StockPurchaseRequest.StockItem itemReq : request.getItems()) {
            Product product = products.get(itemReq.getProductId());
            OrderItem item = new OrderItem();
            item.setProduct(product);
            item.setQuantity(itemReq.getQuantity());
            double costUsd = nz(costBasis.basisCostUsdOrLegacy(product));
            double landedCost = pricing.calculateLandedCostUsd(costUsd,
                    product.getWeightG() != null ? product.getWeightG() : 0);
            item.setUnitPricePen(Math.round(pricing.calculateCostPen(landedCost) * 100.0) / 100.0);
            item.calculateSubtotal();
            items.add(item);
        }
        return buildBreakdown(items, false);
    }

    /**
     * Productos de una compra de tienda (mismo error de siempre si alguno no existe) + gate NSO: con el gate activo
     * no se vuelve a comprar un perfume sin NSO; NsoBlockedException lista TODOS los bloqueados juntos.
     */
    private java.util.Map<Long, Product> stockPurchaseProducts(StockPurchaseRequest request) {
        java.util.Map<Long, Product> products = new LinkedHashMap<>();
        for (StockPurchaseRequest.StockItem itemReq : request.getItems()) {
            Product product = productRepo.findById(itemReq.getProductId())
                    .orElseThrow(() -> new RuntimeException("Product not found: " + itemReq.getProductId()));
            products.putIfAbsent(product.getId(), product);
        }
        nsoGate.assertPurchasable(products.values());
        return products;
    }

    // --- Full Breakdown (3 sections) ---

    public FullBreakdownResponse getFullBreakdown(Long consolidadoId) {
        List<Order> allOrders = orderRepo.findByConsolidado_Id(consolidadoId).stream()
                .filter(o -> ACTIVE_STATUSES.contains(o.getPaymentStatus()))
                .filter(o -> !"STOCK".equals(o.getChannel())) // los de stock no son del consolidado
                .toList();

        List<OrderItem> clientItems = new ArrayList<>();
        List<OrderItem> storeItems = new ArrayList<>();
        List<OrderItem> allItems = new ArrayList<>();
        int clientOrderCount = 0;
        int storeOrderCount = 0;

        for (Order order : allOrders) {
            boolean isStore = COMPRA_TIENDA.equals(order.getClientName());
            for (OrderItem item : order.getItems()) {
                allItems.add(item);
                if (isStore) {
                    storeItems.add(item);
                } else {
                    clientItems.add(item);
                }
            }
            if (isStore) storeOrderCount++;
            else clientOrderCount++;
        }

        BreakdownSection consolidado = buildBreakdown(clientItems, true);
        consolidado.setOrderCount(clientOrderCount);

        BreakdownSection miCompra = buildBreakdown(storeItems, false);
        miCompra.setOrderCount(storeOrderCount);

        BreakdownSection total = buildBreakdown(allItems, true);
        total.setOrderCount(allOrders.size());
        total.setTotalRevenuePen(consolidado.getTotalRevenuePen());
        total.setProfitPen(consolidado.getTotalRevenuePen() != null
                ? consolidado.getTotalRevenuePen() - total.getTotalInvestmentPen() : null);
        if (total.getProfitPen() != null && total.getTotalInvestmentPen() > 0) {
            total.setMarginPercent(total.getProfitPen() / total.getTotalInvestmentPen() * 100);
        }

        FullBreakdownResponse response = new FullBreakdownResponse();
        response.setConsolidado(consolidado);
        response.setMiCompra(miCompra);
        response.setTotal(total);
        return response;
    }

    private BreakdownSection buildBreakdown(List<OrderItem> items, boolean includeRevenue) {
        BreakdownSection s = new BreakdownSection();
        int totalUnits = 0;
        int weightPerfumesG = 0;
        double subtotalProductsUsd = 0;
        double totalRevenuePen = 0;

        // Aggregate quantity per product
        Map<Long, int[]> productQtyMap = new LinkedHashMap<>();
        Map<Long, Product> productMap = new HashMap<>();

        for (OrderItem item : items) {
            int qty = item.getQuantity();
            Product p = item.getProduct();
            totalUnits += qty;
            weightPerfumesG += (p.getWeightG() != null ? p.getWeightG() : 0) * qty;
            subtotalProductsUsd += (p.getPriceUsd() != null ? p.getPriceUsd() : 0) * qty;
            totalRevenuePen += item.getSubtotalPen() != null ? item.getSubtotalPen() : 0;

            productQtyMap.computeIfAbsent(p.getId(), k -> new int[]{0})[0] += qty;
            productMap.putIfAbsent(p.getId(), p);
        }

        // Build per-product counts sorted by quantity desc
        List<ProductCount> productCounts = productQtyMap.entrySet().stream()
                .map(e -> {
                    Product p = productMap.get(e.getKey());
                    return new ProductCount(p.getId(), p.getBrand(), p.getName(),
                            p.getMl() != null ? p.getMl() : 0, e.getValue()[0]);
                })
                .sorted(Comparator.comparingInt(ProductCount::getQuantity).reversed())
                .collect(Collectors.toList());
        s.setProductCounts(productCounts);

        int boxesNeeded = totalUnits > 0 ? pricing.calculateBoxesNeeded(totalUnits) : 0;
        int weightBoxesG = (int) (boxesNeeded * pricing.getBoxWeightG());
        int totalWeightG = weightPerfumesG + weightBoxesG;

        double courierCostUsd = totalUnits > 0
                ? pricing.calculateTotalCourierCostUsd(weightPerfumesG, totalUnits) : 0;
        double extraMiamiUsd = pricing.calculateExtraMiamiShipping(subtotalProductsUsd);
        double totalCostUsd = subtotalProductsUsd + courierCostUsd + extraMiamiUsd;
        double exchangeRate = pricing.getExchangeRate();
        double investmentPen = totalCostUsd * exchangeRate;

        s.setTotalUnits(totalUnits);
        s.setWeightPerfumesG(weightPerfumesG);
        s.setBoxesNeeded(boxesNeeded);
        s.setWeightBoxesG(weightBoxesG);
        s.setTotalWeightG(totalWeightG);
        s.setSubtotalProductsUsd(Math.round(subtotalProductsUsd * 100.0) / 100.0);
        s.setCourierCostUsd(Math.round(courierCostUsd * 100.0) / 100.0);
        s.setExtraMiamiUsd(Math.round(extraMiamiUsd * 100.0) / 100.0);
        s.setTotalCostUsd(Math.round(totalCostUsd * 100.0) / 100.0);
        s.setExchangeRate(exchangeRate);
        s.setTotalInvestmentPen(Math.round(investmentPen * 100.0) / 100.0);

        if (includeRevenue) {
            s.setTotalRevenuePen(Math.round(totalRevenuePen * 100.0) / 100.0);
            double profitPen = totalRevenuePen - investmentPen;
            s.setProfitPen(Math.round(profitPen * 100.0) / 100.0);
            if (investmentPen > 0) {
                s.setMarginPercent(Math.round(profitPen / investmentPen * 10000.0) / 100.0);
            }
        }

        return s;
    }
}
