package dev.freshslot.stub;

/** Maps to the API's uniform error envelope: {"error": {"code", "message"}}. */
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ApiException validation(String message) {
        return new ApiException(400, "VALIDATION_ERROR", message);
    }

    public static ApiException slotNotFound(String slotId) {
        return new ApiException(404, "SLOT_NOT_FOUND", "No such slot: " + slotId);
    }

    public static ApiException reservationNotFound(String id) {
        return new ApiException(404, "RESERVATION_NOT_FOUND", "No such reservation: " + id);
    }

    public static ApiException blackout(String slotId) {
        return new ApiException(422, "BLACKOUT_DATE", "Slot falls on a blackout date: " + slotId);
    }

    public static ApiException horizonExceeded(CustomerTier tier, int horizonDays) {
        return new ApiException(422, "HORIZON_EXCEEDED",
                tier + " customers may book at most " + horizonDays + " days ahead");
    }

    public static ApiException cutoffPassed(String slotId) {
        return new ApiException(422, "CUTOFF_PASSED", "Booking cutoff has passed for slot: " + slotId);
    }

    public static ApiException slotFull(String slotId) {
        return new ApiException(409, "SLOT_FULL", "Slot is at capacity: " + slotId);
    }

    public static ApiException reservationCancelled(String id) {
        return new ApiException(409, "RESERVATION_CANCELLED",
                "Reservation is cancelled and cannot be rescheduled: " + id);
    }
}
