package org.example.backendbvaberiaperfumes.service;

import jakarta.mail.internet.MimeMessage;
import org.example.backendbvaberiaperfumes.model.Claim;
import org.example.backendbvaberiaperfumes.model.Order;
import org.example.backendbvaberiaperfumes.model.OrderBeautyItem;
import org.example.backendbvaberiaperfumes.model.OrderItem;
import org.example.backendbvaberiaperfumes.model.Product;
import org.example.backendbvaberiaperfumes.repository.OrderBeautyItemRepository;
import org.example.backendbvaberiaperfumes.repository.OrderItemRepository;
import org.example.backendbvaberiaperfumes.repository.OrderRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Envía por correo la notificación cuando un pedido se SEPARA (aceptación).
 * Configurar MAIL_USERNAME / MAIL_PASSWORD (contraseña de aplicación de Gmail).
 */
@Service
public class EmailService {

    private final JavaMailSender mailSender;
    private final OrderRepository orderRepo;
    private final OrderItemRepository orderItemRepo;
    private final OrderBeautyItemRepository beautyRepo;

    @Value("${spring.mail.username:}")
    private String mailUsername;

    @Value("${spring.mail.password:}")
    private String mailPassword;

    /** API key de Resend (envío por HTTP, funciona en Render donde el SMTP está bloqueado). */
    @Value("${resend.api.key:}")
    private String resendApiKey;

    @Value("${app.notify.from:}")
    private String from;

    @Value("${app.notify.emails:}")
    private String notifyEmails;

    /** Quien vende, para la Hoja de Reclamacion. El domicilio no se muestra mientras este vacio. */
    @Value("${app.claims.provider.name:}")
    private String providerName;
    @Value("${app.claims.provider.ruc:}")
    private String providerRuc;
    @Value("${app.claims.provider.address:}")
    private String providerAddress;

    public EmailService(JavaMailSender mailSender, OrderRepository orderRepo, OrderItemRepository orderItemRepo,
                        OrderBeautyItemRepository beautyRepo) {
        this.mailSender = mailSender;
        this.orderRepo = orderRepo;
        this.orderItemRepo = orderItemRepo;
        this.beautyRepo = beautyRepo;
    }

    /** Diagnóstico: intenta enviar un correo de prueba y devuelve el resultado o el error exacto. */
    public java.util.Map<String, Object> diagnose(String to) {
        java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("method", method());
        r.put("user", mailUsername);
        r.put("from", (from == null || from.isBlank()) ? mailUsername : from);
        r.put("resendKeySet", resendEnabled());
        r.put("smtpPasswordSet", smtpEnabled());
        r.put("recipients", notifyEmails);
        if (!configured()) {
            r.put("result", "Sin credenciales (configura RESEND_API_KEY o MAIL_PASSWORD)");
            return r;
        }
        String dest = (to != null && !to.isBlank()) ? to.trim() : mailUsername;
        String err = sendHtml("Prueba de correo · Nurevia",
                "<b>El envío de correos funciona.</b> Este es un mensaje de prueba.", new String[]{ dest });
        r.put("result", err == null ? ("ENVIADO OK a " + dest) : ("ERROR -> " + err));
        return r;
    }

    @jakarta.annotation.PostConstruct
    void logConfig() {
        System.out.println("[EmailService] Config correo -> metodo=" + method()
                + " resendKey=" + resendEnabled() + " smtpPass=" + smtpEnabled()
                + " from=" + from + " to=" + notifyEmails);
    }

    /** Dispara el correo en segundo plano para no bloquear la respuesta ni romper el flujo si falla. */
    public void sendNewOrderNotification(Long orderId) {
        new Thread(() -> {
            try { doSend(orderId); }
            catch (Exception e) { System.err.println("[EmailService] No se pudo enviar la notificación: " + e.getMessage()); }
        }, "order-mail-" + orderId).start();
    }

