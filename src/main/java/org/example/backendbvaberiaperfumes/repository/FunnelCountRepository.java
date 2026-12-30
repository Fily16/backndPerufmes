package org.example.backendbvaberiaperfumes.repository;

import org.example.backendbvaberiaperfumes.model.FunnelCount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

public interface FunnelCountRepository extends JpaRepository<FunnelCount, Long> {

    /** Suma dentro de la base: dos visitas a la vez no se pisan. Devuelve 0 si ese dia aun no tiene fila. */
    @Modifying
    @Transactional
    @Query("update FunnelCount f set f.total = f.total + 1 where f.date = ?1 and f.step = ?2 and f.device = ?3")
    int addOne(LocalDate date, String step, String device);

    List<FunnelCount> findByDateGreaterThanEqualOrderByDateDesc(LocalDate from);
}
