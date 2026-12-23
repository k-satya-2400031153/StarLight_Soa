package soa.exception;

/** Another request with the same Idempotency-Key is still being processed (HTTP 409). */
public class IdempotencyConflictException extends RuntimeException {
    public IdempotencyConflictException(String message) {
        super(message);
    }
}
