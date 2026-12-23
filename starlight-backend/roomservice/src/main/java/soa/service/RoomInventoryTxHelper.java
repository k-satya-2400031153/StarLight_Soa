package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import soa.exception.RoomSoldOutException;
import soa.model.Room;
import soa.repo.RoomRepository;

import java.util.NoSuchElementException;

/**
 * One optimistic-locking attempt in its own short transaction.
 * <p>
 * Kept in a separate bean so {@link RoomService} can retry around it: each retry gets a fresh
 * persistence context (and therefore a fresh {@code version}), and {@code saveAndFlush} forces the
 * {@code UPDATE ... WHERE id=? AND version=?} to run inside this transaction so a lost race surfaces
 * here as an {@code ObjectOptimisticLockingFailureException} rather than at some later commit.
 */
@Service
public class RoomInventoryTxHelper {

    @Autowired
    RoomRepository RR;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Room adjustOnce(Long id, int delta) {
        Room room = RR.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Room not found with ID " + id));

        if (room.getTotalRooms() >= RoomService.UNLIMITED_THRESHOLD) {
            // Unlimited room: never decrement, never sell out
            room.setRoomsLeft(room.getTotalRooms());
            room.setAvailable(true);
            return RR.saveAndFlush(room);
        }

        int next = room.getRoomsLeft() + delta;
        if (next < 0) {
            throw new RoomSoldOutException("Room is sold out (no rooms left for ID " + id + ")");
        }
        if (room.getTotalRooms() > 0 && next > room.getTotalRooms()) {
            next = room.getTotalRooms();
        }
        room.setRoomsLeft(next);
        room.setAvailable(next > 0);
        return RR.saveAndFlush(room);
    }
}
