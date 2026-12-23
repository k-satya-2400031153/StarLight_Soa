package soa.service;

import jakarta.persistence.OptimisticLockException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import soa.exception.RoomSoldOutException;
import soa.model.Room;
import soa.repo.RoomRepository;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

@Service
public class RoomService {

    /** Stock value treated as "unlimited": bookings never reduce it. */
    public static final int UNLIMITED_STOCK = 999999;
    public static final int UNLIMITED_THRESHOLD = 100000;
    /** Bounded optimistic-lock retry budget. */
    public static final int MAX_LOCK_ATTEMPTS = 5;

    @Autowired
    RoomRepository RR;

    @Autowired(required = false)
    RoomInventoryTxHelper inventoryTxHelper;

    @Autowired(required = false)
    RoomCacheService roomCacheService;

    public List<Room> getAllRooms() {
        return RR.findAll().stream()
                .sorted(Comparator.comparing(Room::getId, Comparator.nullsLast(Long::compareTo)))
                .toList();
    }

    public Optional<Room> getRoomById(Long id) {
        return RR.findById(id);
    }

    public List<Room> searchRooms(String location, String type, Integer minPrice, Integer maxPrice, Integer guests) {
        final String loc = (location != null && !location.isEmpty()) ? location : null;
        final String typ = (type != null && !type.isEmpty()) ? type : null;
        Supplier<List<Room>> loader = () -> RR.searchRooms(loc, typ, minPrice, maxPrice, guests);
        if (roomCacheService == null) {
            return loader.get();
        }
        String key = String.join(":",
                loc == null ? "-" : loc.toLowerCase(),
                typ == null ? "-" : typ.toLowerCase(),
                String.valueOf(minPrice), String.valueOf(maxPrice), String.valueOf(guests));
        return roomCacheService.getOrLoadSearch(key, loader);
    }

    @Transactional
    public Room createRoom(Room room) {
        room.setId(null);
        room.setVersion(null); // never trust a client-supplied version
        if (room.getTotalRooms() <= 0) {
            room.setTotalRooms(UNLIMITED_STOCK);
            room.setRoomsLeft(UNLIMITED_STOCK);
            room.setAvailable(true);
        }
        Room saved = RR.save(room);
        evictCache();
        return saved;
    }

    @Transactional
    public Optional<Room> updateRoom(Long id, Room updatedRoom) {
        Optional<Room> result = RR.findById(id).map(existing -> {
            if (updatedRoom.getName() != null) existing.setName(updatedRoom.getName());
            if (updatedRoom.getType() != null) existing.setType(updatedRoom.getType());
            if (updatedRoom.getLocation() != null) existing.setLocation(updatedRoom.getLocation());
            if (updatedRoom.getDescription() != null) existing.setDescription(updatedRoom.getDescription());
            if (updatedRoom.getPricePerNight() > 0) existing.setPricePerNight(updatedRoom.getPricePerNight());
            if (updatedRoom.getMaxGuests() > 0) existing.setMaxGuests(updatedRoom.getMaxGuests());
            if (updatedRoom.getAmenities() != null) existing.setAmenities(updatedRoom.getAmenities());
            if (updatedRoom.getImage() != null) existing.setImage(updatedRoom.getImage());
            existing.setAvailable(updatedRoom.isAvailable());
            if (updatedRoom.getTotalRooms() > 0) existing.setTotalRooms(updatedRoom.getTotalRooms());
            if (updatedRoom.getRoomsLeft() >= 0) existing.setRoomsLeft(updatedRoom.getRoomsLeft());
            if (updatedRoom.getRating() > 0) existing.setRating(updatedRoom.getRating());
            if (updatedRoom.getReviewCount() >= 0) existing.setReviewCount(updatedRoom.getReviewCount());
            return RR.save(existing);
        });
        if (result.isPresent()) evictCache();
        return result;
    }

    /**
     * Reserve (delta &lt; 0) or release (delta &gt; 0) inventory with optimistic locking.
     * Deliberately NOT {@code @Transactional}: each attempt runs in its own transaction inside
     * {@link RoomInventoryTxHelper}, so a version conflict can be retried with fresh state.
     */
    public Room adjustInventory(Long id, int delta) {
        if (inventoryTxHelper == null) {
            return adjustInventoryLegacy(id, delta);
        }
        for (int attempt = 1; attempt <= MAX_LOCK_ATTEMPTS; attempt++) {
            try {
                Room updated = inventoryTxHelper.adjustOnce(id, delta);
                evictCache();
                return updated;
            } catch (ObjectOptimisticLockingFailureException | OptimisticLockException conflict) {
                if (attempt == MAX_LOCK_ATTEMPTS) {
                    break;
                }
                backoff(attempt);
            }
        }
        throw new RoomSoldOutException("High concurrency contention on room " + id + "; please retry");
    }

    private Room adjustInventoryLegacy(Long id, int delta) {
        Room room = RR.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Room not found with ID " + id));
        if (room.getTotalRooms() >= UNLIMITED_THRESHOLD) {
            room.setRoomsLeft(room.getTotalRooms());
            room.setAvailable(true);
            return RR.save(room);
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
        return RR.save(room);
    }

    @Transactional
    public boolean deleteRoom(Long id) {
        if (RR.existsById(id)) {
            RR.deleteById(id);
            evictCache();
            return true;
        }
        return false;
    }

    private void evictCache() {
        if (roomCacheService != null) {
            roomCacheService.evictAfterCommit();
        }
    }

    private static void backoff(int attempt) {
        try {
            Thread.sleep(10L * attempt + ThreadLocalRandom.current().nextInt(16));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
