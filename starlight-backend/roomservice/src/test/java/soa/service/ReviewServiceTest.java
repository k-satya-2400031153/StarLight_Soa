package soa.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import soa.model.Room;
import soa.model.RoomReview;
import soa.repo.RoomRepository;
import soa.repo.RoomReviewRepository;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class ReviewServiceTest {

    @Mock
    private RoomReviewRepository reviewRepository;

    @Mock
    private RoomRepository roomRepository;

    @InjectMocks
    private ReviewService reviewService;

    @Test
    @DisplayName("[Positive] Adding a review recalculates room average rating and increments count")
    void addReviewUpdatesRoomRating() {
        Room room = new Room("Deluxe Room", "DELUXE", "Maldives", "Desc", 18000, 2, "WiFi", "img.jpg", true, 5, 3, 4.0, 1);
        room.setId(1L);
        RoomReview review = new RoomReview(1L, "satya", 5, "Amazing", "Loved the stay", false);

        when(roomRepository.findById(1L)).thenReturn(Optional.of(room));
        when(reviewRepository.save(any(RoomReview.class))).thenAnswer(inv -> inv.getArgument(0));
        when(roomRepository.save(any(Room.class))).thenAnswer(inv -> inv.getArgument(0));

        RoomReview saved = reviewService.addReview(review);

        assertThat(saved.getRating()).isEqualTo(5);
        assertThat(room.getReviewCount()).isEqualTo(2);
        assertThat(room.getRating()).isEqualTo(4.5);
        verify(roomRepository).save(room);
    }

    @Test
    @DisplayName("[Negative] Deleting another user's review without ADMIN role throws IllegalArgumentException")
    void deleteReviewUnauthorizedThrows() {
        RoomReview review = new RoomReview(1L, "satya", 5, "Nice", "Great", true);
        review.setId(10L);
        when(reviewRepository.findById(10L)).thenReturn(Optional.of(review));

        assertThatThrownBy(() -> reviewService.deleteReview(10L, "otherUser", "USER"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ADMIN");
    }
}
