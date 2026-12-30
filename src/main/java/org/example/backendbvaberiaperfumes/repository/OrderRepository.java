package org.example.backendbvaberiaperfumes.repository;

import org.example.backendbvaberiaperfumes.model.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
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
    Optional<Order> findByRequestKey(String requestKey);

    /**
     * Anota la clave de un «sumar a mi pedido» y deja la fila tomada hasta el final de la transacción. Devuelve 0 si
     * ese intento ya se había sumado (o el código no existe): dos envíos simultáneos no suman dos veces.
     */
    @Modifying(clearAutomatically = true)
    @Query("update Order o set o.requestKey = :key where o.orderCode = :code and (o.requestKey is null or o.requestKey <> :key)")
    int claimRequestKey(@Param("code") String code, @Param("key") String key);
}
