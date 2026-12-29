package com.mentality.tacticalflow.performance;

import java.util.Objects;
import java.util.function.Predicate;

/** Exactly one field generation belongs to this immutable region. Never return it for another goal. */
final class ExactGoalField<A,V> {
    private A goal;
    private V field;
    private boolean generated;

    record Change(boolean obsolete, boolean reused) {}
    boolean matches(A current) { return current != null && current.equals(goal); }
    V forGoal(A current) { return matches(current) ? field : null; }

    /**
     * Installing null records an unsupported exact root: it cannot be retried on each
     * request while the same region and goal survive. A later exact root is independent.
     */
    Change replace(A current, V next, Predicate<V> isComplete) {
        Objects.requireNonNull(current);
        if (matches(current)) throw new IllegalStateException("Root already resolved");
        boolean obsolete = field != null && !isComplete.test(field);
        boolean reused = next != null && generated;
        goal = current;
        field = next;
        if (next != null) generated = true;
        return new Change(obsolete, reused);
    }
    boolean hasUnfinished(Predicate<V> isComplete) { return field != null && !isComplete.test(field); }
    /** Failed computation: retain exact unsupported root to prevent retry loops. */
    void fail() { field = null; }
}
