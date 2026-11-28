package soa.controller;

import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import soa.model.RoomReview;
import soa.service.ReviewService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    @Autowired
    ReviewService reviewService;

    @GetMapping("/room/{roomId}")
    public List<RoomReview> getReviewsByRoom(@PathVariable Long roomId) {
        return reviewService.getReviewsByRoom(roomId);
    }

    @PostMapping
    public ResponseEntity<RoomReview> addReview(@Valid @RequestBody RoomReview review) {
        RoomReview created = reviewService.addReview(review);
        return ResponseEntity.status(201).body(created);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> deleteReview(
            @PathVariable Long id,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String role) {
        reviewService.deleteReview(id, username, role);
        return ResponseEntity.ok(Map.of(
                "status", "success",
                "message", "Review " + id + " deleted successfully"
        ));
    }
}
