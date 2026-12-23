package soa.service;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import soa.client.BookingServiceClient;
import soa.client.ReviewMlClient;
import soa.model.Room;
import soa.model.RoomReview;
import soa.repo.RoomRepository;
import soa.repo.RoomReviewRepository;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Service
public class ReviewService {

    @Autowired
    RoomReviewRepository reviewRepository;

    @Autowired
    RoomRepository roomRepository;

    @Autowired(required = false)
    DiscoveryClient discoveryClient;

    @Autowired(required = false)
    LoadBalancerClient loadBalancerClient;

    /** Resilience4j-protected Room -> Booking client (null in plain Mockito unit tests). */
    @Autowired(required = false)
    BookingServiceClient bookingServiceClient;

    @Autowired(required = false)
    RoomCacheService roomCacheService;

    @Autowired(required = false)
    ReviewMlClient reviewMlClient;

    public List<RoomReview> getReviewsByRoom(Long roomId) {
        return reviewRepository.findByRoomIdOrderByCreatedAtDesc(roomId);
    }

    @Transactional
    public RoomReview addReview(RoomReview review) {
        Room room = roomRepository.findById(review.getRoomId())
                .orElseThrow(() -> new NoSuchElementException("Room not found with ID " + review.getRoomId()));

        if (review.getUsername() == null || review.getUsername().isBlank()) {
            review.setUsername("guest");
        }

        // Cross-service check with BOOKING-SERVICE to badge verified stays
        review.setVerifiedStay(hasVerifiedBooking(review.getUsername(), review.getRoomId()));
        review.setId(null);

        RoomReview saved = reviewRepository.save(review);

        // Update aggregate rating & reviewCount on Room entity
        int oldCount = Math.max(0, room.getReviewCount());
        double newAvg = ((room.getRating() * oldCount) + saved.getRating()) / (oldCount + 1.0);
        room.setReviewCount(oldCount + 1);
        room.setRating(Math.round(newAvg * 10.0) / 10.0);
        roomRepository.save(room);
        evictSearchCache();
        triggerAsyncNlpEnrichment(saved);

        return saved;
    }

    private void triggerAsyncNlpEnrichment(RoomReview saved) {
        if (reviewMlClient == null || saved.getId() == null) return;
        final Long id = saved.getId();
        final String title = saved.getTitle();
        final String comment = saved.getComment();
        final String cid = MDC.get("correlationId");
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    reviewMlClient.enrichReviewAsync(id, title, comment, cid);
                }
            });
        } else {
            reviewMlClient.enrichReviewAsync(id, title, comment, cid);
        }
    }

    @Transactional
    public boolean deleteReview(Long id, String requester, String role) {
        RoomReview review = reviewRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Review not found with ID " + id));

        boolean isAdmin = role != null && role.equalsIgnoreCase("ADMIN");
        boolean isOwner = requester != null && requester.equals(review.getUsername());
        if (!isAdmin && !isOwner && requester != null && !requester.isBlank()) {
            throw new IllegalArgumentException("Only the review author or ADMIN can delete this review");
        }

        roomRepository.findById(review.getRoomId()).ifPresent(room -> {
            int count = room.getReviewCount();
            if (count <= 1) {
                room.setReviewCount(0);
                room.setRating(0.0);
            } else {
                double recalculated = ((room.getRating() * count) - review.getRating()) / (count - 1.0);
                room.setReviewCount(count - 1);
                room.setRating(Math.max(0.0, Math.round(recalculated * 10.0) / 10.0));
            }
            roomRepository.save(room);
        });

        reviewRepository.deleteById(id);
        evictSearchCache();
        return true;
    }

    private void evictSearchCache() {
        if (roomCacheService != null) {
            roomCacheService.evictAfterCommit();
        }
    }

    private boolean hasVerifiedBooking(String username, Long roomId) {
        if (bookingServiceClient != null) {
            return bookingServiceClient.hasVerifiedBooking(username, roomId);
        }
        String baseUrl = resolveBookingServiceUrl();
        if (baseUrl == null || username == null || username.isBlank()) {
            return false;
        }
        try {
            RestClient client = RestClient.create();
            List<?> bookings = client.get()
                    .uri(baseUrl + "/api/bookings/user/" + username)
                    .retrieve()
                    .body(List.class);
            if (bookings == null) return false;
            for (Object item : bookings) {
                if (item instanceof Map<?, ?> map) {
                    Object rId = map.get("roomId");
                    Object status = map.get("status");
                    if (rId != null && Long.parseLong(rId.toString()) == roomId
                            && (status == null || !"CANCELLED".equalsIgnoreCase(status.toString()))) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("ReviewService [Inter-Service Note]: Unable to verify stay with BOOKING-SERVICE: " + e.getMessage());
        }
        return false;
    }

    private String resolveBookingServiceUrl() {
        if (loadBalancerClient != null) {
            ServiceInstance chosen = loadBalancerClient.choose("BOOKING-SERVICE");
            if (chosen != null) return chosen.getUri().toString();
        }
        if (discoveryClient != null) {
            List<ServiceInstance> instances = discoveryClient.getInstances("BOOKING-SERVICE");
            if (instances != null && !instances.isEmpty()) {
                return instances.get(0).getUri().toString();
            }
        }
        return null;
    }
}
