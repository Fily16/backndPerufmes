package org.example.backendbvaberiaperfumes.repository;

import jakarta.persistence.LockModeType;
import org.example.backendbvaberiaperfumes.model.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {
    List<Order> findByConsolidado_Id(Long consolidadoId);
    List<Order> findByPaymentStatus(String paymentStatus);
    long countByPaymentStatus(String paymentStatus);
    List<Order> findByClientPhone(String clientPhone);
    Optional<Order> findByOrderCode(String orderCode);
    @Query("select o from Order o join o.requestKeys k where k = :key")
    Optional<Order> findByRequestKey(@Param("key") String key);

    /** Toma el pedido hasta el final de la transacción: quien lo cambie a la vez espera, y total y renglones cuadran. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.orderCode = :code")
    Optional<Order> findByOrderCodeForUpdate(@Param("code") String code);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") Long id);
}
