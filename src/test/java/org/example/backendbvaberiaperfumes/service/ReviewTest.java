package org.example.backendbvaberiaperfumes.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Table;
import org.example.backendbvaberiaperfumes.config.JwtUtil;
import org.example.backendbvaberiaperfumes.model.*;
import org.example.backendbvaberiaperfumes.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Opiniones: solo de quien compro, una por compra, y nada se ve hasta que el panel lo publica. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:reviewtest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop", "app.keep-alive.url=", "spring.mail.password=", "resend.api.key="
})
class ReviewTest {

    static final String SOL = "tocobo-cica-cooling-sun-stick", CEL = "955444333", BUENA = "Llegó rápido y era original.";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired EntityManager em;
    @Autowired ReviewRepository repo;
    @Autowired OrderRepository orders;
    @Autowired ProductRepository products;
    @Autowired ProductMergeService merges;

    private static int ip = 1, codigo = 1;
    private String origen;

    @BeforeEach
    void limpiar() { origen = "198.51.100." + ip++; repo.deleteAll(); orders.deleteAll(); }

    private Product perfume() {
        Product p = new Product();
        p.setSku("OPI-" + UUID.randomUUID()); p.setBrand("Lattafa"); p.setName("Yara"); p.setMl(100);
        return products.save(p);
    }

    private Order pedido(String estado, Product p) {
        Order o = new Order();
        o.setOrderCode("OP-" + codigo++); o.setClientName("ANA MARÍA PÉREZ SOTO"); o.setClientPhone("+51 955 444 333");
        o.setPaymentStatus(estado); o.setDeliveryMethod("SHALOM"); o.setShippingDepartment("LA LIBERTAD");
        OrderBeautyItem b = new OrderBeautyItem(o, SOL);
        b.setProductName("Tocobo Sun Stick"); b.price(1, 64);
        o.getBeautyItems().add(b);
        if (p != null) {
            OrderItem i = new OrderItem();
            i.setOrder(o); i.setProduct(p); i.setQuantity(1); i.setUnitPricePen(180.0); i.setSubtotalPen(180.0);
            o.getItems().add(i);
        }
        return orders.save(o);
    }

