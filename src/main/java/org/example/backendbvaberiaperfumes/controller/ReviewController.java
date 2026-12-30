package org.example.backendbvaberiaperfumes.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.example.backendbvaberiaperfumes.dto.ReviewRequest;
import org.example.backendbvaberiaperfumes.model.Review;
import org.example.backendbvaberiaperfumes.service.ReviewService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Opiniones: escribir pide codigo y celular del pedido; leer trae solo lo publicado; moderar pide sesion. */
@RestController
public class ReviewController {

    private final ReviewService reviews;
    private final OrderPublicAccess access;

    public ReviewController(ReviewService reviews, OrderPublicAccess access) {
        this.reviews = reviews;
        this.access = access;
    }

    @PostMapping("/api/reviews")
    public ResponseEntity<?> write(@RequestBody ReviewRequest request, HttpServletRequest http) {
        // Mismo contador que la consulta de pedidos: aqui tampoco se pueden ir probando codigos o celulares.
        if (access.isBlocked(http)) return access.tooMany();
        try {
            return ResponseEntity.ok(Map.of("status", reviews.write(request).getStatus()));
        } catch (ReviewService.NotYours e) {
            access.record(http, request.orderCode(), request.phone());
            return OrderPublicAccess.notFound();
        } catch (DataIntegrityViolationException e) { // doble envio a la vez
            return conflict(ReviewService.alreadyWritten());
        } catch (ReviewService.NotNow e) {
            return conflict(e);
        }
    }

    @GetMapping("/api/reviews")
    public ResponseEntity<?> ofProduct(@RequestParam(required = false) String slug, @RequestParam(required = false) Long productId) {
        if (slug != null && slug.chars().anyMatch(c -> c < 32)) return ResponseEntity.badRequest().body(Map.of("message", "Ese producto no existe."));
        if (slug != null) return ResponseEntity.ok(reviews.ofSlug(slug));
        if (productId != null) return ResponseEntity.ok(reviews.ofProduct(productId));
        return ResponseEntity.badRequest().body(Map.of("message", "Falta el producto."));
    }

    @GetMapping("/api/reviews/store")
    public ReviewService.Published ofStore() { return reviews.all(); }

    @GetMapping("/api/admin/reviews")
    public List<Review> list() { return reviews.forPanel(); }

    @GetMapping("/api/admin/reviews/pending-count")
    public Map<String, Long> pending() { return Map.of("pending", reviews.pending()); }

    @PostMapping("/api/admin/reviews/{id}/publish")
    public Review publish(@PathVariable Long id) { return reviews.publish(id); }

    @PostMapping("/api/admin/reviews/{id}/hide")
    public Review hide(@PathVariable Long id, @RequestBody Map<String, String> body) { return reviews.hide(id, body.get("reason")); }

    @PostMapping("/api/admin/reviews/{id}/reply")
    public Review reply(@PathVariable Long id, @RequestBody Map<String, String> body) { return reviews.reply(id, body.get("text")); }

    @ExceptionHandler(ReviewService.InvalidReview.class)
    ResponseEntity<?> invalid(ReviewService.InvalidReview e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage(), "field", e.field));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing() { return ResponseEntity.status(404).body(Map.of("message", "Esa opinión ya no existe.")); }

    private static ResponseEntity<?> conflict(ReviewService.NotNow e) {
        return ResponseEntity.status(409).body(Map.of("message", e.getMessage(), "code", e.code));
    }
}
