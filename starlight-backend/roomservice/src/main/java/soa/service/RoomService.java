package soa.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import soa.model.Room;
import soa.repo.RoomRepository;

import java.util.List;
import java.util.Optional;

@Service
public class RoomService {

    @Autowired
    RoomRepository RR;

    public List<Room> getAllRooms() {
        return RR.findAll();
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
    public boolean deleteRoom(Long id) {
        if (RR.existsById(id)) {
            RR.deleteById(id);
            return true;
        }
        return false;
    }
}

