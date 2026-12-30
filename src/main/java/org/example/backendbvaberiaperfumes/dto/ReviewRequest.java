package org.example.backendbvaberiaperfumes.dto;

/** Opinion que manda el comprador. Sin productSlug ni productId es una opinion de la tienda. */
public record ReviewRequest(String orderCode, String phone, Integer rating, String text, String displayName,
                            String productSlug, Long productId) {}
