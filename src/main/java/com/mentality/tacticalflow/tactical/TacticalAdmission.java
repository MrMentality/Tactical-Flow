package com.mentality.tacticalflow.tactical;

import java.util.HashMap;
import java.util.Map;

/**
 * Bounded advisory fairness only at naturally occurring requests. On one tick out of four,
 * if recent actors were denied by budget, leave the first planning opportunity for a returning
 * denied actor rather than repeatedly serving only earlier actors. No new request is scheduled.
 */
final class TacticalAdmission<A> {
    private final Map<A,Long> denied=new HashMap<>();
    private final int cap;
    private final long ttl;
    private long tick;
    private boolean reserved, served;
    TacticalAdmission(int cap,long ttl) {
        if(cap<1 || ttl<1) throw new IllegalArgumentException("Invalid limits");
        this.cap=cap; this.ttl=ttl;
    }
    void beginTick(long now) {
        tick=now;
        denied.entrySet().removeIf(e->now-e.getValue()>=ttl);
        reserved=(now&3)==0 && !denied.isEmpty();
        served=false;
    }
    boolean allow(A actor) {
        Long previous=denied.get(actor);
        boolean returning=previous!=null && previous<tick;
        if(reserved && !served && !returning) return false;
        if(returning) served=true;
        return true;
    }
    void finish(A actor,boolean budgetDenied) {
        if(!budgetDenied) denied.remove(actor);
        else if(denied.size()<cap) denied.putIfAbsent(actor,tick);
    }
    int size() {return denied.size();}
}
