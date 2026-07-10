package dev.freshslot.stub;

import java.time.Instant;

/** Mutable in-memory reservation record. Guarded by FreshSlotService's lock. */
public class Reservation {

    public final String reservationId;
    public final String customerId;
    public final CustomerTier customerTier;
    public final Instant createdAt;

    public String slotId;
    public String status;            // CONFIRMED | CANCELLED
    public String rescheduledFrom;   // previous slotId, or null
    public Instant updatedAt;

    public Reservation(String reservationId, String slotId, String customerId,
                       CustomerTier customerTier, Instant createdAt) {
        this.reservationId = reservationId;
        this.slotId = slotId;
        this.customerId = customerId;
        this.customerTier = customerTier;
        this.createdAt = createdAt;
        this.status = "CONFIRMED";
        this.updatedAt = createdAt;
    }
}
