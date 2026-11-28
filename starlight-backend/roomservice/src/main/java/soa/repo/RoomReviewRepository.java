package soa.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import soa.model.RoomReview;

import java.util.List;

public interface RoomReviewRepository extends JpaRepository<RoomReview, Long> {
    List<RoomReview> findByRoomIdOrderByCreatedAtDesc(Long roomId);
}
