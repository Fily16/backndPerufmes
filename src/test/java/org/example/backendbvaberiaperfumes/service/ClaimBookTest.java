package org.example.backendbvaberiaperfumes.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.example.backendbvaberiaperfumes.dto.ClaimRequest;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.repository.ClaimRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Libro de Reclamaciones: la hoja se numera, se guarda aunque falle el correo y nadie sin sesion la puede leer. */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:claimbooktest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.keep-alive.url=",
        "spring.mail.username=tienda@prueba.invalid",
        "spring.mail.password=",
        "resend.api.key=",
        "app.notify.from=tienda@prueba.invalid",
        "app.notify.emails=duenio@prueba.invalid"
})
class ClaimBookTest {

    private static int ip = 1;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ClaimService service;
    @MockitoSpyBean ClaimRepository repo;
    @MockitoSpyBean EmailService email;
    @MockitoBean JavaMailSender mail; // ningun correo sale de verdad

    private String origen;

    @BeforeEach
    void limpiar() {
        origen = "203.0.113." + ip++;
        repo.deleteAll();
        ReflectionTestUtils.setField(email, "mailPassword", "");
        when(mail.createMimeMessage()).thenAnswer(i -> new MimeMessage((Session) null));
    }

    private Map<String, Object> hoja(Object... cambios) {
        Map<String, Object> m = new HashMap<>(Map.of("type", "RECLAMO", "consumerName", "Ana Prueba", "documentType", "DNI", "documentNumber", "70000001",
                "address", "Calle Prueba 123", "phone", "911 222 333", "email", "ana@prueba.invalid", "detail", "Llegó roto.\nEl frasco.", "conformity", true));
        m.putAll(Map.of("itemType", "PRODUCTO", "itemDescription", "Protector solar", "amountPen", 64, "request", "Que me lo cambien", "responseChannel", "CORREO"));
        for (int i = 0; i < cambios.length; i += 2) m.put((String) cambios[i], cambios[i + 1]);
        return m;
    }

