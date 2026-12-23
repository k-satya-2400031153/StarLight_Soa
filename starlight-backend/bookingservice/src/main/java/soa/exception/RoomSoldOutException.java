package soa.exception;

/** Room has no inventory left (HTTP 409 from ROOM-SERVICE). Business error: never retried, never trips the circuit breaker. */
public class RoomSoldOutException extends RuntimeException {
    public RoomSoldOutException(String message) {
        super(message);
    }
}
