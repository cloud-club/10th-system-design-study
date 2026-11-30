package study.traffic.service;

/** An expected store operation failure that can be reported to its caller. */
public final class StoreException extends RuntimeException {
    public enum Reason { BAD_REQUEST, NOT_FOUND, CONFLICT }

    private final Reason reason;

    private StoreException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public static StoreException badRequest(String message) {
        return new StoreException(Reason.BAD_REQUEST, message);
    }

    public static StoreException notFound(String message) {
        return new StoreException(Reason.NOT_FOUND, message);
    }

    public static StoreException conflict(String message) {
        return new StoreException(Reason.CONFLICT, message);
    }
}