    private boolean resendEnabled() { return resendApiKey != null && !resendApiKey.isBlank(); }
    private boolean smtpEnabled() {
        return mailUsername != null && !mailUsername.isBlank() && mailPassword != null && !mailPassword.isBlank();
    }
    private boolean configured() { return resendEnabled() || smtpEnabled(); }
    private String method() { return resendEnabled() ? "Resend/HTTP" : "SMTP"; }

    private void doSend(Long orderId) {
        if (!configured()) {
            System.out.println("[EmailService] Sin credenciales (RESEND_API_KEY o MAIL_PASSWORD); se omite el correo.");
            return;
        }
        String[] recipients = Arrays.stream(notifyEmails.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
        if (recipients.length == 0) return;

        Order order = orderRepo.findById(orderId).orElse(null);
        if (order == null) return;
        List<OrderItem> items = orderItemRepo.findByOrderId(orderId); // product es EAGER

        String subject = "Nuevo pedido · " + safe(order.getOrderCode()) + " · " + safe(order.getClientName());
        String html = buildHtml(order, items, beautyRepo.findByOrderIdOrderById(orderId));

        String err = sendHtml(subject, html, recipients);
        if (err == null) System.out.println("[EmailService] Notificación enviada (" + method() + ") para " + order.getOrderCode());
        else System.err.println("[EmailService] Error enviando correo: " + err);
    }

    /** Hoja de Reclamacion ya guardada: aviso al duenio y copia al consumidor, en segundo plano. */
    public void sendClaim(Claim claim) {
        new Thread(() -> {
            if (!configured()) {
                System.err.println("[EmailService] Sin credenciales: la hoja " + claim.getCode() + " no se envio por correo.");
                return;
            }
            String type = "QUEJA".equals(claim.getType()) ? "Queja" : "Reclamo";
            String[] owner = Arrays.stream(notifyEmails.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
            if (owner.length > 0) sendClaimTo("aviso", claim, type + " N° " + claim.getCode() + " · Libro de Reclamaciones", buildClaimHtml(claim), owner);
            String copy = claim.getEmail() != null ? claim.getEmail() : claim.getGuardianEmail();
            if (copy != null) sendClaimTo("copia", claim, "Tu Hoja de Reclamación N° " + claim.getCode() + " · Nurevia", buildClaimReceipt(claim), new String[]{ copy });
        }, "claim-mail-" + claim.getSheetNumber()).start();
    }

    /** El detalle del error puede traer correos: en el registro solo va el numero de hoja. */
    private void sendClaimTo(String what, Claim claim, String subject, String html, String[] to) {
        if (sendHtml(subject, html, to) != null) {
            System.err.println("[EmailService] No salio el correo (" + what + ") de la hoja " + claim.getCode() + "; esta guardada en el panel.");
        }
    }

    /** Hoja completa, con los mismos datos del Anexo I del Reglamento del Libro de Reclamaciones. */
    String buildClaimHtml(Claim c) {
        java.time.ZonedDateTime when = c.getCreatedAt().atZone(Claim.LIMA);
        StringBuilder rows = new StringBuilder();
        claimSection(rows, "Proveedor");
        claimRow(rows, "Nombre", providerName);
        claimRow(rows, "RUC", providerRuc);
        claimRow(rows, "Domicilio", providerAddress);
        claimSection(rows, "Consumidor");
        claimRow(rows, "Nombre", c.getConsumerName());
        claimRow(rows, "Documento", ("PASAPORTE".equals(c.getDocumentType()) ? "Pasaporte" : c.getDocumentType()) + " " + c.getDocumentNumber());
        claimRow(rows, "Domicilio", c.getAddress());
        claimRow(rows, "Teléfono", c.getPhone());
        claimRow(rows, "Correo", c.getEmail());
        if (c.isMinor()) {
            claimSection(rows, "Padre, madre o representante (menor de edad)");
            claimRow(rows, "Nombre", c.getGuardianName());
            claimRow(rows, "Domicilio", c.getGuardianAddress());
            claimRow(rows, "Teléfono", c.getGuardianPhone());
            claimRow(rows, "Correo", c.getGuardianEmail());
        }
        claimSection(rows, "Producto o servicio");
        claimRow(rows, "Tipo", "SERVICIO".equals(c.getItemType()) ? "Servicio" : "Producto");
        claimRow(rows, "Descripción", c.getItemDescription());
        claimRow(rows, "Pedido", c.getOrderCode());
        claimRow(rows, "Monto", c.getAmountPen() == null ? null : "S/ " + money(c.getAmountPen()));
        claimSection(rows, "QUEJA".equals(c.getType()) ? "Queja" : "Reclamo");
        claimRow(rows, "Detalle", c.getDetail());
        claimRow(rows, "Pedido del consumidor", c.getRequest());
        claimRow(rows, "Respuesta por", "CARTA".equals(c.getResponseChannel()) ? "Carta al domicilio" : "Correo electrónico");
        claimRow(rows, "Conformidad", "El consumidor declaró estar conforme con lo escrito.");

        String intro = "Responde por escrito, por " + ("CARTA".equals(c.getResponseChannel()) ? "carta" : "correo") + ", en 15 días hábiles como máximo. No se puede ampliar. "
                    + "Sin contar feriados, vence el " + claimDeadline(when.toLocalDate()).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) + ".";
        return "<div style=\"font-family:Arial,Helvetica,sans-serif;max-width:640px;margin:0 auto;color:#1a1a1a\">"
            + "<h2 style=\"margin:0;font-size:20px\">Libro de Reclamaciones</h2>"
            + "<p style=\"margin:4px 0 0;font-size:15px\"><b>Hoja de Reclamación N° " + c.getCode() + "</b><br>"
            + when.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) + " (hora de Lima)</p>"
            + "<p style=\"margin:14px 0;font-size:14px\">" + intro + "</p>"
            + "<table style=\"width:100%;border-collapse:collapse;font-size:14px\">" + rows + "</table>"
            + "<p style=\"margin-top:18px;font-size:12px;color:#555\">La formulación del reclamo no impide acudir a otras vías de solución de controversias ni es requisito previo para interponer una denuncia ante el INDECOPI. "
            + "El proveedor debe dar respuesta en un plazo no mayor a quince (15) días hábiles.</p></div>";
    }

