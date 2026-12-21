package com.mfs.wallet.domain.enums;

public enum SanctionTier {
    NONE(0),
    LIMIT_REDUCED(1),
    COOLDOWN(2),
    FROZEN(3);

    private final int severity;

    SanctionTier(int severity) {
        this.severity = severity;
    }

    public int severity() {
        return severity;
    }

    public boolean isMoreSevereThan(SanctionTier other) {
        return this.severity > other.severity;
    }
}
