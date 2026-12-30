package org.example.backendbvaberiaperfumes.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.backendbvaberiaperfumes.model.Consolidado;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.model.Product;
import org.example.backendbvaberiaperfumes.model.Promotion;
import org.example.backendbvaberiaperfumes.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Productos de belleza dentro del pedido, de punta a punta por HTTP y con base en memoria: precio puesto por el
 * servidor, reintentos sin duplicar, sumar y editar sin perder renglones, y que nada de los perfumes cambie.
 * Credenciales de correo vacías y envío anulado: no sale ningún correo.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:beautyordertest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.keep-alive.url=",
        "spring.mail.password=",
        "resend.api.key="
})
class BeautyOrderTest {

    static final String SOL = "tocobo-cica-cooling-sun-stick";          // 64 / 59 / 54
    static final String RELIEF = "beautyofjoseon-relief-sun";           // 74 / 68 / 62
    static final String PHONE = "955444333";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ConsolidadoService consolidados;
    @Autowired RetailService retail;
    @Autowired PricingService pricing;
    @Autowired BeautyOrderService beauty;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired ConsolidadoRepository consolidadoRepo;
    @Autowired ProductRepository productRepo;
    @Autowired PromotionRepository promoRepo;
    @Autowired OrderRepository orderRepo;
    @Autowired OrderItemRepository itemRepo;
    @Autowired OrderBeautyItemRepository beautyRepo;
    @MockitoSpyBean EmailService email;

    private static int ip = 1;
    private String origen;

    @BeforeEach
    void limpiar() {
        origen = "203.0.113." + ip++; // cada prueba, su propio visitante: el límite de consultas es por hora
        doNothing().when(email).sendNewOrderNotification(any());
        orderRepo.deleteAll();
        consolidadoRepo.deleteAll();
    }

    // ============================ ayudas ============================

    private Consolidado abrir() {
        Consolidado c = new Consolidado();
        c.setStatus("ABIERTO");
        c.setStartAt(Instant.now().minusSeconds(60));
        c.setEndsAt(Instant.now().plus(2, ChronoUnit.DAYS));
        return consolidadoRepo.save(c);
    }
    private void cerrar(Consolidado c) { c.setStatus("CERRADO"); consolidadoRepo.save(c); }

    private Product perfume() {
        Product p = new Product();
        p.setSku("PRUEBA-" + UUID.randomUUID());
        p.setBrand("Lattafa"); p.setName("Prueba " + p.getSku()); p.setMl(100); p.setWeightG(600);
        p.setAvailable(true); p.setArchived(false);
        p.setWholesalePricePen(150.0); p.setPriceUsd(20.0); p.setStockPricePen(180.0);
        return productRepo.save(p);
    }

