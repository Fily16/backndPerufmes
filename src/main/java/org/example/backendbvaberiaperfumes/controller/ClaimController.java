package org.example.backendbvaberiaperfumes.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.example.backendbvaberiaperfumes.dto.ClaimRequest;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.service.ClaimService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * Libro de Reclamaciones. Registrar es publico; leer hojas solo con sesion (cuelga de /api/admin/**).
 * A proposito NO hay consulta publica: el numero es correlativo y recorrerlo daria los datos de todos.
 */
@RestController
public class ClaimController {

    private static final long WINDOW_MS = 3_600_000;
    private static final int MAX_ORIGINS = 20_000;

    private final ClaimService claims;
    private final int maxPerHour;
    /** Hojas guardadas por cada origen en la hora en curso. Holgado: en el celular varios clientes comparten la IP. */
    private final Map<String, Integer> saved = new HashMap<>();
    private long windowStart = System.currentTimeMillis();

    public ClaimController(ClaimService claims, @Value("${CLAIMS_MAX_PER_HOUR:10}") int maxPerHour) {
        this.claims = claims;
        this.maxPerHour = maxPerHour;
    }

    /** Devuelve solo numero y fecha: lo demas ya lo tiene quien la escribio. */
    @PostMapping("/api/claims")
    public ResponseEntity<?> register(@RequestBody ClaimRequest request, HttpServletRequest http) {
        Claim repeated = claims.findRepeated(request.requestKey());
        if (repeated != null) return ResponseEntity.ok(receipt(repeated));
        String origin = origin(http);
        if (!take(origin)) {
            return ResponseEntity.status(429).body(Map.of("message", "Ya se registraron varias hojas desde esta conexión. Espera una hora o escríbenos por WhatsApp."));
        }
        boolean done = false;
        try {
            Claim claim = claims.register(request);
            done = true;
            return ResponseEntity.ok(receipt(claim));
        } catch (ClaimService.InvalidClaim e) {
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage(), "field", e.field));
        } finally {
            if (!done) giveBack(origin); // corregir un dato no gasta intentos
        }
    }

    @GetMapping("/api/admin/claims")
    public List<Claim> list() { return claims.all(); }

    private static Map<String, Object> receipt(Claim c) {
        return Map.of("code", c.getCode(), "createdAt", c.getCreatedAt());
    }

    private synchronized boolean take(String origin) {
        if (System.currentTimeMillis() - windowStart > WINDOW_MS || saved.size() >= MAX_ORIGINS) {
            saved.clear();
            windowStart = System.currentTimeMillis();
        }
        if (saved.getOrDefault(origin, 0) >= maxPerHour) return false;
        saved.merge(origin, 1, Integer::sum);
        return true;
    }

    private synchronized void giveBack(String origin) {
        saved.computeIfPresent(origin, (k, n) -> n > 1 ? n - 1 : null);
    }

    /** IP del visitante; mismo criterio que OrderPublicAccess: la pone Cloudflare y X-Forwarded-For se puede inventar. */
    private static String origin(HttpServletRequest http) {
        String ip = http.getHeader("CF-Connecting-IP");
        if (ip == null || ip.isBlank()) return http.getRemoteAddr();
        ip = ip.trim();
        if (ip.length() > 45) return ip.substring(0, 45);
        if (!ip.contains(":") || !ip.matches("[0-9a-fA-F:.]+")) return ip;
        try {
            byte[] b = InetAddress.getByName(ip).getAddress(); // IPv6: cuenta el bloque /64 entero
            return HexFormat.of().formatHex(b, 0, Math.min(8, b.length));
        } catch (UnknownHostException e) {
            return ip;
        }
    }
}
