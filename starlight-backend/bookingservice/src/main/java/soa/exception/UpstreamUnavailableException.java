package soa.exception;

/** A required downstream dependency is unavailable and the operation must fail closed (HTTP 503). */
public class UpstreamUnavailableException extends RuntimeException {
    public UpstreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
