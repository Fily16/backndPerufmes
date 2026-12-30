package org.example.backendbvaberiaperfumes.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.model.FunnelCount;
import org.example.backendbvaberiaperfumes.repository.FunnelCountRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Contador del camino a la compra. Sumar es publico y solo guarda dia, paso y equipo; leer pide sesion. La IP se usa
 * en memoria para el limite por hora y no se guarda ni se escribe en los registros.
 */
@RestController
public class FunnelController {

    private static final Set<String> STEPS = Set.of("visita", "producto", "bolsa", "datos", "pedido", "whatsapp");
    private static final Set<String> DEVICES = Set.of("celular", "pc");
    private static final long WINDOW_MS = 3_600_000;
    private static final int MAX_ORIGINS = 20_000;

    private final FunnelCountRepository counts;
    /** Cada visita manda 6 pasos como maximo. Holgado: en el celular muchos clientes comparten la IP. */
    private final int maxPerHour;
    private final Map<String, Integer> sent = new HashMap<>();
    private long windowStart = System.currentTimeMillis();

    public FunnelController(FunnelCountRepository counts, @Value("${FUNNEL_MAX_PER_HOUR:300}") int maxPerHour) {
        this.counts = counts;
        this.maxPerHour = maxPerHour;
    }

    /** Sin cuerpo: los dos valores van en la direccion y tienen que ser de la lista. */
    @PostMapping("/api/funnel")
    public ResponseEntity<Void> add(@RequestParam String paso, @RequestParam String equipo, HttpServletRequest http) {
        if (!STEPS.contains(paso) || !DEVICES.contains(equipo)) return ResponseEntity.badRequest().build();
        if (!take(ClaimController.origin(http))) return ResponseEntity.status(429).build();
        LocalDate today = LocalDate.now(Claim.LIMA);
        if (counts.addOne(today, paso, equipo) == 0) addFirst(today, paso, equipo);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/admin/funnel")
    public List<FunnelCount> read(@RequestParam(defaultValue = "30") int dias) {
        return counts.findByDateGreaterThanEqualOrderByDateDesc(LocalDate.now(Claim.LIMA).minusDays(Math.max(1, Math.min(366, dias)) - 1L));
    }

    /** De a uno: si dos visitas estrenan el dia a la vez, la segunda ya encuentra la fila. */
    private synchronized void addFirst(LocalDate day, String step, String device) {
        if (counts.addOne(day, step, device) == 0) counts.save(new FunnelCount(day, step, device));
    }

    private synchronized boolean take(String origin) {
        if (System.currentTimeMillis() - windowStart > WINDOW_MS || sent.size() >= MAX_ORIGINS) {
            sent.clear();
            windowStart = System.currentTimeMillis();
        }
        return sent.merge(origin, 1, Integer::sum) <= maxPerHour;
    }
}
