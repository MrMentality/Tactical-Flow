package com.mentality.tacticalflow.performance;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.BiPredicate;

/**
 * Small, server-thread-owned cache. Admit by target identity and compatible region; a second
 * distinct requester establishes demand before any terrain work. No eviction storm on misses.
 * All ages are server tick numbers, independent of world time or wall clock.
 */
final class TargetCache<K, A, V> {
    enum Phase { OBSERVING, BUILDING, READY, FAILED }
    static final class Slot<A, V> {
        final A anchor;
        A latest;
        final int firstRequester;
        long lastSeen, since;
        boolean demand;
        Phase phase = Phase.OBSERVING;
        V value;
        Slot(A anchor, int requester, long tick) {
            this.anchor = anchor;
            latest = anchor;
            firstRequester = requester;
            lastSeen = since = tick;
        }
        boolean recentlyRequested(A exactGoal, long now, long freshness) {
            return latest.equals(exactGoal) && now - lastSeen <= freshness;
        }
    }
    private final LinkedHashMap<K, Slot<A, V>> slots = new LinkedHashMap<>();
    private final int cap, jobs;
    private final long idleTtl, buildTtl, readyTtl, failureTtl;
    TargetCache(int cap, int jobs, long idleTtl, long buildTtl, long readyTtl, long failureTtl) {
        if (cap <= 0 || jobs <= 0 || jobs > cap || idleTtl <= 0 || buildTtl <= 0 || readyTtl <= 0 || failureTtl <= 0)
            throw new IllegalArgumentException("Invalid cache limits");
        this.cap = cap; this.jobs = jobs;
        this.idleTtl = idleTtl; this.buildTtl = buildTtl; this.readyTtl = readyTtl; this.failureTtl = failureTtl;
    }
    Slot<A,V> observe(K key, A anchor, int requester, long tick) {
        return observeRegion(key, anchor, requester, tick, Objects::equals);
    }
    Slot<A,V> observeRegion(K key, A anchor, int requester, long tick, BiPredicate<A,A> compatible) {
        Objects.requireNonNull(key); Objects.requireNonNull(anchor); Objects.requireNonNull(compatible);
        Slot<A,V> slot = slots.get(key);
        if (slot != null && (!compatible.test(slot.anchor,anchor) || expired(slot, tick))) {
            slots.remove(key); slot = null;
        }
        if (slot == null) {
            if (slots.size() == cap) return null;
            slot = new Slot<>(anchor, requester, tick);
            slots.put(key, slot);
        }
        slot.lastSeen = tick;
        slot.latest = anchor;
        if (slot.firstRequester != requester) slot.demand = true;
        return slot;
    }
    boolean start(Slot<A,V> slot, V value, long tick) {
        if (!slot.demand || slot.phase != Phase.OBSERVING || building() >= jobs) return false;
        slot.phase = Phase.BUILDING; slot.since = tick; slot.value = Objects.requireNonNull(value);
        return true;
    }
    void complete(Slot<A,V> slot, long tick) {
        if (slot.phase != Phase.BUILDING) throw new IllegalStateException("Not a build");
        slot.since = tick; slot.phase = Phase.READY;
    }
    void fail(Slot<A,V> slot, long tick) {
        slot.since = tick; slot.phase = Phase.FAILED; slot.value = null;
    }
    int building() {
        int count = 0;
        for (Slot<A,V> s : slots.values()) if (s.phase == Phase.BUILDING) count++;
        return count;
    }
    int size() { return slots.size(); }
    int ready() {
        int count = 0;
        for (Slot<A,V> s : slots.values()) if (s.phase == Phase.READY) count++;
        return count;
    }
    List<K> keys() { return new ArrayList<>(slots.keySet()); }
    Slot<A,V> get(K key) { return slots.get(key); }
    void prune(long tick, Predicate<K> stillValid) {
        Iterator<K> it = slots.keySet().iterator();
        while (it.hasNext()) {
            K key = it.next();
            if (expired(slots.get(key), tick) || !stillValid.test(key)) it.remove();
        }
    }
    private boolean expired(Slot<A,V> slot, long tick) {
        return tick - slot.lastSeen >= idleTtl || tick - slot.since >= switch (slot.phase) {
            case OBSERVING -> idleTtl;
            case BUILDING -> buildTtl;
            case READY -> readyTtl;
            case FAILED -> failureTtl;
        };
    }
}
