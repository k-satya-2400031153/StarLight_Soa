package soa.exception;

/**
 * Raised when a room has no inventory left, or when optimistic-lock contention
 * could not be resolved within the bounded retry budget. Mapped to HTTP 409.
 */
public class RoomSoldOutException extends RuntimeException {
    public RoomSoldOutException(String message) {
        super(message);
    }
}
