package org.example.backendbvaberiaperfumes.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.time.LocalDate;

/** Cuantas visitas llegaron a un paso de la compra en un dia de Lima. Solo una cuenta: nada que identifique a nadie. */
@Entity
@Table(name = "funnel_counts", uniqueConstraints = @UniqueConstraint(columnNames = {"count_date", "step", "device"}))
public class FunnelCount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @JsonIgnore
    private Long id;

    @Column(name = "count_date", nullable = false)
    private LocalDate date;

    @Column(nullable = false, length = 12)
    private String step;

    @Column(nullable = false, length = 12)
    private String device;

    @Column(nullable = false)
    private long total;

    protected FunnelCount() {}

    /** Primera visita del dia en ese paso. */
    public FunnelCount(LocalDate date, String step, String device) {
        this.date = date;
        this.step = step;
        this.device = device;
        this.total = 1;
    }

    public Long getId() { return id; }
    public LocalDate getDate() { return date; }
    public String getStep() { return step; }
    public String getDevice() { return device; }
    public long getTotal() { return total; }
}
