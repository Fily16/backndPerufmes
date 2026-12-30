package org.example.backendbvaberiaperfumes.service;

import org.example.backendbvaberiaperfumes.dto.OrderRequest;
import org.example.backendbvaberiaperfumes.util.Phones;

import java.util.List;

/** Revisa lo que llega del navegador antes de tocar la base. Todo lo que no vale lanza el texto que ve el cliente. */
final class OrderRequestCheck {

    /** Tope por producto: evita cantidades absurdas que desbordan las cuentas. */
    static final int MAX_UNITS = 1000;
    private static final int MAX_LINES = 200;

    private OrderRequestCheck() {}

    static void lines(OrderRequest r) {
        int n = size(r.getItems()) + size(r.getPromotions()) + size(r.getBeautyItems());
        if (n == 0) throw new IllegalArgumentException("Tu bolsa está vacía. Agrega un producto para hacer tu pedido.");
        if (n > MAX_LINES) throw new IllegalArgumentException("El pedido tiene demasiados productos distintos. Escríbenos por WhatsApp.");
        items(r.getItems());
        if (r.getPromotions() != null) for (OrderRequest.PromoLineRequest p : r.getPromotions()) {
            if (p == null || p.getPromotionId() == null) throw unreadable();
            quantity(p.getQuantity(), "cada promoción");
        }
        // La belleza la revisa BeautyOrderService, que conoce el nombre de cada producto.
    }

    static void items(List<OrderRequest.OrderItemRequest> items) {
        if (size(items) > MAX_LINES) throw new IllegalArgumentException("El pedido tiene demasiados productos distintos. Escríbenos por WhatsApp.");
        if (items != null) for (OrderRequest.OrderItemRequest i : items) {
            if (i == null || i.getProductId() == null) throw unreadable();
            quantity(i.getQuantity(), "cada perfume");
        }
    }

    /** Despues de juntar los renglones repetidos. */
    static void total(int quantity) {
        if (quantity > MAX_UNITS) throw new IllegalArgumentException("Un pedido lleva hasta " + MAX_UNITS + " unidades del mismo producto. Para más, escríbenos por WhatsApp.");
    }

    static void texts(OrderRequest r) {
        text("El nombre", r.getClientName(), 150);
        text("El celular", r.getClientPhone(), 30);
        text("El código de pedido", r.getExistingOrderCode(), 40);
        text("La referencia de pago", r.getYapeReference(), 200);
        text("El tipo de compra", r.getChannel(), 30);
        text("La forma de entrega", r.getDeliveryMethod(), 30);
        text("El nombre de quien recibe", r.getShippingName(), 150);
        text("El documento de quien recibe", r.getShippingDni(), 30);
        text("El celular de quien recibe", r.getShippingPhone(), 30);
        text("La dirección", r.getShippingAddress(), 255);
        text("El departamento", r.getShippingDepartment(), 60);
        text("La agencia", r.getShippingAgency(), 255);
    }

    static void mobile(String phone) {
        if (!Phones.isMobile(phone)) throw new IllegalArgumentException("Revisa tu celular: son 9 números y empieza con 9.");
    }

    private static void text(String what, String value, int max) {
        if (value == null) return;
        if (value.length() > max) throw new IllegalArgumentException(what + " no puede pasar de " + max + " letras.");
        // Postgres no guarda el caracter nulo; los demas de control tampoco pintan nada en estos datos.
        if (value.codePoints().anyMatch(c -> c < 32 && c != '\n' && c != '\r' && c != '\t')) {
            throw new IllegalArgumentException(what + " tiene un carácter que no se puede leer. Bórralo y escríbelo otra vez.");
        }
    }

    private static void quantity(Integer q, String of) {
        if (q == null || q < 1) throw new IllegalArgumentException("La cantidad de " + of + " debe ser 1 o más.");
        total(q);
    }

    private static IllegalArgumentException unreadable() {
        return new IllegalArgumentException("No pudimos leer el pedido. Actualiza la página e inténtalo otra vez.");
    }
    private static int size(List<?> l) { return l == null ? 0 : l.size(); }
}