    /**
     * Constancia para el consumidor. El correo lo escribe cualquiera, sin comprobar que sea suyo: por eso NO lleva nada
     * de lo que escribio (ni su nombre), o la tienda serviria para mandar mensajes ajenos. La hoja completa la guarda o
     * imprime en la pagina al registrarla.
     */
    String buildClaimReceipt(Claim c) {
        StringBuilder rows = new StringBuilder();
        claimRow(rows, "Proveedor", providerName);
        claimRow(rows, "RUC", providerRuc);
        claimRow(rows, "Tipo", "QUEJA".equals(c.getType()) ? "Queja" : "Reclamo");
        claimRow(rows, "Sobre", "SERVICIO".equals(c.getItemType()) ? "Un servicio" : "Un producto");
        claimRow(rows, "Respuesta por", "CARTA".equals(c.getResponseChannel()) ? "Carta al domicilio" : "Correo electrónico");
        return "<div style=\"font-family:Arial,Helvetica,sans-serif;max-width:640px;margin:0 auto;color:#1a1a1a\">"
            + "<h2 style=\"margin:0;font-size:20px\">Libro de Reclamaciones</h2>"
            + "<p style=\"margin:4px 0 0;font-size:15px\"><b>Hoja de Reclamación N° " + c.getCode() + "</b><br>"
            + c.getCreatedAt().atZone(Claim.LIMA).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) + " (hora de Lima)</p>"
            + "<p style=\"margin:14px 0;font-size:14px\">Recibimos tu hoja y ya está registrada. Te responderemos por escrito en 15 días hábiles como máximo.</p>"
            + "<table style=\"width:100%;border-collapse:collapse;font-size:14px\">" + rows + "</table>"
            + "<p style=\"margin:14px 0;font-size:14px\">Por seguridad, este correo no repite lo que escribiste. Si necesitas la hoja completa, pídela por WhatsApp con el número de arriba.</p>"
            + "<p style=\"margin-top:18px;font-size:12px;color:#555\">La formulación del reclamo no impide acudir a otras vías de solución de controversias ni es requisito previo para interponer una denuncia ante el INDECOPI. "
            + "Si no registraste ninguna hoja, ignora este correo.</p></div>";
    }

    private static void claimSection(StringBuilder rows, String title) {
        rows.append("<tr><td colspan=\"2\" style=\"padding:16px 0 4px;border-bottom:1px solid #1a1a1a;font-weight:700\">").append(title).append("</td></tr>");
    }

    private static void claimRow(StringBuilder rows, String label, String value) {
        if (value == null || value.isBlank()) return;
        rows.append("<tr><td style=\"padding:6px 12px 6px 0;width:150px;color:#555;vertical-align:top\">").append(label)
            .append("</td><td style=\"padding:6px 0;vertical-align:top\">").append(esc(value).replace("\n", "<br>")).append("</td></tr>");
    }

    /** 15 dias de lunes a viernes desde el dia siguiente. No conoce feriados: con ellos el plazo real es posterior. */
    static java.time.LocalDate claimDeadline(java.time.LocalDate day) {
        for (int left = 15; left > 0; ) {
            day = day.plusDays(1);
            if (day.getDayOfWeek().getValue() < 6) left--;
        }
        return day;
    }

    /** Envía HTML a los destinatarios. Devuelve null si OK, o el mensaje de error.
     *  Usa Resend (HTTP, funciona en Render) si hay API key; si no, SMTP (local). */
    private String sendHtml(String subject, String html, String[] recipients) {
        String fromAddr = (from == null || from.isBlank()) ? mailUsername : from;
        if (resendEnabled()) {
            try {
                org.springframework.web.client.RestTemplate rest = new org.springframework.web.client.RestTemplate();
                org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
                h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
                h.setBearerAuth(resendApiKey);
                java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
                body.put("from", "Nurevia <" + fromAddr + ">");
                body.put("to", java.util.Arrays.asList(recipients));
                body.put("subject", subject);
                body.put("html", html);
                rest.postForEntity("https://api.resend.com/emails",
                        new org.springframework.http.HttpEntity<>(body, h), String.class);
                return null;
            } catch (Exception e) {
                return "Resend: " + e.getMessage();
            }
        }
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(msg, true, "UTF-8");
            helper.setFrom(fromAddr);
            helper.setTo(recipients);
            helper.setSubject(subject);
            helper.setText(html, true);
            mailSender.send(msg);
            return null;
        } catch (Exception e) {
            return "SMTP: " + e.getMessage();
        }
    }

    /** Sin productos de belleza el correo es el de siempre. Solo belleza: sin separación ni canal de perfumes. */
    String buildHtml(Order order, List<OrderItem> items, List<OrderBeautyItem> beauty) {
        double beautyTotal = beauty.stream().mapToDouble(OrderBeautyItem::getSubtotalPen).sum(); // de la lista: aquí el pedido ya no tiene sesión
        boolean onlyBeauty = !beauty.isEmpty() && items.isEmpty() && Math.abs(beautyTotal - (order.getTotalPen() != null ? order.getTotalPen() : 0)) < 0.005;
        StringBuilder rows = new StringBuilder();
        int totalUnits = 0;
        for (OrderItem it : items) {
            Product p = it.getProduct();
            int qty = it.getQuantity() != null ? it.getQuantity() : 0;
            totalUnits += qty;
            String img = p != null && p.getImageUrl() != null && !p.getImageUrl().isBlank()
                    ? "<img src=\"" + esc(p.getImageUrl()) + "\" alt=\"\" width=\"56\" height=\"56\" style=\"width:56px;height:56px;object-fit:contain;border-radius:8px;background:#f5f5f7\">"
                    : "<div style=\"width:56px;height:56px;border-radius:8px;background:#f0f0f3\"></div>";
            String name = p != null ? (esc(p.getBrand()) + " " + esc(p.getName()) + (p.getMl() != null ? " · " + p.getMl() + "ml" : "")) : "—";
            rows.append("<tr>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee\">").append(img).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;font-size:14px\">").append(name).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:center;font-weight:700\">x").append(qty).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:right\">S/ ").append(money(it.getUnitPricePen())).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:right;font-weight:700\">S/ ").append(money(it.getSubtotalPen())).append("</td>")
                .append("</tr>");
        }

        if (!beauty.isEmpty() && !onlyBeauty) {
            rows.append("<tr><td colspan=\"5\" style=\"padding:14px 6px 4px;font-size:12px;color:#999;font-weight:700\">Belleza</td></tr>");
        }
        for (OrderBeautyItem b : beauty) {
            totalUnits += b.getQuantity();
            rows.append("<tr>")
                .append("<td colspan=\"2\" style=\"padding:8px 6px;border-bottom:1px solid #eee;font-size:14px\">").append(esc(b.getProductName())).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:center;font-weight:700\">x").append(b.getQuantity()).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:right\">S/ ").append(money(b.getUnitPricePen())).append("</td>")
                .append("<td style=\"padding:8px 6px;border-bottom:1px solid #eee;text-align:right;font-weight:700\">S/ ").append(money(b.getSubtotalPen())).append("</td>")
                .append("</tr>");
        }
        String channel = "STOCK".equalsIgnoreCase(order.getChannel()) ? "Entrega inmediata (stock)" : "Consolidado (por encargo)";
        if (onlyBeauty) channel = "Belleza";
        else if (!beauty.isEmpty()) channel += " + belleza";

        String delivery;
        if ("SHALOM".equalsIgnoreCase(order.getDeliveryMethod()) || "PROVINCIA".equalsIgnoreCase(order.getDeliveryMethod())) {
            String destino = (order.getShippingDepartment() != null || order.getShippingAgency() != null)
                    ? (safe(order.getShippingDepartment()) + " - " + safe(order.getShippingAgency()))
                    : safe(order.getShippingAddress());
            delivery = "<b>Provincia (Shalom)</b><br>" +
                    "DNI: " + safe(order.getShippingDni()) + "<br>" +
                    "Nombre: " + safe(order.getShippingName()) + "<br>" +
                    "Destino: " + esc(destino) + "<br>" +
                    "Teléfono: " + safe(order.getShippingPhone());
        } else {
            // En Lima la tienda guarda el distrito en shippingAddress; los pedidos de antes no lo traen.
            String distrito = order.getShippingAddress();
            delivery = "<b>Lima</b> (coordinar entrega)" + (distrito == null || distrito.isBlank() ? "" : "<br>Distrito: " + esc(distrito.trim()));
        }

        // Solo en pedidos con belleza que lo llevan: los demás correos quedan como siempre.
        boolean allOnDelivery = order.isPayOnDelivery() && "STOCK".equalsIgnoreCase(order.getChannel());
        Double shipping = order.getShippingPen();
        String pago = !order.isPayOnDelivery() ? "" : detailRow("Pago", "<b>Al recibir</b>: S/ " + money((allOnDelivery ? order.getTotalPen() : beautyTotal)
                + (shipping == null ? 0 : shipping)) + (allOnDelivery ? "" : " de belleza")
                + (order.isFreeShipping() ? "" : shipping == null ? " + envío" : " (envío S/ " + money(shipping) + " incluido)"));
        String envio = !order.isFreeShipping() ? "" : detailRow("Envío", "<b>Gratis</b>: lo paga Nurevia");

        String fecha = order.getUpdatedAt() != null
                ? order.getUpdatedAt().format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")) : "";

        return "<div style=\"font-family:Arial,Helvetica,sans-serif;max-width:640px;margin:0 auto;color:#1a1a2e\">"
            + "<div style=\"background:#111;color:#fff;padding:18px 22px;border-radius:12px 12px 0 0\">"
            + "<h2 style=\"margin:0;font-size:18px\">Nuevo pedido registrado</h2>"
            + "<p style=\"margin:6px 0 0;opacity:.85;font-size:13px\">Pedido " + safe(order.getOrderCode()) + " · " + fecha + "</p>"
            + "</div>"
            + "<div style=\"border:1px solid #eee;border-top:none;border-radius:0 0 12px 12px;padding:20px 22px\">"
            + "<table style=\"width:100%;font-size:14px;margin-bottom:14px\">"
            + "<tr><td style=\"padding:3px 0;color:#777\">Realizado por (cliente)</td><td style=\"padding:3px 0;text-align:right;font-weight:600\">" + safe(order.getClientName()) + " · " + safe(order.getClientPhone()) + "</td></tr>"
            + "<tr><td style=\"padding:3px 0;color:#777\">Canal</td><td style=\"padding:3px 0;text-align:right;font-weight:600\">" + channel + "</td></tr>"
            + "<tr><td style=\"padding:3px 0;color:#777;vertical-align:top\">Entrega</td><td style=\"padding:3px 0;text-align:right\">" + delivery + "</td></tr>"
            + pago + envio
            + "</table>"
            + "<table style=\"width:100%;border-collapse:collapse\">"
            + "<thead><tr style=\"text-align:left;font-size:12px;color:#999\">"
            + "<th style=\"padding:6px\"></th><th style=\"padding:6px\">" + (onlyBeauty ? "Producto" : "Perfume") + "</th><th style=\"padding:6px;text-align:center\">Cant.</th><th style=\"padding:6px;text-align:right\">Precio</th><th style=\"padding:6px;text-align:right\">Subtotal</th>"
            + "</tr></thead><tbody>" + rows + "</tbody></table>"
            + "<table style=\"width:100%;font-size:15px;margin-top:14px\">"
            + "<tr><td style=\"padding:3px 0;color:#777\">Unidades</td><td style=\"padding:3px 0;text-align:right\">" + totalUnits + "</td></tr>"
            + (onlyBeauty || allOnDelivery ? "" : "<tr><td style=\"padding:3px 0;color:#777\">Separación</td><td style=\"padding:3px 0;text-align:right\">S/ " + money(order.getDepositAmountPen()) + "</td></tr>"
            + "<tr><td style=\"padding:3px 0;color:#777\">Resta por pagar</td><td style=\"padding:3px 0;text-align:right\">S/ " + money(order.getRemainingPen()) + "</td></tr>")
            + "<tr><td style=\"padding:8px 0 0;font-weight:800;font-size:17px\">Total</td><td style=\"padding:8px 0 0;text-align:right;font-weight:800;font-size:17px\">S/ " + money(order.getTotalPen()) + "</td></tr>"
            + "</table>"
            + "<p style=\"margin-top:18px;font-size:12px;color:#aaa\">Nurevia · notificación automática" + (onlyBeauty || allOnDelivery ? "" : " de separación") + "</p>"
            + "</div></div>";
    }

    private static String detailRow(String label, String html) {
        return "<tr><td style=\"padding:3px 0;color:#777\">" + label + "</td><td style=\"padding:3px 0;text-align:right\">" + html + "</td></tr>";
    }

    private static String money(Double v) {
        return String.format(Locale.US, "%.2f", v != null ? v : 0.0);
    }
    private static String safe(String s) { return s == null ? "" : esc(s); }
    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
