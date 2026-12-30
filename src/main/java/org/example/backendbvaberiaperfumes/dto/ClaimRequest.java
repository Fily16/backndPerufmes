package org.example.backendbvaberiaperfumes.dto;

/** Hoja de Reclamacion tal como llega de la tienda. Que es obligatorio lo decide ClaimService. */
public record ClaimRequest(
        String requestKey,
        String type, String consumerName, String documentType, String documentNumber,
        String address, String phone, String email,
        Boolean minor, String guardianName, String guardianAddress, String guardianPhone, String guardianEmail,
        String itemType, String itemDescription, String orderCode, Double amountPen,
        String detail, String request, String responseChannel, Boolean conformity) {
}
