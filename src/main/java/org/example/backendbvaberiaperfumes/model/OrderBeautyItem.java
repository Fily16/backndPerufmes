package org.example.backendbvaberiaperfumes.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

/**
 * Renglón de un producto de belleza dentro de un pedido. Guarda nombre y precio congelados al momento de la compra
 * (como OrderPromo). NO es un perfume: no toca stock, separación, costos, compras ni ganancia del consolidado.
 */
@Entity
@Table(name = "order_beauty_items")
public class OrderBeautyItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    // Se borran con el pedido también desde la base: una versión anterior no conoce esta tabla.
    @JoinColumn(name = "order_id", nullable = false,
            foreignKey = @ForeignKey(foreignKeyDefinition = "foreign key (order_id) references orders on delete cascade"))
    @JsonIgnore
    private Order order;

    /** Identificador del producto en la tienda (belleza.json). */
    @Column(nullable = false)
    private String slug;

    @Column(name = "product_name", nullable = false)
    private String productName;

    @Column(name = "unit_price_pen", nullable = false)
    private Double unitPricePen;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "subtotal_pen", nullable = false)
    private Double subtotalPen;

    public OrderBeautyItem() {}

    public OrderBeautyItem(Order order, String slug) {
        this.order = order;
        this.slug = slug;
    }

    /** Fija cantidad y precio, y deja el subtotal cuadrado. */
    public void price(int quantity, double unitPricePen) {
        this.quantity = quantity;
        this.unitPricePen = unitPricePen;
        this.subtotalPen = Math.round(unitPricePen * quantity * 100.0) / 100.0;
    }

    public Long getId() { return id; }
    public Order getOrder() { return order; }
    public String getSlug() { return slug; }
    public String getProductName() { return productName; }
    public void setProductName(String productName) { this.productName = productName; }
    public Double getUnitPricePen() { return unitPricePen; }
    public Integer getQuantity() { return quantity; }
    public Double getSubtotalPen() { return subtotalPen; }
}
