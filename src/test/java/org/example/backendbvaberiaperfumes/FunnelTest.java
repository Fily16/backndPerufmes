package org.example.backendbvaberiaperfumes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.backendbvaberiaperfumes.config.JwtUtil;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.model.FunnelCount;
import org.example.backendbvaberiaperfumes.repository.FunnelCountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** Contador del camino a la compra: suma, no acepta nada fuera de la lista y solo el panel lo lee. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:funnel;DB_CLOSE_DELAY=-1", "FUNNEL_MAX_PER_HOUR=40"})
class FunnelTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired FunnelCountRepository counts;
    @Autowired JwtUtil jwt;

    @BeforeEach
    void vacio() { counts.deleteAll(); }

    private int sumar(String origen, String paso, String equipo) throws Exception {
        return mvc.perform(post("/api/funnel").param("paso", paso).param("equipo", equipo).header("CF-Connecting-IP", origen))
                .andReturn().getResponse().getStatus();
    }

    private JsonNode leer(String dias) throws Exception {
        return json.readTree(mvc.perform(get("/api/admin/funnel").param("dias", dias).header("Authorization", "Bearer " + jwt.generateToken("prueba@funnel.pe"))).andReturn().getResponse().getContentAsString());
    }

    @Test
    void suma_porDiaPasoYEquipo_yNoGuardaNadaMas() throws Exception {
        for (int i = 0; i < 3; i++) assertEquals(204, sumar("1.1.1.1", "visita", "celular"));
        sumar("1.1.1.1", "visita", "pc");
        assertEquals(2, counts.count());
        JsonNode fila = null;
        for (JsonNode n : leer("30")) if (n.get("device").asText().equals("celular")) fila = n;
        assertEquals("{\"date\":\"" + LocalDate.now(Claim.LIMA) + "\",\"step\":\"visita\",\"device\":\"celular\",\"total\":3}", fila.toString());
    }

    @Test
    void rechazaLoQueNoEstaEnLaLista_yLeerPideSesion() throws Exception {
        for (String[] malo : List.of(new String[]{"<b>", "celular"}, new String[]{"visita", "tablet"}, new String[]{"", ""}))
            assertEquals(400, sumar("2.2.2.2", malo[0], malo[1]));
        assertEquals(400, mvc.perform(post("/api/funnel")).andReturn().getResponse().getStatus());
        assertEquals(0, counts.count());
        assertEquals(403, mvc.perform(get("/api/admin/funnel")).andReturn().getResponse().getStatus());
    }

    @Test
    void visitasALaVez_enElPrimerMinutoDelDia_noSePierden() throws Exception {
        ExecutorService hilos = Executors.newFixedThreadPool(8);
        List<Callable<Integer>> todas = new java.util.ArrayList<>();
        for (int i = 0; i < 80; i++) { String ip = "3.3.3." + i; todas.add(() -> sumar(ip, "bolsa", "celular")); }
        for (Future<Integer> f : hilos.invokeAll(todas)) assertEquals(204, f.get());
        hilos.shutdown();
        assertEquals(1, counts.count());
        assertEquals(80, counts.findAll().get(0).getTotal());
    }

    @Test
    void limitePorOrigen_noAfectaALosDemas() throws Exception {
        for (int i = 0; i < 40; i++) assertEquals(204, sumar("4.4.4.4", "visita", "pc"));
        assertEquals(429, sumar("4.4.4.4", "visita", "pc"));
        assertEquals(204, sumar("5.5.5.5", "visita", "pc"));
    }

    @Test
    void leer_soloLosDiasPedidos() throws Exception {
        LocalDate hoy = LocalDate.now(Claim.LIMA);
        counts.saveAll(List.of(new FunnelCount(hoy, "visita", "pc"), new FunnelCount(hoy.minusDays(6), "visita", "pc"), new FunnelCount(hoy.minusDays(7), "visita", "pc")));
        assertEquals(List.of(1, 2, 3, 1), List.of(leer("1").size(), leer("7").size(), leer("30").size(), leer("-5").size()));
    }

    @Test
    void desdeLaWeb_sinPermisoPrevio_otroSitioNoPuede() throws Exception {
        assertEquals(204, mvc.perform(post("/api/funnel?paso=visita&equipo=pc").header("Origin", "https://aromastudiope.com").contentType("text/plain")).andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(post("/api/funnel?paso=visita&equipo=pc").header("Origin", "https://otro.example")).andReturn().getResponse().getStatus());
    }
}
