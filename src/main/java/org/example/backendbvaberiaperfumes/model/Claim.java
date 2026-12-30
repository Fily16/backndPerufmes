package org.example.backendbvaberiaperfumes.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.ZoneId;

/**
 * Hoja de Reclamacion del Libro de Reclamaciones virtual (DS 011-2011-PCM, Anexo I). Se conserva 2 anios como minimo:
 * no se edita ni se borra desde la aplicacion. Trae datos personales: solo sale con sesion del panel.
 */
@Entity
@Table(name = "claims")
public class Claim {

    public static final ZoneId LIMA = ZoneId.of("America/Lima");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Correlativo sin saltos; el id no sirve porque salta cuando un guardado falla. */
    @Column(name = "sheet_number", nullable = false, unique = true)
    private Long sheetNumber;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Clave del envio: si la web reintenta, no se crea otra hoja. */
    @Column(name = "request_key", unique = true, length = 64)
    private String requestKey;

    /** RECLAMO | QUEJA */
    @Column(nullable = false, length = 10)
    private String type;

    @Column(name = "consumer_name", nullable = false, length = 150)
    private String consumerName;

    /** DNI | CE | PASAPORTE */
    @Column(name = "document_type", nullable = false, length = 10)
    private String documentType;

    @Column(name = "document_number", nullable = false, length = 20)
    private String documentNumber;

    @Column(length = 250)
    private String address;

    @Column(length = 20)
    private String phone;

    @Column(length = 150)
    private String email;

    /** Menor de edad: van los datos del padre, madre o representante. */
    @Column(name = "is_minor", nullable = false)
    private boolean minor;

    @Column(name = "guardian_name", length = 150)
    private String guardianName;

    @Column(name = "guardian_address", length = 250)
    private String guardianAddress;

    @Column(name = "guardian_phone", length = 20)
    private String guardianPhone;

    @Column(name = "guardian_email", length = 150)
    private String guardianEmail;

    /** PRODUCTO | SERVICIO */
    @Column(name = "item_type", nullable = false, length = 10)
    private String itemType;

    @Column(name = "item_description", length = 300)
    private String itemDescription;

    @Column(name = "order_code", length = 30)
    private String orderCode;

    @Column(name = "amount_pen")
    private Double amountPen;

    @Column(nullable = false, length = 3000)
    private String detail;

    /** Pedido del consumidor: que solucion solicita. */
    @Column(name = "consumer_request", length = 1500)
    private String request;

    /** CORREO | CARTA: por donde pidio la respuesta. */
    @Column(name = "response_channel", nullable = false, length = 10)
    private String responseChannel;

    /** Numero que se muestra: 000000001-2026. */
    public String getCode() {
        return String.format("%09d-%d", sheetNumber, createdAt.atZone(LIMA).getYear());
    }

    public Long getId() { return id; }
    public Long getSheetNumber() { return sheetNumber; }
    public void setSheetNumber(Long sheetNumber) { this.sheetNumber = sheetNumber; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public String getRequestKey() { return requestKey; }
    public void setRequestKey(String requestKey) { this.requestKey = requestKey; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getConsumerName() { return consumerName; }
    public void setConsumerName(String consumerName) { this.consumerName = consumerName; }
    public String getDocumentType() { return documentType; }
    public void setDocumentType(String documentType) { this.documentType = documentType; }
    public String getDocumentNumber() { return documentNumber; }
    public void setDocumentNumber(String documentNumber) { this.documentNumber = documentNumber; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public boolean isMinor() { return minor; }
    public void setMinor(boolean minor) { this.minor = minor; }
    public String getGuardianName() { return guardianName; }
    public void setGuardianName(String guardianName) { this.guardianName = guardianName; }
    public String getGuardianAddress() { return guardianAddress; }
    public void setGuardianAddress(String guardianAddress) { this.guardianAddress = guardianAddress; }
    public String getGuardianPhone() { return guardianPhone; }
    public void setGuardianPhone(String guardianPhone) { this.guardianPhone = guardianPhone; }
    public String getGuardianEmail() { return guardianEmail; }
    public void setGuardianEmail(String guardianEmail) { this.guardianEmail = guardianEmail; }
    public String getItemType() { return itemType; }
    public void setItemType(String itemType) { this.itemType = itemType; }
    public String getItemDescription() { return itemDescription; }
    public void setItemDescription(String itemDescription) { this.itemDescription = itemDescription; }
    public String getOrderCode() { return orderCode; }
    public void setOrderCode(String orderCode) { this.orderCode = orderCode; }
    public Double getAmountPen() { return amountPen; }
    public void setAmountPen(Double amountPen) { this.amountPen = amountPen; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public String getRequest() { return request; }
    public void setRequest(String request) { this.request = request; }
    public String getResponseChannel() { return responseChannel; }
    public void setResponseChannel(String responseChannel) { this.responseChannel = responseChannel; }
}
