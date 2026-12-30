package org.example.backendbvaberiaperfumes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.backendbvaberiaperfumes.controller.OrderPublicAccess;
import org.example.backendbvaberiaperfumes.model.Consolidado;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.model.Product;
import org.example.backendbvaberiaperfumes.repository.ConsolidadoRepository;
import org.example.backendbvaberiaperfumes.repository.OrderRepository;
import org.example.backendbvaberiaperfumes.repository.ProductRepository;
import org.example.backendbvaberiaperfumes.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Los datos personales de un pedido no salen sin sesion del panel, y los codigos no se pueden recorrer. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:orderpublicaccesstest;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.keep-alive.url=",
        "ORDERS_MAX_PER_HOUR=50", // aquí se prueban las consultas; el tope de pedidos nuevos va en BeautyOrderTest
        "spring.mail.password=",
        "resend.api.key="
})
class OrderPublicAccessTest {

    private static final List<String> PRIVADOS = List.of("shippingDni", "shippingPhone", "shippingName", "shippingAddress",
            "shippingAgency", "shippingDepartment", "attendedBy", "attendedById", "yapeReference");
    private static final List<String> VALORES = List.of("70000001", "922333444", "Recibe Prueba", "Calle Prueba 123", "Agencia Prueba",
            "Vendedor Prueba", "OP-555");
    private static int ip = 1;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper om;
    @Autowired ProductRepository productRepo;
    @Autowired ConsolidadoRepository consolidadoRepo;
    @Autowired OrderRepository orderRepo;
    @MockitoBean EmailService email;

    private Product perfume;
    private String origen;

    @BeforeEach
    void preparar() {
        origen = "203.0.113." + ip++; // cada prueba, su propio visitante
        if (consolidadoRepo.findAll().isEmpty()) {
            Consolidado c = new Consolidado();
            c.setStartAt(Instant.now().minusSeconds(60));
            c.setStatus("ABIERTO");
            c.setEndsAt(Instant.now().plus(5, ChronoUnit.DAYS));
            consolidadoRepo.save(c);
        }
        perfume = productRepo.findAll().stream().filter(p -> "PUB-1".equals(p.getSku())).findFirst().orElseGet(() -> {
            Product p = new Product();
            p.setSku("PUB-1");
            p.setBrand("Marca");
            p.setName("Perfume Publico");
            p.setPriceUsd(20.0);
            p.setWholesalePricePen(100.0);
            p.setAvailable(true);
            return productRepo.save(p);
        });
    }

    private Map<String, Object> cuerpo() {
        return new HashMap<>(Map.of("clientName", "Ana Prueba", "clientPhone", "911 222 333", "channel", "CONSOLIDADO",
                "deliveryMethod", "PROVINCIA", "shippingName", "Recibe Prueba", "shippingDni", "70000001", "shippingPhone", "922333444",
                "shippingAddress", "Calle Prueba 123", "shippingAgency", "Agencia Prueba",
                "items", List.of(Map.of("productId", perfume.getId(), "quantity", 1))));
    }

    private MockHttpServletResponse llamar(MockHttpServletRequestBuilder rb, Object c) throws Exception {
        rb.header("CF-Connecting-IP", origen);
        if (c != null) rb.contentType(MediaType.APPLICATION_JSON).content(om.writeValueAsString(c));
        return mvc.perform(rb).andReturn().getResponse();
    }

