package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import soa.model.Room;
import soa.repo.RoomRepository;

import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

@Service
public class RoomService {

    /** Stock value treated as "unlimited": bookings never reduce it. */
    public static final int UNLIMITED_STOCK = 999999;
    public static final int UNLIMITED_THRESHOLD = 100000;

    @Autowired
    RoomRepository RR;

    public List<Room> getAllRooms() {
        return RR.findAll().stream()
                .sorted(Comparator.comparing(Room::getId, Comparator.nullsLast(Long::compareTo)))
                .toList();
    }

    public Optional<Room> getRoomById(Long id) {
        return RR.findById(id);
    }

    public List<Room> searchRooms(String location, String type, Integer minPrice, Integer maxPrice, Integer guests) {
        return RR.searchRooms(
                (location != null && !location.isEmpty()) ? location : null,
                (type != null && !type.isEmpty()) ? type : null,
                minPrice,
                maxPrice,
                guests
        );
    }

    @Transactional
    public Room createRoom(Room room) {
        room.setId(null);
        if (room.getTotalRooms() <= 0) {
            room.setTotalRooms(UNLIMITED_STOCK);
            room.setRoomsLeft(UNLIMITED_STOCK);
            room.setAvailable(true);
        }
        return RR.save(room);
    }

    @Transactional
    public Optional<Room> updateRoom(Long id, Room updatedRoom) {
        return RR.findById(id).map(existing -> {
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
    }

    @Transactional
    public Room adjustInventory(Long id, int delta) {
        Room room = RR.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Room not found with ID " + id));
        if (room.getTotalRooms() >= UNLIMITED_THRESHOLD) {
            // Unlimited room: never decrement, never sell out
            room.setRoomsLeft(room.getTotalRooms());
            room.setAvailable(true);
            return RR.save(room);
        }
        int nextRoomsLeft = room.getRoomsLeft() + delta;
        if (nextRoomsLeft < 0) {
            throw new IllegalArgumentException("Room is sold out (no rooms left for ID " + id + ")");
        }
        if (room.getTotalRooms() > 0 && nextRoomsLeft > room.getTotalRooms()) {
            nextRoomsLeft = room.getTotalRooms();
        }
        room.setRoomsLeft(nextRoomsLeft);
        room.setAvailable(nextRoomsLeft > 0);
        return RR.save(room);
    }

    @Transactional
    public boolean deleteRoom(Long id) {
        if (RR.existsById(id)) {
            RR.deleteById(id);
            return true;
        }
        return false;
    }
}

