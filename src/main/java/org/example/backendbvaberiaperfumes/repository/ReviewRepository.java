package org.example.backendbvaberiaperfumes.repository;

import org.example.backendbvaberiaperfumes.model.Review;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ReviewRepository extends JpaRepository<Review, Long> {
    List<Review> findByOrderId(Long orderId);
    List<Review> findByStatusOrderByCreatedAtDescIdDesc(String status);
    List<Review> findByStatusAndProductSlugOrderByCreatedAtDescIdDesc(String status, String productSlug);
    List<Review> findByStatusAndProductIdOrderByCreatedAtDescIdDesc(String status, Long productId);
    List<Review> findAllByOrderByCreatedAtDescIdDesc();
    long countByStatus(String status);

    /** Al fusionar dos perfumes repetidos, sus opiniones pasan al que queda. */
    @Modifying
    @Query("update Review r set r.productId = ?1 where r.productId = ?2")
    int moveToProduct(Long canonicalId, Long duplicateId);
}