    private MockHttpServletResponse llamar(MockHttpServletRequestBuilder rb, Object cuerpo) throws Exception {
        rb.header("CF-Connecting-IP", origen);
        if (cuerpo != null) rb.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cuerpo));
        return mvc.perform(rb).andReturn().getResponse();
    }
    private MockHttpServletResponse panel(MockHttpServletRequestBuilder rb, Object cuerpo) throws Exception {
        return llamar(rb.header("Authorization", "Bearer " + jwt.generateToken("prueba@opiniones.pe")), cuerpo);
    }
    private JsonNode leer(MockHttpServletResponse r) throws Exception { return json.readTree(r.getContentAsString(StandardCharsets.UTF_8)); }

    private Map<String, Object> opinion(Order o, Object... extra) {
        Map<String, Object> m = new LinkedHashMap<>(Map.of("orderCode", o.getOrderCode(), "phone", CEL, "rating", 5, "text", BUENA));
        for (int i = 0; i < extra.length; i += 2) m.put((String) extra[i], extra[i + 1]);
        return m;
    }
    private MockHttpServletResponse opinar(Map<String, Object> m) throws Exception { return llamar(post("/api/reviews"), m); }
    private Long nueva(Order o, Object... extra) throws Exception {
        Set<Long> antes = new HashSet<>(repo.findAll().stream().map(Review::getId).toList());
        MockHttpServletResponse r = opinar(opinion(o, extra));
        assertEquals(200, r.getStatus(), r.getContentAsString(StandardCharsets.UTF_8));
        return repo.findAll().stream().map(Review::getId).filter(id -> !antes.contains(id)).findFirst().orElseThrow();
    }
    private void publicar(Long id) throws Exception { assertEquals(200, panel(post("/api/admin/reviews/" + id + "/publish"), null).getStatus()); }

    @Test
    void nadaSeVeHastaPublicar_yNoSaleNingunDatoPersonal() throws Exception {
        Order o = pedido("VERIFICADO", null);
        assertEquals("{\"average\":null,\"count\":0,\"stars\":{\"5\":0,\"4\":0,\"3\":0,\"2\":0,\"1\":0},\"reviews\":[]}",
                llamar(get("/api/reviews/store"), null).getContentAsString());
        Long id = nueva(o, "productSlug", SOL, "displayName", "Anita Pérez Soto 999888777");
        assertEquals(0, leer(llamar(get("/api/reviews").param("slug", SOL), null)).get("count").asInt());
        assertEquals(1, leer(panel(get("/api/admin/reviews/pending-count"), null)).get("pending").asInt());
        publicar(id);
        for (String ruta : List.of("/api/reviews?slug=" + SOL, "/api/reviews/store")) {
            String cuerpo = llamar(get(ruta), null).getContentAsString(StandardCharsets.UTF_8);
            JsonNode r = json.readTree(cuerpo).get("reviews").get(0);
            assertEquals(List.of("Anita P.", "La Libertad", "Tocobo Sun Stick", SOL),
                    List.of(r.get("name").asText(), r.get("place").asText(), r.get("bought").asText(), r.get("productSlug").asText()));
            assertTrue(r.get("month").asText().matches("\\d{4}-\\d{2}"));
            for (String secreto : List.of(o.getOrderCode(), CEL, "999888777", "Soto", "status", "createdAt")) assertFalse(cuerpo.contains(secreto), secreto);
        }
        assertEquals(400, llamar(get("/api/reviews"), null).getStatus());
        assertEquals(400, llamar(get("/api/reviews").param("slug", "\u0000"), null).getStatus());
    }

    @Test
    void soloPedidosTerminados() throws Exception {
        for (String s : List.of("PENDIENTE_SEPARACION", "SEPARADO", "PENDIENTE_RESTO", "RECHAZADO")) {
            MockHttpServletResponse r = opinar(opinion(pedido(s, null)));
            assertEquals(409, r.getStatus(), s);
            assertEquals("NO_ENTREGADO", leer(r).get("code").asText());
        }
        for (String s : List.of("PAGADO", "VERIFICADO")) nueva(pedido(s, null));
        // De tienda, «aceptado» no es cobrado; y al recibir se paga cuando llega.
        for (boolean alRecibir : new boolean[]{ false, true }) for (String canal : List.of("STOCK", "CONSOLIDADO")) {
            if (!alRecibir && canal.equals("CONSOLIDADO")) continue;
            Order o = pedido("VERIFICADO", null);
            o.setChannel(canal); o.setPayOnDelivery(alRecibir); orders.save(o);
            assertEquals("NO_ENTREGADO", leer(opinar(opinion(o))).get("code").asText());
            o.setPaymentStatus("PAGADO"); orders.save(o);
            nueva(o);
        }
        assertEquals(404, opinar(opinion(pedido("PAGADO", null), "orderCode", "OP-\u0000")).getStatus());
    }

    @Test
    void codigoInexistenteYCelularEquivocado_respondenIgual_yGastanIntentos() throws Exception {
        Order o = pedido("VERIFICADO", null);
        MockHttpServletResponse a = opinar(opinion(o, "orderCode", "OP-999999")), b = opinar(opinion(o, "phone", "911111111"));
        assertEquals(404, a.getStatus());
        assertEquals(a.getStatus() + a.getContentAsString(), b.getStatus() + b.getContentAsString());
        for (int i = 0; i < 8; i++) assertEquals(404, opinar(opinion(o, "phone", "92000000" + i)).getStatus());
        assertEquals(429, opinar(opinion(o)).getStatus(), "ni acertando: ya gasto los intentos de la hora");
        assertEquals(429, llamar(get("/api/orders/code/" + o.getOrderCode()).header("X-Order-Phone", CEL), null).getStatus(), "es el mismo contador");
        assertEquals(0, repo.count());
        // La tienda del panel guarda «ADMIN» como celular: no se puede opinar con el campo vacio.
        origen = "198.51.100.250";
        o.setClientPhone("ADMIN"); orders.save(o);
        assertEquals(400, opinar(opinion(o, "phone", "ADMIN")).getStatus());
    }

    @Test
    void unaPorProductoYUnaDeLaTienda() throws Exception {
        Product p = perfume();
        Order o = pedido("PAGADO", p);
        nueva(o); nueva(o, "productSlug", SOL);
        Long perfume = nueva(o, "productId", p.getId(), "orderCode", " " + o.getOrderCode().toLowerCase() + " ");
        assertEquals("Lattafa Yara", repo.findById(perfume).orElseThrow().getBought());
        assertEquals(200, opinar(opinion(o)).getStatus(), "reintento igual");
        MockHttpServletResponse otra = opinar(opinion(o, "text", "Cambié de idea, ahora pienso otra cosa."));
        assertEquals("409YA_OPINO", otra.getStatus() + leer(otra).get("code").asText());
        assertEquals(3, repo.count());
        assertEquals("productId", leer(opinar(opinion(o, "productId", p.getId() + 1))).get("field").asText());
        assertEquals("productSlug", leer(opinar(opinion(o, "productSlug", "otro"))).get("field").asText());

        // Fusionar el perfume repetido no pierde su opinion ni deja opinar dos veces.
        Product queda = perfume();
        publicar(perfume);
        merges.merge(queda.getId(), p.getId());
        assertEquals(1, leer(llamar(get("/api/reviews").param("productId", "" + queda.getId()), null)).get("count").asInt());
        assertEquals(409, opinar(opinion(o, "productId", queda.getId(), "text", "Otra vez el mismo perfume.")).getStatus());
    }

    @Test
    void dosEnviosALaVez_quedaUna() throws Exception {
        Order o = pedido("PAGADO", null);
        ExecutorService hilos = Executors.newFixedThreadPool(6);
        List<Callable<Integer>> l = new ArrayList<>();
        for (int i = 0; i < 12; i++) { int n = i; l.add(() -> opinar(opinion(o, "text", "Opinión distinta número " + n)).getStatus()); }
        Map<Integer, Integer> estados = new TreeMap<>();
        for (Future<Integer> f : hilos.invokeAll(l)) estados.merge(f.get(), 1, Integer::sum);
        hilos.shutdown();
        assertEquals(Map.of(200, 1, 409, 11), estados);
        assertEquals(1, repo.count());
    }

    @Test
    void datosMalEscritos_dicenQueCampoEs() throws Exception {
        Order o = pedido("PAGADO", null);
        Object[][] malos = {{"rating", 0}, {"rating", 6}, {"rating", null}, {"text", "  corto  "}, {"text", "a".repeat(601)}, {"text", null}, {"orderCode", ""}, {"phone", null}};
        for (Object[] m : malos) {
            MockHttpServletResponse r = opinar(opinion(o, m));
            assertEquals("400" + m[0], r.getStatus() + leer(r).get("field").asText());
        }
        assertEquals(0, repo.count());
        nueva(o, "text", "é".repeat(600));
    }

    @Test
    void ocultarPideMotivo_responder_yElPromedioCuentaTodas() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (int n : new int[]{5, 5, 1}) ids.add(nueva(pedido("PAGADO", null), "rating", n));
        for (Long id : ids) publicar(id);
        JsonNode r = leer(llamar(get("/api/reviews/store"), null));
        assertEquals(List.of(3.7, 3, 2, 1), List.of(r.get("average").asDouble(), r.get("count").asInt(), r.at("/stars/5").asInt(), r.at("/stars/1").asInt()));
        assertTrue(r.at("/reviews/0/productSlug").isNull());

        String mala = "/api/admin/reviews/" + ids.get(2);
        for (Object motivo : new Object[]{"ES_MALA", ""}) assertEquals(400, panel(post(mala + "/hide"), Map.of("reason", motivo)).getStatus());
        assertEquals(400, panel(post(mala + "/hide"), Map.of()).getStatus());
        panel(post(mala + "/reply"), Map.of("text", "Lo sentimos, ya te escribimos."));
        assertEquals("Lo sentimos, ya te escribimos.", leer(llamar(get("/api/reviews/store"), null)).at("/reviews/0/reply").asText());
        assertEquals(200, panel(post(mala + "/hide"), Map.of("reason", "INSULTOS")).getStatus());
        assertEquals(2, leer(llamar(get("/api/reviews/store"), null)).get("count").asInt());
        publicar(ids.get(2));
        assertNull(repo.findById(ids.get(2)).orElseThrow().getHideReason());
        panel(post(mala + "/reply"), Map.of("text", " "));
        assertNull(repo.findById(ids.get(2)).orElseThrow().getReply());
        assertEquals(404, panel(post("/api/admin/reviews/999999/publish"), null).getStatus());
    }

    @Test
    void moderarPideSesion() throws Exception {
        Long id = nueva(pedido("PAGADO", null));
        for (String r : List.of("/publish", "/hide", "/reply")) assertEquals(403, llamar(post("/api/admin/reviews/" + id + r), Map.of("reason", "INSULTOS")).getStatus());
        assertEquals(403, llamar(get("/api/admin/reviews"), null).getStatus());
        assertEquals(Review.PENDING, repo.findById(id).orElseThrow().getStatus());
    }

    @Test
    void borrarElPedido_noBorraLaOpinion() throws Exception {
        Order o = pedido("PAGADO", null);
        publicar(nueva(o));
        orders.deleteAll();
        assertEquals(1, leer(llamar(get("/api/reviews/store"), null)).get("count").asInt());
    }

    @Test
    void nombresCortos() {
        Map<String, String> casos = new LinkedHashMap<>();
        casos.put("ana", "Ana"); casos.put("Ana Pérez", "Ana P."); casos.put("JOSÉ PÉREZ SOTO", "José P."); casos.put("Yan Fily Baca Torres", "Yan B.");
        casos.put("Rosa de la Cruz", "Rosa C."); casos.put("Luz 987654321 <b>", "Luz B."); casos.put("  ", ""); casos.put("'- 12", ""); casos.put(null, "");
        casos.forEach((k, v) -> assertEquals(v, ReviewService.shortName(k), k));
    }

    @Test
    void migracion_llevaTodasLasTablas() {
        Set<String> tablas = new TreeSet<>();
        em.getMetamodel().getEntities().forEach(e -> tablas.add(e.getJavaType().getAnnotation(Table.class).name()));
        tablas.add("order_request_keys"); // lista dentro de Order: no es entidad
        assertEquals(tablas, new TreeSet<>(Arrays.asList((String[]) ReflectionTestUtils.getField(H2ToPostgresMigration.class, "TABLES"))));
    }
}