    /** Pares slug, cantidad. */
    private List<Map<String, Object>> belleza(Object... x) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (int i = 0; i < x.length; i += 2) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("slug", x[i]); m.put("quantity", x[i + 1]);
            // Un precio inventado por el navegador no sirve de nada.
            m.put("unitPricePen", 1);
            l.add(m);
        }
        return l;
    }
    private Map<String, Object> pedido(List<Map<String, Object>> belleza) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("clientName", "Ana Prueba"); m.put("clientPhone", PHONE);
        m.put("deliveryMethod", "SHALOM"); m.put("shippingName", "Beto Prueba"); m.put("shippingDni", "00000001");
        m.put("shippingPhone", "911222333"); m.put("shippingDepartment", "Cusco"); m.put("shippingAgency", "Agencia Wanchaq");
        m.put("items", List.of());
        if (belleza != null) m.put("beautyItems", belleza);
        return m;
    }
    private Map<String, Object> con(Map<String, Object> m, String k, Object v) { m.put(k, v); return m; }
    private Map<String, Object> conPerfume(Map<String, Object> m, Product p, int n, String canal) {
        m.put("items", List.of(Map.of("productId", p.getId(), "quantity", n))); m.put("channel", canal); return m;
    }

    private MockHttpServletResponse llamar(MockHttpServletRequestBuilder rb, Object cuerpo) throws Exception {
        rb.header("CF-Connecting-IP", origen);
        if (cuerpo != null) rb.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cuerpo));
        return mvc.perform(rb).andReturn().getResponse();
    }
    private JsonNode leer(MockHttpServletResponse r) throws Exception { return json.readTree(r.getContentAsString(StandardCharsets.UTF_8)); }
    private JsonNode crear(Map<String, Object> m) throws Exception {
        MockHttpServletResponse r = llamar(post("/api/orders"), m);
        assertEquals(200, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
        return leer(r);
    }
    private String rechazo(Map<String, Object> m) throws Exception {
        long antes = orderRepo.count(), renglones = beautyRepo.count();
        MockHttpServletResponse r = llamar(post("/api/orders"), m);
        assertEquals(400, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(List.of(antes, renglones), List.of(orderRepo.count(), beautyRepo.count()), "un rechazo no guarda nada");
        return leer(r).get("message").asText();
    }
    private org.example.backendbvaberiaperfumes.model.Order enBase(JsonNode o) { return orderRepo.findByOrderCode(o.get("orderCode").asText()).orElseThrow(); }
    private JsonNode porCodigo(JsonNode orden) throws Exception { return leer(llamar(get("/api/orders/code/" + orden.get("orderCode").asText()), null)); }
    private String token() throws Exception {
        return leer(llamar(post("/api/auth/login"), Map.of("email", "admin@aromastudio.pe", "password", "admin123"))).get("token").asText();
    }
    private String admin() throws Exception { return "Bearer " + token(); }

    // ============================ precio ============================

    @Test
    void soloBelleza_precioDelServidor_sinSeparacionNiConsolidadoAbierto() throws Exception {
        cerrar(abrir()); // plazo vencido: la belleza no depende de él
        JsonNode o = crear(pedido(belleza(SOL, 2, RELIEF, 1)));
        assertEquals("STOCK", o.get("channel").asText());
        assertTrue(o.get("orderCode").asText().matches("AS-\\d{4,}"));
        assertEquals(64 * 2 + 74, o.get("totalPen").asDouble());
        assertEquals(0, o.get("depositAmountPen").asDouble());
        assertEquals(202, o.get("remainingPen").asDouble());
        assertNotNull(enBase(o).getConsolidadoId(), "anclado al más nuevo: si no, el panel no lo vería");
        assertFalse(o.has("requestKey"));
        JsonNode r = porCodigo(o).get("beautyItems").get(0);
        assertEquals(List.of(SOL, "Tocobo Cica Cooling Sun Stick (18 g)", 2, 64.0, 128.0),
                List.of(r.get("slug").asText(), r.get("productName").asText(), r.get("quantity").asInt(), r.get("unitPricePen").asDouble(), r.get("subtotalPen").asDouble()));
        verify(email, times(1)).sendNewOrderNotification(o.get("id").asLong());
    }

    @Test
    void tramosPorTotalDeUnidades() throws Exception {
        abrir();
        assertEquals(5 * 64, crear(pedido(belleza(SOL, 5))).get("totalPen").asDouble());
        assertEquals(3 * 59 + 3 * 68, crear(pedido(belleza(SOL, 3, RELIEF, 3))).get("totalPen").asDouble());
        assertEquals(11 * 59, crear(pedido(belleza(SOL, 11))).get("totalPen").asDouble());
        assertEquals(12 * 54, crear(pedido(belleza(SOL, 12))).get("totalPen").asDouble());
        JsonNode junto = crear(pedido(belleza(SOL, 3, SOL, 3)));
        assertEquals(List.of(1, 6 * 59.0), List.of(junto.get("beautyItems").size(), junto.get("totalPen").asDouble()));
        assertEquals(120 * 54, crear(pedido(belleza(SOL, 120))).get("totalPen").asDouble());
    }

    @Test
    void rechazosConMensajeClaro() throws Exception {
        abrir();
        for (BeautyOrderService.Entry e : beauty.priceList().values()) {
            if (e.prices() == null) assertTrue(rechazo(pedido(belleza(SOL, 1, e.slug(), 1))).startsWith(e.name() + " no se puede pedir por la web"));
        }
        for (Object malo : Arrays.asList("no-existe", "", null)) assertTrue(rechazo(pedido(belleza(malo, 1))).contains("ya no está a la venta"));
        for (Object n : Arrays.asList(0, -3, null)) assertTrue(rechazo(pedido(belleza(SOL, n))).contains("debe ser 1 o más"));
        assertTrue(rechazo(pedido(belleza(SOL, 121))).contains("hasta 120"));
        assertTrue(rechazo(pedido(belleza(SOL, Integer.MAX_VALUE, SOL, Integer.MAX_VALUE))).contains("hasta 120"));
        assertTrue(rechazo(con(pedido(belleza(SOL, 1)), "requestKey", "corta")).contains("Actualiza la página"));
        verify(email, never()).sendNewOrderNotification(any());
    }

    @Test
    void sinNingunConsolidado_seRegistra_yElPanelLoAtiendeSinFallar() throws Exception {
        String t = admin();
        for (String accion : List.of("verify-deposit", "verify", "verify-rest", "reject")) {
            JsonNode o = crear(pedido(belleza(SOL, 1)));
            assertNull(enBase(o).getConsolidadoId());
            assertEquals(200, llamar(put("/api/orders/" + o.get("id") + "/" + accion).header("Authorization", t), Map.of()).getStatus(), accion);
            if (accion.equals("reject")) {
                assertEquals(200, llamar(delete("/api/orders/" + o.get("id")).header("Authorization", t), null).getStatus());
                assertTrue(beautyRepo.findByOrderIdOrderById(o.get("id").asLong()).isEmpty());
            }
        }
    }

    // ============================ perfumes intactos ============================

    @Test
    void encargoMixto_noCambiaSeparacionNiNumerosDelConsolidado() throws Exception {
        Consolidado c = abrir();
        Product p = perfume();
        String t = admin();
        JsonNode solo = crear(conPerfume(pedido(null), p, 3, "CONSOLIDADO"));
        consolidados.verifyDeposit(solo.get("id").asLong(), "x");
        JsonNode numeros = json.valueToTree(consolidadoRepo.findById(c.getId()).orElseThrow());
        JsonNode resumen = leer(llamar(get("/api/admin/operations").header("Authorization", t), null));
        JsonNode desglose = leer(llamar(get("/api/consolidados/" + c.getId() + "/breakdown").header("Authorization", t), null));
        orderRepo.deleteAll();

        JsonNode mixto = crear(conPerfume(pedido(belleza(SOL, 6)), p, 3, "CONSOLIDADO"));
        double separacion = 3 * pricing.getDepositPerUnit(), total = 450 + 6 * 59;
        assertEquals("CONSOLIDADO", mixto.get("channel").asText());
        assertEquals(List.of(total, separacion, total - separacion), List.of(mixto.get("totalPen").asDouble(), mixto.get("depositAmountPen").asDouble(), mixto.get("remainingPen").asDouble()));
        consolidados.verifyDeposit(mixto.get("id").asLong(), "x");

        JsonNode despues = json.valueToTree(consolidadoRepo.findById(c.getId()).orElseThrow());
        for (String k : List.of("totalWeightG", "totalCostUsd", "courierCostUsd", "totalInvestmentPen", "totalRevenuePen", "projectedProfitPen"))
            assertEquals(numeros.get(k), despues.get(k), k);
        assertTrue(numeros.get("totalRevenuePen").asDouble() == 450, "la comparación no es de ceros");
        assertEquals(resumen, leer(llamar(get("/api/admin/operations").header("Authorization", t), null)));
        assertEquals(desglose, leer(llamar(get("/api/consolidados/" + c.getId() + "/breakdown").header("Authorization", t), null)));
        assertEquals(Map.of(p.getId(), 3), consolidados.getActiveDemandByProduct(c.getId()));
    }

    @Test
    void stockMixtoConPack_descuentaSoloPerfumes_yBellezaAceptadaNoTocaInventarioNiGanancia() throws Exception {
        abrir();
        Product p = perfume();
        retail.addStock(p.getId(), 5, 100.0, "prueba");
        Promotion pack = new Promotion();
        pack.setName("Pack prueba"); pack.setPricePen(200.0); pack.setProfitPen(30.0); pack.setStockQty(4); pack.setActive(true);
        pack = promoRepo.save(pack);
        int ventas = retail.getAllSales().size();
        double ganancia = retail.getTotalProfit();

        JsonNode sola = crear(pedido(belleza(SOL, 2)));
        consolidados.verifyDeposit(sola.get("id").asLong(), null);
        assertEquals("VERIFICADO", porCodigo(sola).get("paymentStatus").asText());
        assertEquals(List.of(5, ventas, ganancia), List.of(retail.getStockByProduct().get(p.getId()), retail.getAllSales().size(), retail.getTotalProfit()));

        Map<String, Object> m = conPerfume(pedido(belleza(SOL, 1)), p, 2, "STOCK");
        m.put("promotions", List.of(Map.of("promotionId", pack.getId(), "quantity", 1)));
        JsonNode mixto = crear(m);
        assertEquals(360 + 200 + 64, mixto.get("totalPen").asDouble());
        assertEquals(3 * pricing.getDepositPerUnit(), mixto.get("depositAmountPen").asDouble());
        consolidados.verifyDeposit(mixto.get("id").asLong(), null);
        assertEquals(List.of(3, ventas + 1, 3), List.of(retail.getStockByProduct().get(p.getId()), retail.getAllSales().size(), promoRepo.findById(pack.getId()).orElseThrow().getStockQty()));
    }

    // ============================ sumar y editar ============================

    @Test
    void sumarBelleza_recalculaTramo_sinTocarLoDemas() throws Exception {
        Consolidado c = abrir();
        JsonNode o = crear(con(conPerfume(pedido(belleza(SOL, 4)), perfume(), 3, "CONSOLIDADO"), "yapeReference", "op-1"));
        cerrar(c); // con el plazo vencido todavía puede sumar belleza
        JsonNode s = crear(con(pedido(belleza(SOL, 1, RELIEF, 1)), "existingOrderCode", o.get("orderCode").asText()));
        assertEquals(o.get("id"), s.get("id"));
        assertEquals(450 + 5 * 59 + 68, s.get("totalPen").asDouble());
        for (String k : List.of("channel", "paymentStatus", "depositAmountPen", "items")) assertEquals(o.get(k), s.get(k), k);

        Map<String, Object> otroCelular = con(pedido(belleza(SOL, 1)), "existingOrderCode", o.get("orderCode").asText());
        otroCelular.put("clientPhone", "900000000");
        assertTrue(rechazo(otroCelular).contains("celular"));
        assertTrue(rechazo(con(pedido(belleza(SOL, 115)), "existingOrderCode", o.get("orderCode").asText())).contains("hasta 120"));
        consolidados.verifyDeposit(o.get("id").asLong(), "x");
        assertTrue(rechazo(con(pedido(belleza(SOL, 1)), "existingOrderCode", o.get("orderCode").asText())).contains("ya fue atendido"));
    }

    @Test
    void sumar_nuncaSubeUnPrecioCongelado() throws Exception {
        abrir();
        Order o = orderRepo.findById(crear(pedido(belleza(SOL, 1))).get("id").asLong()).orElseThrow();
        var renglon = beautyRepo.findByOrderIdOrderById(o.getId()).get(0);
        renglon.price(1, 50); // comprado cuando costaba menos
        beautyRepo.save(renglon);
        JsonNode s = crear(con(pedido(belleza(SOL, 2)), "existingOrderCode", o.getOrderCode()));
        assertEquals(150, s.get("totalPen").asDouble());
    }

    @Test
    void editarPerfumes_conservaLaBelleza() throws Exception {
        abrir();
        Product p = perfume();
        JsonNode o = crear(conPerfume(pedido(belleza(SOL, 6)), p, 3, "CONSOLIDADO"));
        JsonNode antes = porCodigo(o).get("beautyItems");
        Map<String, Object> m = conPerfume(pedido(belleza(RELIEF, 40)), p, 4, "CONSOLIDADO"); // la belleza de aquí se ignora
        m.put("existingOrderCode", o.get("orderCode").asText());
        MockHttpServletResponse r = llamar(put("/api/orders/edit-by-client"), m);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode e = porCodigo(o);
        assertEquals(antes, e.get("beautyItems"));
        assertEquals(List.of(600 + 6 * 59.0, 4 * pricing.getDepositPerUnit()), List.of(e.get("totalPen").asDouble(), e.get("depositAmountPen").asDouble()));

        m.put("items", List.of());
        assertEquals(200, llamar(put("/api/orders/edit-by-client"), m).getStatus());
        e = porCodigo(o);
        assertEquals(List.of(antes, 6 * 59.0, 0.0), List.of(e.get("beautyItems"), e.get("totalPen").asDouble(), e.get("depositAmountPen").asDouble()));
    }

    // ============================ reintentos ============================

    @Test
    void mismaClave_mismoPedido_unSoloCorreo() throws Exception {
        abrir();
        Map<String, Object> m = con(pedido(belleza(SOL, 2)), "requestKey", UUID.randomUUID().toString());
        JsonNode a = crear(m), b = crear(m);
        assertEquals(a.get("orderCode"), b.get("orderCode"));
        assertEquals(List.of(1L, 1), List.of(orderRepo.count(), b.get("beautyItems").size()));
        assertFalse(b.get("detailsChanged").asBoolean());
        JsonNode c = crear(con(new HashMap<>(m), "clientPhone", "900000009"));
        assertEquals(List.of(a.get("orderCode"), true), List.of(c.get("orderCode"), c.get("detailsChanged").asBoolean()), "avisa el cambio sin devolver los datos");
        verify(email, times(1)).sendNewOrderNotification(any());

        Map<String, Object> suma = con(con(pedido(belleza(SOL, 1)), "existingOrderCode", a.get("orderCode").asText()), "requestKey", UUID.randomUUID().toString());
        assertEquals(3 * 64, crear(suma).get("totalPen").asDouble());
        assertEquals(3 * 64, crear(suma).get("totalPen").asDouble(), "reintentar una suma no suma otra vez");

        crear(pedido(belleza(SOL, 2))); crear(pedido(belleza(SOL, 2)));
        assertEquals(3, orderRepo.count(), "sin clave, como siempre: cada envío es un pedido");
    }

    @Test
    void mismaClave_enviosSimultaneos() throws Exception {
        abrir();
        Map<String, Object> nuevo = con(pedido(belleza(SOL, 2)), "requestKey", UUID.randomUUID().toString());
        Set<String> codigos = aLaVez(nuevo);
        assertEquals(1, codigos.size());
        assertEquals(1, orderRepo.count());
        verify(email, times(1)).sendNewOrderNotification(any());

        Map<String, Object> suma = con(con(pedido(belleza(SOL, 1)), "existingOrderCode", codigos.iterator().next()), "requestKey", UUID.randomUUID().toString());
        assertEquals(codigos, aLaVez(suma));
        assertEquals(3 * 64, orderRepo.findAll().get(0).getTotalPen());
        verify(email, times(2)).sendNewOrderNotification(any());
    }

    private Set<String> aLaVez(Map<String, Object> m) throws Exception {
        int n = 6;
        ExecutorService hilos = Executors.newFixedThreadPool(n);
        try {
            CyclicBarrier salida = new CyclicBarrier(n);
            List<Future<JsonNode>> f = new ArrayList<>();
            for (int i = 0; i < n; i++) f.add(hilos.submit(() -> { salida.await(); return crear(m); }));
            Set<String> codigos = new HashSet<>();
            for (Future<JsonNode> x : f) codigos.add(x.get(30, TimeUnit.SECONDS).get("orderCode").asText());
            return codigos;
        } finally { hilos.shutdownNow(); }
    }

    // ============================ pago al recibir y envío gratis ============================

    private Map<String, Object> aLima(String distrito, Object... belleza) {
        return con(con(pedido(belleza(belleza)), "deliveryMethod", "LIMA"), "shippingAddress", distrito);
    }
    private List<Boolean> marcas(JsonNode o) { return List.of(o.get("payOnDelivery").asBoolean(), o.get("freeShipping").asBoolean()); }

    @Test
    void pagoAlRecibir_soloBellezaEnDistritosConReparto() throws Exception {
        abrir();
        Product p = perfume();
        for (String d : List.of("Miraflores", " rimac ", "JESÚS MARÍA", "Ventanilla", "Mi Peru")) {
            JsonNode o = crear(con(aLima(d, SOL, 1), "payOnDelivery", true));
            assertEquals(List.of(true, false), marcas(o), d);
            assertEquals(List.of(true, false), marcas(porCodigo(o)), "también en la consulta");
            assertEquals(List.of("PENDIENTE_SEPARACION", 0.0, 64.0), List.of(o.get("paymentStatus").asText(), o.get("depositAmountPen").asDouble(), o.get("remainingPen").asDouble()));
        }
        assertEquals(List.of(false, false), marcas(crear(aLima("Miraflores", SOL, 1))), "si no lo pide, no");
        assertTrue(rechazo(con(aLima("Ancón", SOL, 1), "payOnDelivery", true)).contains("En ese distrito"));
        for (String d : Arrays.asList("", null, "Lima")) assertTrue(rechazo(con(aLima(d, SOL, 1), "payOnDelivery", true)).contains("En ese distrito"));
        assertTrue(rechazo(con(pedido(belleza(SOL, 1)), "payOnDelivery", true)).contains("solo en Lima y Callao"));
        assertTrue(rechazo(con(conPerfume(con(con(pedido(null), "deliveryMethod", "LIMA"), "shippingAddress", "Lince"), p, 3, "CONSOLIDADO"), "payOnDelivery", true)).contains("por encargo no se pagan al recibir"));

        // Mixto: vale para la belleza; los perfumes siguen con su separación.
        JsonNode mixto = crear(con(conPerfume(aLima("Lince", SOL, 1), p, 3, "CONSOLIDADO"), "payOnDelivery", true));
        assertEquals(List.of(true, false), marcas(mixto));
        assertEquals(3 * pricing.getDepositPerUnit(), mixto.get("depositAmountPen").asDouble());
    }

    @Test
    void pagoAlRecibir_perfumesEnStock_solosOConBelleza_sinSeparacion() throws Exception {
        abrir();
        Product p = perfume();
        retail.addStock(p.getId(), 20, 100.0, "prueba");
        double porUnidad = pricing.getDepositPerUnit();
        Map<String, Object> lima = con(con(pedido(null), "deliveryMethod", "LIMA"), "shippingAddress", "Lince");
        JsonNode solo = crear(con(conPerfume(new LinkedHashMap<>(lima), p, 2, "STOCK"), "payOnDelivery", true));
        assertEquals(List.of(true, false), marcas(solo), "el envío gratis cuenta solo la belleza, aunque pase de S/ 149");
        assertEquals(List.of(360.0, 0.0, 360.0), List.of(solo.get("totalPen").asDouble(), solo.get("depositAmountPen").asDouble(), solo.get("remainingPen").asDouble()));
        String correo = html(solo);
        assertTrue(correo.contains("<b>Al recibir</b>: S/ 375.00 (envío S/ 15.00 incluido)"));
        assertFalse(correo.toLowerCase().contains("separación"));
        JsonNode normal = crear(conPerfume(new LinkedHashMap<>(lima), p, 2, "STOCK"));
        assertEquals(List.of(false, 2 * porUnidad), List.of(normal.get("payOnDelivery").asBoolean(), normal.get("depositAmountPen").asDouble()), "sin pedirlo, como siempre");

        JsonNode mixto = crear(con(conPerfume(aLima("Lince", SOL, 3), p, 1, "STOCK"), "payOnDelivery", true));
        assertEquals(List.of(true, true), marcas(mixto));
        assertEquals(List.of(372.0, 0.0), List.of(mixto.get("totalPen").asDouble(), mixto.get("depositAmountPen").asDouble()));
        assertTrue(html(mixto).contains("<b>Al recibir</b>: S/ 372.00</td>"));

        // Editar o sumar no hace aparecer una separación; pasar a provincia trae la de todas sus unidades.
        String code = solo.get("orderCode").asText();
        Map<String, Object> m = con(conPerfume(new LinkedHashMap<>(lima), p, 3, "STOCK"), "existingOrderCode", code);
        JsonNode e = leer(llamar(put("/api/orders/edit-by-client"), m));
        assertEquals(List.of(540.0, 0.0, true), List.of(e.get("totalPen").asDouble(), e.get("depositAmountPen").asDouble(), e.get("payOnDelivery").asBoolean()));
        assertEquals(0, crear(con(conPerfume(new LinkedHashMap<>(lima), p, 1, "STOCK"), "existingOrderCode", code)).get("depositAmountPen").asDouble());
        JsonNode lejos = crear(con(conPerfume(pedido(null), p, 1, "STOCK"), "existingOrderCode", code));
        assertEquals(List.of(false, 5 * porUnidad), List.of(lejos.get("payOnDelivery").asBoolean(), lejos.get("depositAmountPen").asDouble()));

        for (Map<String, Object> malo : List.of(conPerfume(pedido(null), p, 1, "STOCK"), conPerfume(con(new LinkedHashMap<>(lima), "shippingAddress", "Ancón"), p, 1, "STOCK")))
            rechazo(con(malo, "payOnDelivery", true));
    }

    @Test
    void envioGratis_loCalculaElServidor_contandoSoloBelleza() throws Exception {
        abrir();
        // 1 a 5: S/ 64 y S/ 74. 128 no llega a 149; 192 sí, pero no a los 199 del tercer rango; 202 llega a los dos.
        assertFalse(crear(aLima("Miraflores", SOL, 2)).get("freeShipping").asBoolean());
        assertTrue(crear(aLima("Miraflores", SOL, 3)).get("freeShipping").asBoolean());
        assertTrue(crear(aLima("Comas", SOL, 3)).get("freeShipping").asBoolean());
        assertFalse(crear(aLima("Puente Piedra", SOL, 3)).get("freeShipping").asBoolean());
        assertTrue(crear(aLima("Puente Piedra", SOL, 2, RELIEF, 1)).get("freeShipping").asBoolean());
        assertFalse(crear(aLima("Ancón", SOL, 12)).get("freeShipping").asBoolean(), "lejanos pagan siempre");
        assertFalse(crear(pedido(belleza(SOL, 12))).get("freeShipping").asBoolean(), "provincia paga siempre");
        assertFalse(crear(con(aLima("Miraflores", SOL, 1), "freeShipping", true)).get("freeShipping").asBoolean(), "no lo decide el navegador");
        assertFalse(crear(conPerfume(aLima("Miraflores", SOL, 1), perfume(), 3, "CONSOLIDADO")).get("freeShipping").asBoolean(), "los perfumes no suman");
    }

    @Test
    void alSumar_seRecalcula_yElPagoAlRecibirSigueAlDestino() throws Exception {
        abrir();
        JsonNode o = crear(con(aLima("Miraflores", SOL, 2), "payOnDelivery", true));
        String code = o.get("orderCode").asText();
        assertEquals(List.of(true, true), marcas(crear(con(aLima("Miraflores", SOL, 1), "existingOrderCode", code))), "sin decirlo, conserva lo que tenía");
        assertEquals(List.of(false, true), marcas(crear(con(con(aLima("Miraflores", SOL, 1), "existingOrderCode", code), "payOnDelivery", false))));
        crear(con(con(aLima("Miraflores", SOL, 1), "existingOrderCode", code), "payOnDelivery", true));
        assertEquals(List.of(false, false), marcas(crear(con(pedido(belleza(SOL, 1)), "existingOrderCode", code))), "ahora va a provincia: se paga antes");

        // Ya atendido: no se puede volver «al recibir» lo que quizá ya se pagó.
        Product p = perfume();
        JsonNode mixto = crear(conPerfume(aLima("Lince", SOL, 1), p, 3, "CONSOLIDADO"));
        consolidados.verifyDeposit(mixto.get("id").asLong(), "x");
        Map<String, Object> suma = con(conPerfume(aLima("Lince", SOL, 1), p, 3, "CONSOLIDADO"), "existingOrderCode", mixto.get("orderCode").asText());
        assertTrue(rechazo(con(suma, "payOnDelivery", true)).contains("ya fue atendido"));
    }

    @Test
    void reintento_conOtraFormaDePago_avisaQueQuedoLaPrimera() throws Exception {
        abrir();
        Map<String, Object> m = con(con(aLima("Lince", SOL, 1), "payOnDelivery", true), "requestKey", UUID.randomUUID().toString());
        crear(m);
        assertFalse(crear(m).get("detailsChanged").asBoolean());
        JsonNode otra = crear(con(new HashMap<>(m), "payOnDelivery", false));
        assertEquals(List.of(true, true), List.of(otra.get("detailsChanged").asBoolean(), otra.get("payOnDelivery").asBoolean()));
    }

    /** Pedidos guardados antes de estas columnas: vienen vacías y todo sigue funcionando. */
    @Test
    void pedidoDeAntes_sinLasColumnas() throws Exception {
        abrir();
        JsonNode o = crear(aLima("Lince", SOL, 3));
        assertEquals(1, jdbc.update("update orders set pay_on_delivery = null, free_shipping = null where id = ?", o.get("id").asLong()));
        assertEquals(List.of(false, false), marcas(porCodigo(o)));
        assertFalse(html(o).contains("Gratis"));
        assertEquals("YES", jdbc.queryForObject("select max(is_nullable) from information_schema.columns where lower(column_name) = 'pay_on_delivery'", String.class), "se puede agregar a una tabla con pedidos");
    }

    @Test
    void correo_diceSiPagaAlRecibirYSiElEnvioEsGratis() throws Exception {
        abrir();
        String normal = html(crear(aLima("Lince", SOL, 1)));
        assertFalse(normal.contains("Al recibir") || normal.contains("Gratis"));
        assertTrue(html(crear(con(aLima("Lince", SOL, 1), "payOnDelivery", true))).contains("<b>Al recibir</b>: S/ 79.00 (envío S/ 15.00 incluido)"));
        String gratis = html(crear(con(aLima("Lince", SOL, 3), "payOnDelivery", true)));
        assertTrue(gratis.contains("<b>Al recibir</b>: S/ 192.00</td>") && gratis.contains("<b>Gratis</b>"));
        assertTrue(html(crear(con(conPerfume(aLima("Lince", SOL, 1), perfume(), 3, "CONSOLIDADO"), "payOnDelivery", true))).contains("S/ 79.00 de belleza (envío S/ 15.00 incluido)"));
        JsonNode antes = crear(con(aLima("Lince", SOL, 1), "payOnDelivery", true));
        jdbc.update("update orders set shipping_pen = null where id = ?", antes.get("id").asLong());
        assertTrue(html(antes).contains("<b>Al recibir</b>: S/ 64.00 + envío"));
    }

    // ============================ correo y lista ============================

    @Test
    void correo_muestraLaBelleza_yElDePerfumesNoCambia() throws Exception {
        abrir();
        Product p = perfume();
        String solo = html(crear(pedido(belleza(SOL, 2))));
        for (String s : List.of("Tocobo Cica Cooling Sun Stick (18 g)", "x2", "S/ 64.00", "S/ 128.00", ">Belleza</td>", ">Producto</th>", "Cusco - Agencia Wanchaq", "00000001")) assertTrue(solo.contains(s), s);
        for (String s : List.of("Separación", "separación", "Consolidado", "Perfume<")) assertFalse(solo.contains(s), s);
        String mixto = html(crear(conPerfume(pedido(belleza(SOL, 2)), p, 3, "CONSOLIDADO")));
        for (String s : List.of(">Perfume</th>", "Lattafa Prueba", "Tocobo", "Consolidado (por encargo) + belleza", "Separación", "S/ 578.00", "text-align:right\">5</td>")) assertTrue(mixto.contains(s), s);
        String perfumes = html(crear(conPerfume(pedido(null), p, 3, "CONSOLIDADO")));
        assertTrue(perfumes.contains("Consolidado (por encargo)</td>") && perfumes.contains("notificación automática de separación"));
        assertFalse(perfumes.toLowerCase().contains("belleza"));
    }

    @Test
    void lima_elDistritoLlegaAlCorreoYNoALaRespuestaPublica() throws Exception {
        abrir();
        Map<String, Object> m = con(con(con(pedido(belleza(SOL, 1)), "deliveryMethod", "LIMA"), "shippingAddress", "Villa <b>Prueba</b>"), "requestKey", UUID.randomUUID().toString());
        JsonNode o = crear(m);
        assertFalse(o.toString().contains("Villa") || porCodigo(o).toString().contains("Villa"));
        assertTrue(html(o).contains("<b>Lima</b> (coordinar entrega)<br>Distrito: Villa &lt;b&gt;Prueba&lt;/b&gt;"));
        assertFalse(crear(m).get("detailsChanged").asBoolean());
        assertTrue(crear(con(new HashMap<>(m), "shippingAddress", "Lince")).get("detailsChanged").asBoolean());
        for (String sin : new String[]{"", null}) {
            String viejo = html(crear(con(con(pedido(belleza(SOL, 1)), "deliveryMethod", "LIMA"), "shippingAddress", sin)));
            assertTrue(viejo.contains("<b>Lima</b> (coordinar entrega)</td>") && !viejo.contains("Distrito"));
        }
    }
    private String html(JsonNode o) {
        Long id = o.get("id").asLong();
        return email.buildHtml(orderRepo.findById(id).orElseThrow(), itemRepo.findByOrderId(id), beautyRepo.findByOrderIdOrderById(id));
    }

    // ============================ revisión independiente ============================

    private String mensaje(MockHttpServletRequestBuilder rb, Object cuerpo) throws Exception {
        MockHttpServletResponse r = llamar(rb, cuerpo);
        assertEquals(400, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
        return leer(r).get("message").asText();
    }
    private Map<String, Object> renglon(Object id, Object n) { Map<String, Object> m = new HashMap<>(); m.put("productId", id); m.put("quantity", n); return m; }
    private Map<String, Object> pack(Object id, Object n) { Map<String, Object> m = new HashMap<>(); m.put("promotionId", id); m.put("quantity", n); return m; }
    private Promotion promo(int stock) {
        Promotion x = new Promotion();
        x.setName("Pack prueba"); x.setPricePen(100.0); x.setStockQty(stock); x.setActive(true);
        return promoRepo.save(x);
    }
    private int enTienda(Product p) { return retail.getStockByProduct().getOrDefault(p.getId(), 0); }
    private static final String GANANCIA = "select sum(profit_pen) from retail_sales where product_id = ?";
    private double enSoles(String sql, Product p) { Double d = jdbc.queryForObject(sql, Double.class, p.getId()); return d == null ? 0 : d; }
    private long ventas(JsonNode o) { return jdbc.queryForObject("select count(*) from retail_sales where order_id = ?", Long.class, o.get("id").asLong()); }

    @Test
    void cantidades_deUnoParaArriba_alCrearSumarYEditar() throws Exception {
        abrir();
        Product p = perfume();
        retail.addStock(p.getId(), 10, 50.0, "prueba");
        Promotion x = promo(5);
        for (String canal : List.of("STOCK", "CONSOLIDADO")) {
            String code = crear(conPerfume(pedido(null), p, 2, canal)).get("orderCode").asText();
            for (Object n : new Object[]{ 0, -1, null, 1001, Integer.MIN_VALUE }) {
                Map<String, Object> m = con(con(pedido(null), "channel", canal), "items", List.of(renglon(p.getId(), n)));
                rechazo(m);
                rechazo(con(m, "existingOrderCode", code));
                mensaje(put("/api/orders/edit-by-client"), m);
                m = con(con(pedido(belleza(SOL, 1)), "channel", canal), "promotions", List.of(pack(x.getId(), n)));
                rechazo(m);
                rechazo(con(m, "existingOrderCode", code));
                rechazo(pedido(belleza(SOL, 1, RELIEF, n)));
            }
            // Sin nada, o con un renglón que no dice qué es.
            for (Object items : new Object[]{ List.of(), null, List.of(renglon(null, 1)), List.of(renglon(99999999L, 1)), Collections.singletonList(null) }) {
                Map<String, Object> m = con(con(pedido(null), "channel", canal), "items", items);
                rechazo(m);
                rechazo(con(m, "existingOrderCode", code));
                mensaje(put("/api/orders/edit-by-client"), m);
            }
            mensaje(post("/api/orders"), con(con(pedido(null), "channel", canal), "items", List.of(renglon(p.getId(), 99999999999L))));
            assertEquals(canal.equals("STOCK") ? 360 : 300, orderRepo.findByOrderCode(code).orElseThrow().getTotalPen(), "ningún rechazo tocó el pedido");
        }
        // Quitar todos los perfumes de un pedido con belleza sigue permitido.
        JsonNode mixto = crear(conPerfume(pedido(belleza(SOL, 1)), p, 2, "CONSOLIDADO"));
        MockHttpServletResponse r = llamar(put("/api/orders/edit-by-client"), con(pedido(null), "existingOrderCode", mixto.get("orderCode").asText()));
        assertEquals(64, leer(r).get("totalPen").asDouble());
    }

    @Test
    void stock_seComparaConLaSumaDeLosRenglones() throws Exception {
        abrir();
        Product p = perfume();
        retail.addStock(p.getId(), 3, 50.0, "prueba");
        Promotion x = promo(3);
        Map<String, Object> base = con(pedido(null), "channel", "STOCK");
        assertTrue(rechazo(con(new HashMap<>(base), "items", List.of(renglon(p.getId(), 2), renglon(p.getId(), 2)))).contains("No hay stock suficiente"));
        rechazo(con(new HashMap<>(base), "promotions", List.of(pack(x.getId(), 2), pack(x.getId(), 2))));
        JsonNode o = crear(con(con(new HashMap<>(base), "items", List.of(renglon(p.getId(), 1), renglon(p.getId(), 1))), "promotions", List.of(pack(x.getId(), 1), pack(x.getId(), 1))));
        assertEquals(List.of(1, 560.0), List.of(o.get("items").size(), o.get("totalPen").asDouble()));
        // Al sumar cuenta también lo que el pedido ya tenía apartado.
        String code = o.get("orderCode").asText();
        rechazo(con(conPerfume(pedido(null), p, 2, "STOCK"), "existingOrderCode", code));
        rechazo(con(con(new HashMap<>(base), "promotions", List.of(pack(x.getId(), 2))), "existingOrderCode", code));
        assertEquals(840, crear(con(con(conPerfume(pedido(null), p, 1, "STOCK"), "promotions", List.of(pack(x.getId(), 1))), "existingOrderCode", code)).get("totalPen").asDouble());
        // Aceptado: ya salió de la tienda, no se cuenta dos veces.
        consolidados.verifyDeposit(o.get("id").asLong(), "");
        assertEquals(List.of(0, 0), List.of(enTienda(p), promoRepo.findById(x.getId()).orElseThrow().getStockQty()));
        retail.addStock(p.getId(), 1, 50.0, "prueba");
        assertEquals(1020, crear(con(conPerfume(pedido(null), p, 1, "STOCK"), "existingOrderCode", code)).get("totalPen").asDouble());
        consolidados.verifyDeposit(o.get("id").asLong(), "");
        assertEquals(List.of(0, 2L), List.of(enTienda(p), ventas(o)), "al volver a aceptar solo descuenta lo nuevo");
    }

    @Test
    void rechazarUnAceptado_devuelveStockYVenta_unaSolaVez() throws Exception {
        abrir();
        Product p = perfume();
        retail.addStock(p.getId(), 1, 50.0, "lote 1");
        retail.addStock(p.getId(), 4, 80.0, "lote 2");
        Promotion x = promo(5);
        double valor = enSoles("select sum(quantity * cost_per_unit_pen) from retail_inventory where product_id = ?", p), ganancia = enSoles(GANANCIA, p);
        JsonNode o = crear(con(conPerfume(pedido(null), p, 3, "STOCK"), "promotions", List.of(pack(x.getId(), 2))));
        Long id = o.get("id").asLong();
        String auth = admin();
        for (int vuelta = 0; vuelta < 2; vuelta++) {
            for (int i = 0; i < 2; i++) consolidados.verifyDeposit(id, "");
            assertEquals(List.of(2, 3, 1L), List.of(enTienda(p), promoRepo.findById(x.getId()).orElseThrow().getStockQty(), ventas(o)));
            for (int i = 0; i < 2; i++) assertEquals(200, llamar(put("/api/orders/" + id + "/reject").header("Authorization", auth), null).getStatus());
            assertEquals(List.of(5, 5, 0L), List.of(enTienda(p), promoRepo.findById(x.getId()).orElseThrow().getStockQty(), ventas(o)));
            assertEquals(valor, enSoles("select sum(quantity * cost_per_unit_pen) from retail_inventory where product_id = ?", p), 0.02, "vuelve a su costo");
            assertEquals(ganancia, enSoles(GANANCIA, p));
        }
        // Rechazar uno que nunca se aceptó no devuelve nada; cobrarlo de frente sí descuenta.
        JsonNode otro = crear(conPerfume(pedido(null), p, 1, "STOCK"));
        consolidados.rejectPayment(otro.get("id").asLong());
        assertEquals(5, enTienda(p));
        consolidados.verifyRestPayment(otro.get("id").asLong(), "");
        assertEquals(List.of(4, "PAGADO"), List.of(enTienda(p), enBase(otro).getPaymentStatus()));
        consolidados.verifyRestPayment(otro.get("id").asLong(), "");
        assertEquals(4, enTienda(p));
    }

    @Test
    void celular_peruano_ySeReconoceComoSeaQueLoEscriba() throws Exception {
        abrir();
        for (String malo : List.of("999", "812345678", "9123456789", "+54 911222333", "Miraflores")) assertTrue(rechazo(con(pedido(belleza(SOL, 1)), "clientPhone", malo)).contains("celular"), malo);
        String code = null;
        for (String bueno : List.of("955444333", " 955 444 333 ", "+51 955 444 333", "51955444333", "+51-955-444-333")) {
            JsonNode o = crear(con(pedido(belleza(SOL, 1)), "clientPhone", bueno));
            assertEquals(bueno.trim(), enBase(o).getClientPhone(), "se guarda como lo escribió: la web publicada lo compara entero");
            code = o.get("orderCode").asText();
        }
        assertEquals(128, crear(con(con(pedido(belleza(SOL, 1)), "clientPhone", "955 444 333"), "existingOrderCode", code)).get("totalPen").asDouble());
        rechazo(con(con(pedido(belleza(SOL, 1)), "clientPhone", "955444334"), "existingOrderCode", code));
    }

    @Test
    void limiteDePedidosNuevosPorConexion_reintentosYSumasNoCuentan() throws Exception {
        abrir();
        Map<String, Object> m = con(pedido(belleza(SOL, 1)), "requestKey", UUID.randomUUID().toString());
        String code = crear(m).get("orderCode").asText();
        for (int i = 0; i < 12; i++) { crear(m); rechazo(pedido(belleza(SOL, 0))); }
        for (int i = 0; i < 9; i++) crear(pedido(belleza(SOL, 1)));
        MockHttpServletResponse r = llamar(post("/api/orders").header("X-Forwarded-For", "198.51.100.7"), pedido(belleza(SOL, 1)));
        assertEquals(429, r.getStatus());
        assertTrue(leer(r).get("message").asText().contains("WhatsApp"));
        assertEquals(10, orderRepo.count());
        crear(m);
        crear(con(pedido(belleza(SOL, 1)), "existingOrderCode", code));
        assertEquals(200, llamar(post("/api/orders").header("Authorization", admin()), pedido(belleza(SOL, 1))).getStatus(), "el panel no tiene tope");
        origen = "203.0.113.252";
        crear(pedido(belleza(SOL, 1)));
    }

    @Test
    void sumasALaVez_totalYRenglonesCuadran() throws Exception {
        abrir();
        Product p = perfume();
        JsonNode o = crear(conPerfume(pedido(belleza(SOL, 1)), p, 1, "CONSOLIDADO"));
        Map<String, Object> suma = con(conPerfume(pedido(belleza(SOL, 1)), p, 1, "CONSOLIDADO"), "existingOrderCode", o.get("orderCode").asText());
        ExecutorService hilos = Executors.newFixedThreadPool(8);
        try {
            Callable<Integer> tarea = () -> llamar(post("/api/orders"), suma).getStatus();
            for (Future<Integer> f : hilos.invokeAll(Collections.nCopies(12, tarea))) assertEquals(200, f.get());
        } finally { hilos.shutdown(); }
        JsonNode fin = porCodigo(o);
        assertEquals(List.of(1, 13, 1, 13), List.of(fin.get("items").size(), fin.at("/items/0/quantity").asInt(), fin.get("beautyItems").size(), fin.at("/beautyItems/0/quantity").asInt()));
        assertEquals(13 * 150 + fin.at("/beautyItems/0/subtotalPen").asDouble(), fin.get("totalPen").asDouble());
        assertEquals(fin.get("totalPen").asDouble(), fin.get("depositAmountPen").asDouble() + fin.get("remainingPen").asDouble());
    }

    @Test
    void reintentoDeUnIntentoAnterior_noDuplica() throws Exception {
        abrir();
        Map<String, Object> a = con(pedido(belleza(SOL, 1)), "requestKey", UUID.randomUUID().toString());
        String code = crear(a).get("orderCode").asText();
        List<Map<String, Object>> sumas = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            sumas.add(con(con(pedido(belleza(SOL, 1)), "requestKey", UUID.randomUUID().toString()), "existingOrderCode", code));
            crear(sumas.get(i));
        }
        for (Map<String, Object> m : List.of(a, sumas.get(0), sumas.get(1), sumas.get(2))) assertEquals(List.of(code, 256.0), List.of(crear(m).get("orderCode").asText(), crear(m).get("totalPen").asDouble()));
        assertEquals(1, orderRepo.count());
    }

    /** La web publicada, al sumar, manda «LIMA» y los datos en blanco aunque el pedido vaya a provincia. */
    @Test
    void sumarSinDatosDeEnvio_conservaLosGuardados() throws Exception {
        abrir();
        JsonNode o = crear(pedido(belleza(SOL, 1)));
        String code = o.get("orderCode").asText();
        Map<String, Object> vacio = con(con(pedido(belleza(SOL, 1)), "existingOrderCode", code), "deliveryMethod", "LIMA");
        for (String k : List.of("shippingName", "shippingDni", "shippingPhone", "shippingAddress", "shippingDepartment", "shippingAgency")) vacio.put(k, "");
        crear(vacio);
        Order x = enBase(o);
        assertEquals(List.of("SHALOM", "Beto Prueba", "00000001", "911222333", "Cusco", "Agencia Wanchaq"),
                List.of(x.getDeliveryMethod(), x.getShippingName(), x.getShippingDni(), x.getShippingPhone(), x.getShippingDepartment(), x.getShippingAgency()));
        // Cambiar de verdad el destino sí se aplica, y no deja la agencia vieja.
        crear(con(vacio, "shippingAddress", "Lince"));
        x = enBase(o);
        assertEquals(List.of("LIMA", "Lince", ""), List.of(x.getDeliveryMethod(), x.getShippingAddress(), x.getShippingAgency()));
        crear(con(vacio, "shippingAddress", ""));
        assertEquals("Lince", enBase(o).getShippingAddress());
    }

    @Test
    void textosQueNoEntran_dan400Claro() throws Exception {
        abrir();
        for (String k : List.of("clientName", "clientPhone", "channel", "deliveryMethod", "shippingName", "shippingDni", "shippingPhone", "shippingAddress",
                "shippingDepartment", "shippingAgency", "yapeReference", "existingOrderCode")) {
            for (String v : List.of("9".repeat(300), "Ana\u0000Prueba")) {
                String m = rechazo(con(pedido(belleza(SOL, 1)), k, v));
                assertTrue(m.contains("no puede pasar de") || m.contains("no se puede leer"), k + ": " + m);
            }
        }
        for (String k : List.of("clientName", "clientPhone")) assertTrue(rechazo(con(pedido(belleza(SOL, 1)), k, " ")).contains("Completa"));
        assertTrue(mensaje(post("/api/orders"), "no soy un pedido").contains("No pudimos leer"));
        // Sumar muchas veces acumula la referencia de pago sin pasarse de la columna.
        Product p = perfume();
        String code = crear(con(conPerfume(pedido(null), p, 1, "CONSOLIDADO"), "yapeReference", "A".repeat(190))).get("orderCode").asText();
        crear(con(con(conPerfume(pedido(null), p, 1, "CONSOLIDADO"), "yapeReference", "B".repeat(190)), "existingOrderCode", code));
        assertEquals(255, orderRepo.findByOrderCode(code).orElseThrow().getYapeReference().length());
    }

    @Test
    void envio_loCalculaElServidor_alCrearSumarYEditar() throws Exception {
        abrir();
        Product p = perfume();
        Map<String, Double> casos = new LinkedHashMap<>();
        casos.put(" RIMAC ", 15.0); casos.put("Comas", 18.0); casos.put("Lurín", 30.0); casos.put("Ancón", null); casos.put("Luna", null);
        for (var c : casos.entrySet()) {
            JsonNode o = crear(aLima(c.getKey(), SOL, 1));
            assertEquals(c.getValue(), enBase(o).getShippingPen(), c.getKey());
            assertTrue(o.has("shippingPen") && porCodigo(o).has("shippingPen"));
            assertEquals(64, o.get("totalPen").asDouble(), "el envío va aparte del total");
        }
        assertEquals(0, crear(aLima("Lince", SOL, 3)).get("shippingPen").asDouble(), "gratis");
        assertEquals(15, crear(conPerfume(aLima("Lince", SOL, 1), p, 9, "CONSOLIDADO")).get("shippingPen").asDouble());

        // Provincia: hasta 5 unidades, contando todo lo que viaja.
        JsonNode o = crear(conPerfume(pedido(belleza(SOL, 2)), p, 3, "CONSOLIDADO"));
        String code = o.get("orderCode").asText();
        assertEquals(20, o.get("shippingPen").asDouble());
        assertTrue(crear(con(pedido(belleza(SOL, 1)), "existingOrderCode", code)).get("shippingPen").isNull());
        Map<String, Object> menos = con(conPerfume(pedido(null), p, 2, "CONSOLIDADO"), "existingOrderCode", code);
        assertEquals(20, leer(llamar(put("/api/orders/edit-by-client"), menos)).get("shippingPen").asDouble());
        assertTrue(leer(llamar(put("/api/orders/edit-by-client"), conPerfume(menos, p, 3, "CONSOLIDADO"))).get("shippingPen").isNull());

        // Sumar cambiando el destino, y llegar al envío gratis.
        JsonNode l = crear(aLima("Lince", SOL, 1));
        assertEquals(30, crear(con(aLima("Lurín", SOL, 1), "existingOrderCode", l.get("orderCode").asText())).get("shippingPen").asDouble());
        assertEquals(0, crear(con(aLima("Lince", SOL, 1), "existingOrderCode", l.get("orderCode").asText())).get("shippingPen").asDouble());
    }

    @Test
    void envio_hastaCincoUnidadesAProvincia_ySinPrecioFijoNoSeDice() throws Exception {
        Order o = new Order();
        o.setDeliveryMethod("SHALOM");
        String base = new String(new org.springframework.core.io.ClassPathResource("envios-lima.json").getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(20.0, precio(base, o, 5));
        assertNull(precio(base, o, 6));
        o.setDeliveryMethod("LIMA"); o.setShippingAddress("Lince");
        assertEquals(15.0, precio(base, o, 6));
        for (String sin : List.of(base.replace("\"precioFijo\": true", "\"precioFijo\": false"), base.replace("\"precio\": 18", "\"precio\": 0"), base.replaceFirst("\"precio\": 20", "\"precio\": null"))) {
            assertNotEquals(base, sin);
            assertNull(precio(sin, o, 1));
        }
        o.setFreeShipping(true);
        assertEquals(0.0, precio(base.replace("\"precioFijo\": true", "\"precioFijo\": false"), o, 1), "gratis es 0 siempre");
    }
    private Double precio(String tarifas, Order o, int unidades) throws Exception {
        new DeliveryRates(json, new java.io.ByteArrayInputStream(tarifas.getBytes(StandardCharsets.UTF_8))).priceShipping(o, unidades);
        return o.getShippingPen();
    }

    /** Pagar el resto de los perfumes no cierra el pedido mientras la belleza se cobre al recibir. */
    @Test
    void encargoConBellezaAlRecibir_elRestoNoCierraElPedido() throws Exception {
        abrir();
        Product p = perfume();
        JsonNode o = crear(con(conPerfume(aLima("Lince", SOL, 1), p, 3, "CONSOLIDADO"), "payOnDelivery", true));
        Long id = o.get("id").asLong();
        String auth = admin();
        consolidados.verifyDeposit(id, "x");
        for (String estado : List.of("VERIFICADO", "PAGADO", "PAGADO")) {
            assertEquals(200, llamar(put("/api/orders/" + id + "/verify-rest").header("Authorization", auth), Map.of("yapeReference", "")).getStatus());
            assertEquals(estado, enBase(o).getPaymentStatus());
        }
        // Sin belleza al recibir, como siempre.
        JsonNode normal = crear(conPerfume(aLima("Lince", SOL, 1), p, 3, "CONSOLIDADO"));
        consolidados.verifyDeposit(normal.get("id").asLong(), "x");
        consolidados.verifyRestPayment(normal.get("id").asLong(), "x");
        assertEquals("PAGADO", enBase(normal).getPaymentStatus());
    }

    /** Una versión anterior no conoce las claves ni la belleza: la base las borra con el pedido. */
    @Test
    void borrarElPedidoDirectoEnLaBase_seLlevaSusTablasNuevas() throws Exception {
        abrir();
        JsonNode o = crear(con(pedido(belleza(SOL, 1)), "requestKey", UUID.randomUUID().toString()));
        assertEquals(1, jdbc.update("delete from orders where id = ?", o.get("id").asLong()));
        for (String t : List.of("order_request_keys", "order_beauty_items")) assertEquals(0L, jdbc.queryForObject("select count(*) from " + t, Long.class), t);
    }

    /** La lista del servidor se genera desde la web: si alguien cambia un precio en un solo lado, esto falla. */
    @Test
    void mismosPreciosQueLaWeb() throws Exception {
        Path web = Path.of("../pagina-web/public/contenido/belleza.json");
        assumeTrue(Files.exists(web), "la web no está en esta máquina");
        Map<String, String> deLaWeb = new TreeMap<>(), delServidor = new TreeMap<>();
        for (JsonNode p : json.readTree(Files.readString(web)).get("productos")) {
            if (!p.path("visible").asBoolean()) continue;
            JsonNode x = p.get("precios");
            deLaWeb.put(p.get("slug").asText(), "directa".equals(p.path("venta").asText())
                    ? Arrays.toString(new double[]{ x.path("unidad").asDouble(x.get("caja6").asDouble()), x.get("caja6").asDouble(), x.get("caja12").asDouble() }) : "consultar");
        }
        beauty.priceList().forEach((k, e) -> delServidor.put(k, e.prices() == null ? "consultar" : Arrays.toString(e.prices())));
        assertEquals(deLaWeb, delServidor, "Arreglo: en pagina-web, node herramientas/precios-servidor.mjs --escribir");
    }

    /** Deja constancia de lo que hoy responde la consulta pública por código (sin iniciar sesión). */
}
