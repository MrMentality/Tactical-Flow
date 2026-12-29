package com.mentality.tacticalflow.tactical;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.BiConsumer;

/** Strictly bounded per-target sector counts, no entity/world scanning or persisted identifiers. */
final class TacticalReservations<K,A,V> {
    private static final class Group {
        final int[] counts = new int[TacticalDecision.SECTORS];
        int members;
    }
    static final class Entry<K,V> {
        final K key;
        final Group group;
        // Active reservation contributes to group occupancy. A separate remembered
        // preference survives a transient path release but does not reserve anything.
        int sector = TacticalDecision.DIRECT, preferredSector = TacticalDecision.DIRECT;
        final long[] blockedUntil = new long[TacticalDecision.SECTORS];
        long commitUntil, lastSeen, cooldownUntil;
        V token;
        Entry(K key,Group group,long now) { this.key=key; this.group=group; lastSeen=now; }
        int allowedMask(long now) {
            int allowed=TacticalDecision.ALL_SECTORS;
            for(int i=0;i<blockedUntil.length;i++) if(now<blockedUntil[i]) allowed &= ~(1<<i);
            return allowed;
        }
    }
    private final Map<K,Group> groups = new HashMap<>();
    private final Map<A,Entry<K,V>> actors = new HashMap<>();
    private final int maxGroups, maxActors;
    private final long ttl;
    TacticalReservations(int maxGroups,int maxActors,long ttl) {
        if (maxGroups < 1 || maxActors < 1 || ttl < 1) throw new IllegalArgumentException("Invalid limits");
        this.maxGroups=maxGroups; this.maxActors=maxActors; this.ttl=ttl;
    }
    Entry<K,V> get(A actor) { return actors.get(actor); }
    Entry<K,V> observe(K target,A actor,long now) {
        Objects.requireNonNull(target); Objects.requireNonNull(actor);
        Entry<K,V> e=actors.get(actor);
        if(e!=null && (!e.key.equals(target) || now-e.lastSeen>=ttl)) { remove(actor); e=null; }
        if(e==null) {
            if(actors.size()>=maxActors) return null;
            Group g=groups.get(target);
            if(g==null) {
                if(groups.size()>=maxGroups) return null;
                groups.put(target,g=new Group());
            }
            e=new Entry<>(target,g,now);
            actors.put(actor,e); g.members++;
        }
        e.lastSeen=now;
        return e;
    }
    int[] occupancy(Entry<K,V> e) {
        int[] counts=e.group.counts.clone();
        if(e.sector>=0) counts[e.sector]--;
        return counts;
    }
    /**
     * Actual observed neighbors near the target replace their own predicted sector
     * reservation, not the reservations of other approaching actors. This is a soft
     * load union, not a path/collision assertion. Direct-pressure actors are included
     * when physically present. Call only with a complete measured view.
     */
    record Loads(int[] predictedOnly,int[] actual,int[] combined) {}

    Loads loads(Entry<K,V> e,List<CrowdMemory.ActorPoint<A>> measured,double playerX,double playerZ) {
        int[] predicted=occupancy(e),actual=new int[TacticalDecision.SECTORS];
        if(measured==null||measured.size()>maxActors||!Double.isFinite(playerX)||!Double.isFinite(playerZ))
            return new Loads(predicted,actual,predicted.clone());
        var seen=new HashSet<A>(measured.size()*2);
        for(var sample:measured){
            if(sample==null||sample.actor()==null||!seen.add(sample.actor()))continue;
            int sector=CrowdPolicy.occupiedSector(sample.point(),playerX,playerZ);
            if(sector<0)continue;
            Entry<K,V> present=actors.get(sample.actor());
            if(present==e)continue; // own slot already excluded
            if(present!=null&&present.group==e.group&&present.sector>=0)
                predicted[present.sector]=Math.max(0,predicted[present.sector]-1);
            actual[sector]++;
        }
        int[] combined=new int[TacticalDecision.SECTORS];
        for(int i=0;i<combined.length;i++)combined[i]=predicted[i]+actual[i];
        return new Loads(predicted,actual,combined);
    }

    void accept(Entry<K,V> e,int sector,V token,long now) {
        if (sector < 0 || sector >= TacticalDecision.SECTORS) throw new IllegalArgumentException("Invalid sector");
        Objects.requireNonNull(token);
        if(e.sector!=sector) {
            release(e);
            e.group.counts[sector]++;
            e.sector=sector;
        }
        // A release/reacquire of the same preferred sector does not restart the hold.
        if(e.preferredSector!=sector) {
            e.preferredSector=sector;
            e.commitUntil=addTicks(now,TacticalDecision.COMMIT_TICKS);
        }
        e.token=token;
        e.lastSeen=now;
        e.blockedUntil[sector]=0;
        e.cooldownUntil=0;
    }
    /** The mob already reached/passed its reserved approach; retain progress token only. */
    void vacate(Entry<K,V> e) {
        if(e.sector>=0) e.group.counts[e.sector]--;
        e.sector=TacticalDecision.DIRECT;
    }
    void release(Entry<K,V> e) {
        vacate(e);
        e.token=null;
        // The short intent is not an occupancy reservation. It cannot stop Vanilla
        // movement or keep an unsafe sector eligible, and is removed with this record.
    }
    void fail(Entry<K,V> e,int sector,long now,long cooldown) {
        if(cooldown<0 || sector<TacticalDecision.DIRECT || sector>=TacticalDecision.SECTORS)
            throw new IllegalArgumentException("Invalid failure sector or cooldown");
        release(e);
        e.cooldownUntil=addTicks(now,cooldown);
        if(sector>=0 && sector<TacticalDecision.SECTORS) {
            // Independent bounded masks keep different recently failed sectors from
            // immediately alternating when a new route was accepted in between.
            e.blockedUntil[sector]=addTicks(e.cooldownUntil,TacticalDecision.COMMIT_TICKS);
        }
        if(sector<0 || sector==e.preferredSector) {
            e.preferredSector=TacticalDecision.DIRECT;
            e.commitUntil=0;
        }
        e.lastSeen=now;
    }
    private static long addTicks(long now,long ticks) {
        return now>Long.MAX_VALUE-ticks ? Long.MAX_VALUE : now+ticks;
    }
    void remove(A actor) {
        Entry<K,V> e=actors.remove(actor);
        if(e!=null) drop(e);
    }
    private void drop(Entry<K,V> e) {
        release(e);
        if(--e.group.members==0) groups.remove(e.key);
    }
    void prune(long now,Predicate<K> validTarget) {
        prune(now,validTarget,(entry,expired)->{});
    }
    void prune(long now,Predicate<K> validTarget,BiConsumer<Entry<K,V>,Boolean> retired) {
        Map<K,Boolean> valid=new HashMap<>(maxGroups);
        Iterator<Entry<K,V>> it=actors.values().iterator();
        while(it.hasNext()) {
            Entry<K,V> e=it.next();
            boolean expired=now-e.lastSeen>=ttl;
            if(expired || !valid.computeIfAbsent(e.key,validTarget::test)) {retired.accept(e,expired);it.remove();drop(e);}
        }
    }
    int actorCount() {return actors.size();}
    int groupCount() {return groups.size();}
    int assignedCount() {
        int sum=0;
        for(var group:groups.values()) for(int count:group.counts) sum+=count;
        return sum;
    }
}
