package dev.freshslot.stub;

public enum ServiceType {
    DELIVERY,
    PICKUP;

    public static ServiceType parse(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return valueOf(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
