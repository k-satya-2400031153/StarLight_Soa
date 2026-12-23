package soa.repo;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import soa.model.BookingAuditLog;

import java.util.List;

public interface BookingAuditLogRepository extends JpaRepository<BookingAuditLog, Long> {

    boolean existsByEventId(String eventId);

    List<BookingAuditLog> findTop50ByOrderByIdDesc();

    /** [roomId, eventType, count, revenue] */
    @Query("SELECT a.roomId, a.eventType, COUNT(a), COALESCE(SUM(a.totalPrice), 0) " +
           "FROM BookingAuditLog a WHERE a.roomId IS NOT NULL GROUP BY a.roomId, a.eventType")
    List<Object[]> demandByRoomAndType();
}
