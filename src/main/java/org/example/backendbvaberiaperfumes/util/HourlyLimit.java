package org.example.backendbvaberiaperfumes.util;

import java.util.HashMap;
import java.util.Map;

/** Cuantas veces puede hacer algo cada origen en la hora en curso. Solo en memoria. */
public class HourlyLimit {

    private static final long WINDOW_MS = 3_600_000;
    /** Solo cuida la memoria: al llegar, se empieza de cero. */
    private static final int MAX_ORIGINS = 20_000;

    private final int max;
    private final Map<String, Integer> used = new HashMap<>();
    private long windowStart = System.currentTimeMillis();

    public HourlyLimit(int max) { this.max = max; }

    /** Gasta uno; false si ya no le quedan. */
    public synchronized boolean take(String origin) {
        if (System.currentTimeMillis() - windowStart > WINDOW_MS || used.size() >= MAX_ORIGINS) {
            used.clear();
            windowStart = System.currentTimeMillis();
        }
        if (used.getOrDefault(origin, 0) >= max) return false;
        used.merge(origin, 1, Integer::sum);
        return true;
    }

    /** Lo que no llego a guardarse no cuenta. */
    public synchronized void giveBack(String origin) { used.computeIfPresent(origin, (k, n) -> n > 1 ? n - 1 : null); }
}
