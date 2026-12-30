package org.example.backendbvaberiaperfumes.repository;

import org.example.backendbvaberiaperfumes.model.Claim;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface ClaimRepository extends JpaRepository<Claim, Long> {
    @Query("select coalesce(max(c.sheetNumber), 0) from Claim c")
    long lastNumber();

    Optional<Claim> findByRequestKey(String requestKey);

    List<Claim> findAllByOrderBySheetNumberDesc();
}
