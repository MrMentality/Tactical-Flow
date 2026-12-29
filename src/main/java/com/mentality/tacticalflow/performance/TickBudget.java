package com.mentality.tacticalflow.performance;

/** A hard operation count; no claim that every operation costs the same wall time. */
final class TickBudget {
    private final int limit;
    private int remaining;
    TickBudget(int limit) {
        if (limit < 1) throw new IllegalArgumentException("Budget must be positive");
        this.limit = limit;
    }
    void reset() { remaining = limit; }
    int remaining() { return remaining; }
    boolean take(int units) {
        if (units < 1) throw new IllegalArgumentException("Units must be positive");
        if (units > remaining) return false;
        remaining -= units;
        return true;
    }
}
