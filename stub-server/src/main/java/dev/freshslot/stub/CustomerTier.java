package dev.freshslot.stub;

public enum CustomerTier {
    STANDARD,
    PREMIUM;

    public static CustomerTier parse(String raw) {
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
