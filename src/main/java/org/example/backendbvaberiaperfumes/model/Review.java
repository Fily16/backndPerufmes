package org.example.backendbvaberiaperfumes.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.time.Instant;

/**
 * Opinion de alguien que compro. Guarda lo que se mostrara (nombre corto, lugar, que compro) congelado al escribirla y
 * no depende del pedido, para que borrar pedidos viejos no la borre. El celular y el nombre completo no se copian aqui.
 */
@Entity
@Table(name = "reviews", uniqueConstraints = @UniqueConstraint(columnNames = {"order_id", "target"}))
public class Review {

    public static final String PENDING = "PENDIENTE", PUBLISHED = "PUBLICADA", HIDDEN = "OCULTA";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    @JsonIgnore
    private Long orderId;

    /** Solo para el panel. */
    @Column(name = "order_code", nullable = false, length = 40)
    private String orderCode;

    /** De que opina, dentro del pedido: «tienda», «belleza:slug» o «perfume:id». Una sola opinion por cada uno. */
    @Column(nullable = false, length = 200)
    @JsonIgnore
    private String target;

    @Column(name = "product_slug")
    private String productSlug;

    @Column(name = "product_id")
    private Long productId;

    @Column(nullable = false)
    private int rating;

    @Column(name = "review_text", nullable = false, length = 600)
    private String text;

    @Column(name = "short_name", nullable = false, length = 60)
    private String name;

    @Column(length = 60)
    private String place;

    @Column(nullable = false, length = 400)
    private String bought;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(nullable = false, length = 12)
    private String status = PENDING;

    /** Obligatorio al ocultar: INSULTOS | DATOS_PERSONALES | NO_ES_DE_LA_COMPRA. */
    @Column(name = "hide_reason", length = 24)
    private String hideReason;

    @Column(length = 600)
    private String reply;

    public Long getId() { return id; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getOrderCode() { return orderCode; }
    public void setOrderCode(String orderCode) { this.orderCode = orderCode; }
    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getProductSlug() { return productSlug; }
    public void setProductSlug(String productSlug) { this.productSlug = productSlug; }
    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public int getRating() { return rating; }
    public void setRating(int rating) { this.rating = rating; }
    public String getText() { return text; }
    public void setText(String text) { this.text = text; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getPlace() { return place; }
    public void setPlace(String place) { this.place = place; }
    public String getBought() { return bought; }
    public void setBought(String bought) { this.bought = bought; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getHideReason() { return hideReason; }
    public void setHideReason(String hideReason) { this.hideReason = hideReason; }
    public String getReply() { return reply; }
    public void setReply(String reply) { this.reply = reply; }
}