    private MockHttpServletResponse llamar(MockHttpServletRequestBuilder rb, Object cuerpo) throws Exception {
        rb.header("CF-Connecting-IP", origen);
        if (cuerpo != null) rb.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cuerpo));
        MockHttpServletResponse r = mvc.perform(rb).andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        return r;
    }

    private MockHttpServletResponse registrar(Object... cambios) throws Exception { return llamar(post("/api/claims"), hoja(cambios)); }

    private String campoMalo(Object... cambios) throws Exception {
        MockHttpServletResponse r = registrar(cambios);
        assertEquals(400, r.getStatus(), r.getContentAsString());
        JsonNode n = json.readTree(r.getContentAsString(StandardCharsets.UTF_8));
        assertFalse(n.get("message").asText().isBlank());
        return n.get("field").asText();
    }

    @Test
    void guarda_yDevuelveSoloNumeroYFecha() throws Exception {
        JsonNode n = json.readTree(registrar().getContentAsString());
        assertEquals(Set.of("code", "createdAt"), new HashSet<>(iterar(n)));
        Claim c = repo.findAll().get(0);
        assertEquals(c.getCode(), n.get("code").asText());
        assertTrue(c.getCode().matches("000000001-20\\d\\d"), c.getCode());
        assertEquals(List.of("Ana Prueba", "70000001", "Llegó roto.\nEl frasco.", 64.0), List.of(c.getConsumerName(), c.getDocumentNumber(), c.getDetail(), c.getAmountPen()));
        assertTrue(registrar().getContentAsString().contains("000000002-"));
    }

    private static List<String> iterar(JsonNode n) {
        List<String> l = new ArrayList<>();
        n.fieldNames().forEachRemaining(l::add);
        return l;
    }

    @Test
    void nadieSinSesionLeeHojas_elPanelSi() throws Exception {
        String code = json.readTree(registrar().getContentAsString()).get("code").asText();
        Long id = repo.findAll().get(0).getId();
        for (String ruta : List.of("/api/claims", "/api/claims/" + id, "/api/claims/" + code, "/api/claims?code=" + code, "/api/admin/claims", "/api/admin/claims/" + id)) {
            MockHttpServletResponse r = llamar(get(ruta), null);
            assertTrue(r.getStatus() >= 400, ruta + " " + r.getStatus());
            assertFalse(r.getContentAsString().contains("Ana"), ruta);
        }
        String t = json.readTree(llamar(post("/api/auth/login"), Map.of("email", "admin@aromastudio.pe", "password", "admin123")).getContentAsString()).get("token").asText();
        JsonNode lista = json.readTree(llamar(get("/api/admin/claims").header("Authorization", "Bearer " + t), null).getContentAsString());
        assertEquals(List.of(1, code, "Ana Prueba"), List.of(lista.size(), lista.get(0).get("code").asText(), lista.get(0).get("consumerName").asText()));
    }

    @Test
    void obligatorioSoloLoMinimoDeLaNorma() throws Exception {
        assertEquals("consumerName", campoMalo("consumerName", "  "));
        assertEquals("documentNumber", campoMalo("documentNumber", "123"));
        assertEquals("documentNumber", campoMalo("documentType", "CE", "documentNumber", "12"));
        assertEquals("detail", campoMalo("detail", ""));
        assertEquals("email", campoMalo("email", null));
        assertEquals("email", campoMalo("email", "ana@x.pe,otro@x.pe"));
        assertEquals("address", campoMalo("responseChannel", "CARTA", "address", null));
        assertEquals("type", campoMalo("type", "OTRO"));
        assertEquals("amountPen", campoMalo("amountPen", -1));
        assertEquals("conformity", campoMalo("conformity", false));
        assertEquals("detail", campoMalo("detail", "a".repeat(3001)));
        assertEquals("guardianName", campoMalo("minor", true));
        assertEquals("guardianPhone", campoMalo("minor", true, "guardianName", "Mamá Prueba"));
        assertEquals(400, mvc.perform(post("/api/claims").contentType(MediaType.APPLICATION_JSON).content("{mal")).andReturn().getResponse().getStatus());
        assertEquals(0, repo.count());

        Map<String, Object> minimo = Map.of("consumerName", "Ana", "documentNumber", "70000001", "email", "a@b.pe", "detail", "Mala atención", "conformity", true);
        assertEquals(200, llamar(post("/api/claims"), minimo).getStatus(), "sin marcar tipo, telefono, monto ni pedido");
        assertEquals("RECLAMO", repo.findAll().get(0).getType(), "sin marcar nada es reclamo");
        assertEquals(200, registrar("responseChannel", "CARTA", "email", null).getStatus());
        assertEquals(200, registrar("detail", "a".repeat(3000), "documentType", "PASAPORTE", "documentNumber", "AB12345", "minor", true,
                "guardianName", "Mamá", "guardianEmail", "m@b.pe").getStatus());
    }

    @Test
    void siFallaElCorreo_laHojaQueda_yElRegistroNoTraeDatos(CapturedOutput out) throws Exception {
        doThrow(new IllegalStateException("ana@prueba.invalid")).when(email).sendClaim(any());
        assertEquals(200, registrar().getStatus());
        assertEquals(1, repo.count());

        doCallRealMethod().when(email).sendClaim(any());
        ReflectionTestUtils.setField(email, "mailPassword", "x");
        doThrow(new MailSendException("rechazado ana@prueba.invalid")).when(mail).send(any(MimeMessage.class));
        assertEquals(200, registrar().getStatus());
        verify(mail, timeout(5000).times(2)).send(any(MimeMessage.class)); // el aviso falla y la copia se intenta igual
        Thread.sleep(200);
        assertEquals(2, repo.count());
        assertTrue(out.getAll().contains("(copia) de la hoja 000000002"), "queda anotado");
        for (String dato : List.of("ana@prueba", "Ana Prueba", "70000001", "Calle Prueba")) assertFalse(out.getAll().contains(dato), dato);
    }

    @Test
    void correos_avisoAlDuenioYCopiaAlConsumidor() throws Exception {
        ReflectionTestUtils.setField(email, "mailPassword", "x");
        assertEquals(200, registrar("detail", "<script>alert(1)</script>").getStatus());
        ArgumentCaptor<MimeMessage> m = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail, timeout(5000).times(2)).send(m.capture());
        assertEquals(List.of("duenio@prueba.invalid", "ana@prueba.invalid"), m.getAllValues().stream().map(x -> {
            try { return x.getAllRecipients()[0].toString(); } catch (Exception e) { throw new RuntimeException(e); }
        }).toList());
        Claim c = repo.findAll().get(0);
        String aviso = email.buildClaimHtml(c);
        for (String dato : List.of(c.getCode(), "Yan Fily Baca Torres", "10778522107", "Ana Prueba", "70000001", "S/ 64.00", "Que me lo cambien", "INDECOPI", "15 días hábiles", "&lt;script&gt;"))
            assertTrue(aviso.contains(dato), dato);
        assertFalse(aviso.contains("<script>"));
        assertEquals(1, aviso.split("Domicilio", -1).length - 1, "el domicilio del proveedor no sale mientras este vacio");
        assertTrue(aviso.contains("vence el"));
        // El correo lo escribe cualquiera: la copia no lleva nada de lo que escribió, o serviría para mandar textos ajenos.
        String copia = email.buildClaimReceipt(c);
        for (String dato : List.of(c.getCode(), "Yan Fily Baca Torres", "10778522107", "INDECOPI", "15 días hábiles", "hora de Lima")) assertTrue(copia.contains(dato), dato);
        for (String dato : List.of("Ana Prueba", "70000001", "script", "Que me lo cambien", "S/ 64.00", "Calle Prueba", "ana@prueba", "http")) assertFalse(copia.contains(dato), dato);
        // Viernes 2 de enero de 2026 + 15 dias de lunes a viernes.
        assertEquals(LocalDate.of(2026, 1, 23), EmailService.claimDeadline(LocalDate.of(2026, 1, 2)));
    }

    @Test
    void mismoEnvioDosVeces_unaSolaHoja() throws Exception {
        String clave = UUID.randomUUID().toString();
        String a = registrar("requestKey", clave).getContentAsString();
        assertEquals(a, registrar("requestKey", clave).getContentAsString());
        assertEquals(1, repo.count());
        verify(email, times(1)).sendClaim(any());
    }

    @Test
    void numeroTomadoPorOtraInstancia_pasaAlSiguiente() throws Exception {
        registrar();
        doReturn(0L, 1L).when(repo).lastNumber();
        MockHttpServletResponse r = registrar();
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertTrue(r.getContentAsString().contains("000000002-"));
    }

    @Test
    void variasALaVez_correlativoSinSaltosNiRepetidos() throws Exception {
        ClaimRequest r = json.convertValue(hoja(), ClaimRequest.class);
        ExecutorService hilos = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Claim>> tareas = Collections.nCopies(24, () -> service.register(r));
            for (Future<Claim> f : hilos.invokeAll(tareas)) f.get();
        } finally { hilos.shutdown(); }
        assertEquals(LongStream.rangeClosed(1, 24).boxed().toList(), repo.findAll().stream().map(Claim::getSheetNumber).sorted().toList());
    }

    @Test
    void limitePorConexion_losErroresNoGastan_yNoAfectaAOtros() throws Exception {
        for (int i = 0; i < 12; i++) campoMalo("detail", "");
        for (int i = 0; i < 10; i++) assertEquals(200, registrar().getStatus());
        assertEquals(429, registrar().getStatus());
        assertEquals(429, llamar(post("/api/claims").header("X-Forwarded-For", "198.51.100.9"), hoja()).getStatus());
        origen = "203.0.113.251";
        assertEquals(200, registrar().getStatus());
        assertEquals(11, repo.count());
    }
}
