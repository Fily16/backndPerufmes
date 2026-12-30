package org.example.backendbvaberiaperfumes.repository;

import org.example.backendbvaberiaperfumes.model.OrderBeautyItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderBeautyItemRepository extends JpaRepository<OrderBeautyItem, Long> {
    List<OrderBeautyItem> findByOrderIdOrderById(Long orderId);
}