    /** Respuesta 200 sin sesion: ni los campos, ni sus valores en ningun rincon, ni costos o ganancia. */
    private JsonNode sinPrivados(MockHttpServletResponse r) throws Exception {
        String texto = r.getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, r.getStatus(), texto);
        JsonNode n = om.readTree(texto);
        for (String campo : PRIVADOS) assertTrue(n.findValues(campo).isEmpty(), campo + " en " + texto);
        for (String campo : List.of("weightGSnapshot", "unitCostUsdSnapshot", "profitPen")) assertTrue(n.findValues(campo).isEmpty(), campo);
        for (String valor : VALORES) assertFalse(texto.contains(valor), valor);
        return n;
    }

    /** Pedido completo, ya atendido y con pago anotado. */
    private String pedido() throws Exception {
        String code = sinPrivados(llamar(post("/api/orders"), cuerpo())).get("orderCode").asText();
        Order o = orderRepo.findByOrderCode(code).orElseThrow();
        o.setAttendedBy("Vendedor Prueba");
        o.setYapeReference("OP-555");
        orderRepo.save(o);
        return code;
    }

    private String token() throws Exception {
        return "Bearer " + om.readTree(llamar(post("/api/auth/login"), Map.of("email", "admin@aromastudio.pe", "password", "admin123"))
                .getContentAsString()).get("token").asText();
    }

    @Test
    void webYaPublicada_sigueBuscandoYEditando() throws Exception {
        // Lo que lee catalog.component.ts en ea0c609: no manda el celular y lo compara en el navegador.
        String code = pedido();
        JsonNode o = sinPrivados(llamar(get("/api/orders/code/" + code), null));
        assertEquals("911222333", o.get("clientPhone").asText().replaceAll("\\s+", ""));
        assertEquals("A***", o.get("clientName").asText());
        assertFalse(o.has("deliveryMethod"), "sin celular, nada nuevo");
        JsonNode linea = o.get("items").get(0);
        assertEquals(List.of(perfume.getId(), 1, 100.0), List.of(linea.get("product").get("id").asLong(),
                linea.get("quantity").asInt(), linea.get("unitPricePen").asDouble()));

        // Al guardar devuelve el nombre tapado: no puede pisar el verdadero.
        Map<String, Object> edicion = Map.of("clientName", o.get("clientName").asText(), "clientPhone", "911222333", "existingOrderCode", code,
                "items", List.of(Map.of("productId", perfume.getId(), "quantity", 2)));
        JsonNode editado = sinPrivados(llamar(put("/api/orders/edit-by-client"), edicion));
        assertEquals(200.0, editado.get("totalPen").asDouble());
        Order bd = orderRepo.findByOrderCode(code).orElseThrow();
        assertEquals(List.of("Ana Prueba", "70000001"), List.of(bd.getClientName(), bd.getShippingDni()));
    }

    @Test
    void crear_devuelveLoQueUsaLaBolsa() throws Exception {
        JsonNode o = sinPrivados(llamar(post("/api/orders"), cuerpo()));
        for (String campo : List.of("id", "orderCode", "totalPen", "remainingPen")) assertTrue(o.hasNonNull(campo), campo);
        assertFalse(o.has("clientPhone"));
    }

    @Test
    void conElCelular_soloElDuenoDelPedido() throws Exception {
        String code = pedido();
        JsonNode o = sinPrivados(llamar(get("/api/orders/code/" + code).header(OrderPublicAccess.PHONE_HEADER, "911 222 333"), null));
        assertEquals(List.of("Ana Prueba", "PROVINCIA"), List.of(o.get("clientName").asText(), o.get("deliveryMethod").asText()));
        assertFalse(o.has("clientPhone"));
        MockHttpServletResponse otro = llamar(get("/api/orders/code/" + code).header(OrderPublicAccess.PHONE_HEADER, "900000000"), null);
        MockHttpServletResponse nada = llamar(get("/api/orders/code/AS-99999").header(OrderPublicAccess.PHONE_HEADER, "900000000"), null);
        assertEquals(List.of(404, 404), List.of(otro.getStatus(), nada.getStatus()));
        assertEquals(nada.getContentAsString(), otro.getContentAsString(), "no revela si el codigo existe");
    }

    @Test
    void conSesion_elPanelVeTodo_ySinLimite() throws Exception {
        String code = pedido(), t = token();
        assertEquals(400, llamar(get("/api/orders").param("status", "\u0000").header("Authorization", t), null).getStatus());
        assertTrue(om.readTree(llamar(get("/api/orders").param("status", "PENDIENTE_SEPARACION").header("Authorization", t), null).getContentAsString()).size() > 0);
        for (int i = 0; i < 15; i++) llamar(get("/api/orders/code/AS-88" + i).header("Authorization", t), null);
        JsonNode o = om.readTree(llamar(get("/api/orders/code/" + code).header("Authorization", t), null).getContentAsString(StandardCharsets.UTF_8));
        assertEquals(List.of("70000001", "922333444", "Recibe Prueba", "Calle Prueba 123", "Agencia Prueba", "Vendedor Prueba", "OP-555", "Ana Prueba"),
                List.of("shippingDni", "shippingPhone", "shippingName", "shippingAddress", "shippingAgency", "attendedBy", "yapeReference", "clientName")
                        .stream().map(c -> o.get(c).asText()).toList());
        JsonNode creado = om.readTree(llamar(post("/api/orders").header("Authorization", t), cuerpo()).getContentAsString(StandardCharsets.UTF_8));
        assertEquals("70000001", creado.get("shippingDni").asText());
    }

    @Test
    void limite_recorrerCodigosSeCorta_yNoAfectaAOtros() throws Exception {
        String code = pedido();
        for (int i = 0; i < 20; i++) assertEquals(200, llamar(get("/api/orders/code/" + code), null).getStatus(), "repetir el mismo no suma");
        for (int i = 1; i <= 9; i++) assertEquals(404, llamar(get("/api/orders/code/AS-77" + i), null).getStatus());
        // Inventar X-Forwarded-For no da intentos nuevos.
        MockHttpServletResponse r = llamar(get("/api/orders/code/" + code).header("X-Forwarded-For", "198.51.100.7"), null);
        assertEquals(429, r.getStatus());
        assertTrue(r.getContentAsString(StandardCharsets.UTF_8).contains("Demasiados intentos"));
        Map<String, Object> suma = cuerpo();
        suma.put("existingOrderCode", code);
        assertEquals(429, llamar(post("/api/orders"), suma).getStatus());
        assertEquals(429, llamar(put("/api/orders/edit-by-client"), suma).getStatus());
        assertEquals(200, llamar(post("/api/orders"), cuerpo()).getStatus(), "comprar nunca se corta");
        origen = "203.0.113.250";
        assertEquals(200, llamar(get("/api/orders/code/" + code), null).getStatus());
        assertEquals(200, llamar(post("/api/orders"), suma).getStatus());
    }

    @Test
    void limite_adivinarElCelularTambienSuma_elAciertoNo() throws Exception {
        String code = pedido();
        for (int i = 0; i < 12; i++) assertEquals(200, llamar(get("/api/orders/code/" + pedido()).header(OrderPublicAccess.PHONE_HEADER, "911222333"), null).getStatus());
        Map<String, Object> m = cuerpo();
        m.put("existingOrderCode", code);
        for (int i = 0; i < 10; i++) {
            m.put("clientPhone", "90000000" + i);
            assertEquals(400, llamar(i % 2 == 0 ? put("/api/orders/edit-by-client") : post("/api/orders"), m).getStatus());
        }
        assertEquals(429, llamar(get("/api/orders/code/" + code).header(OrderPublicAccess.PHONE_HEADER, "911222333"), null).getStatus());
    }

    @Test
    void segundaEtapa_sinCelularNoHayPedido_yIpv6CuentaPorBloque() throws Exception {
        String code = pedido();
        OrderPublicAccess segunda = new OrderPublicAccess(orderRepo, om, true, 2);
        MockHttpServletRequest a = new MockHttpServletRequest(), b = new MockHttpServletRequest(), c = new MockHttpServletRequest();
        a.addHeader("CF-Connecting-IP", "2001:db8:1:2::1");
        b.addHeader("CF-Connecting-IP", "2001:db8:1:2:ffff::9");
        c.addHeader("CF-Connecting-IP", "2001:db8:1:3::1");
        assertEquals(400, segunda.lookup(code, null, a).getStatusCode().value());
        assertEquals(400, segunda.lookup(code, "  ", a).getStatusCode().value());
        assertEquals(404, segunda.lookup(code, "900000000", a).getStatusCode().value());
        assertEquals(404, segunda.lookup(code, "900000001", b).getStatusCode().value());
        assertEquals(429, segunda.lookup(code, "900000002", a).getStatusCode().value());
        assertFalse(segunda.isBlocked(c));
    }
}
