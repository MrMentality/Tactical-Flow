package com.mentality.tacticalflow.tactical;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Bounded, server-thread observation memory. Samples come only from existing melee goal callbacks;
 * no world/collection query or retained actor entity references. A request sees the previous completed tick
 * frame, never a partial frame depending on the order of this tick's actors.
 */
final class CrowdMemory<K,A> {
    // The previous frame is bounded by the global actor cap; only the relevant
    // close-geometry samples are capped at 64. Far pursuers don't make a local
    // crowd sample unusable just because their target has a large horde.
    static final int MAX_PER_TARGET=64, MAX_HISTORY=8, FRESH_TICKS=2, STALE_TICKS=8;
    static final double RELEVANT_RADIUS=7.5;
    static final double MAX_TARGET_DRIFT=0.75, MAX_STALLED_DISPLACEMENT=0.25, MAX_STALLED_PROGRESS=0.20;
    private record Sample(long tick,double x,double y,double z,double tx,double ty,double tz) {}
    private record ActorSample<A>(A actor,Sample sample) {}
    private record Frame<A>(List<ActorSample<A>> actors) {}
    private static final class Track<K> {
        final K key;
        final ArrayDeque<Sample> history=new ArrayDeque<>(MAX_HISTORY);
        Track(K key){this.key=key;}
    }
    record Observation(boolean recorded,boolean truncated) {}
    record ActorPoint<A>(A actor,CrowdPolicy.Point point) {}
    record View<A>(List<CrowdPolicy.Point> points,List<ActorPoint<A>> occupancyPoints,int inspected,
                   boolean truncated,boolean occupancyComplete,boolean stalled) {}
    private final Map<A,Track<K>> tracks=new HashMap<>();
    private final Map<K,Integer> groups=new HashMap<>();
    private final Map<K,Frame<A>> frames=new HashMap<>();
    private final int maxActors,maxTargets;
    private long tick;
    private boolean capacityOverflow,frameOverflow;

    CrowdMemory(int maxTargets,int maxActors) {
        if(maxTargets<1||maxActors<1)throw new IllegalArgumentException("Invalid limits");
        this.maxTargets=maxTargets;this.maxActors=maxActors;
    }
    private static boolean finite(double... a) {for(double v:a)if(!Double.isFinite(v))return false;return true;}
    Observation observe(K key,A actor,double x,double y,double z,double tx,double ty,double tz) {
        Objects.requireNonNull(key);Objects.requireNonNull(actor);
        if(!finite(x,y,z,tx,ty,tz))return new Observation(false,false);
        Track<K> t=tracks.get(actor);
        if(t!=null&&!t.key.equals(key)){remove(actor);t=null;}
        if(t==null) {
            if(tracks.size()>=maxActors||(!groups.containsKey(key)&&groups.size()>=maxTargets)) {
                capacityOverflow=true;return new Observation(false,true);
            }
            t=new Track<>(key);tracks.put(actor,t);groups.merge(key,1,Integer::sum);
        }
        var previous=t.history.peekLast();
        if(previous!=null&&previous.tick==tick)t.history.removeLast();
        while(t.history.size()>=MAX_HISTORY)t.history.removeFirst();
        t.history.addLast(new Sample(tick,x,y,z,tx,ty,tz));
        return new Observation(true,false);
    }
    void remove(A actor){Track<K> t=tracks.remove(actor);if(t!=null)drop(t);}
    private void drop(Track<K> t){groups.computeIfPresent(t.key,(k,n)->n==1?null:n-1);}

    /** Build the immutable previous-frame view once. Target validity read once per group. */
    void markTruncated(){capacityOverflow=true;}
    void beginTick(long now,Predicate<K> validTarget) {
        tick=now;frames.clear();
        frameOverflow=capacityOverflow;capacityOverflow=false;
        Map<K,Boolean> valid=new HashMap<>(maxTargets);
        Map<K,ArrayList<ActorSample<A>>> collected=new HashMap<>(maxTargets);
        Iterator<Map.Entry<A,Track<K>>> it=tracks.entrySet().iterator();
        while(it.hasNext()) {
            var item=it.next();Track<K> t=item.getValue();Sample last=t.history.peekLast();
            if(last==null||now-last.tick>STALE_TICKS||!valid.computeIfAbsent(t.key,validTarget::test)) {
                it.remove();drop(t);continue;
            }
            if(now-last.tick<1||now-last.tick>FRESH_TICKS)continue;
            // All fresh tracks are already constrained by maxActors across frames.
            // Retaining the complete group avoids hash-iteration-dependent omission.
            var list=collected.computeIfAbsent(t.key,k->new ArrayList<>(MAX_PER_TARGET));
            list.add(new ActorSample<>(item.getKey(),last));
        }
        for(var item:collected.entrySet())frames.put(item.getKey(),new Frame<>(List.copyOf(item.getValue())));
    }
    View<A> view(K key,A actor,double x,double y,double z,double tx,double ty,double tz) {
        Frame<A> frame=frames.get(key);
        if(frame==null||!finite(x,y,z,tx,ty,tz))return new View<>(List.of(),List.of(),0,frameOverflow,false,false);
        var points=new ArrayList<CrowdPolicy.Point>(Math.min(MAX_PER_TARGET,frame.actors.size()));
        var measured=new ArrayList<ActorPoint<A>>(frame.actors.size());
        boolean incomplete=frameOverflow,detailOverflow=false;
        for(var item:frame.actors) {
            Sample a=item.sample;
            if(item.actor.equals(actor)||Math.abs(a.y-y)>0.1)continue;
            if(!stableTarget(a,tx,ty,tz)){
                // A moved target makes a previous frame unsuitable as positive
                // evidence of available space. Do not silently interpret it as empty.
                incomplete=true;
                continue;
            }
            double distance=Math.hypot(a.x-tx,a.z-tz);
            if(distance>RELEVANT_RADIUS)continue;
            var point=new CrowdPolicy.Point(a.x,a.z);
            if(CrowdPolicy.occupiedSector(point,tx,tz)>=0)measured.add(new ActorPoint<>(item.actor,point));
            if(points.size()==MAX_PER_TARGET)detailOverflow=true;
            else points.add(point);
        }
        // Local-detail overflow is independent of observed occupancy: the complete
        // previous frame still supports aggregate soft loads, but not a collision-
        // evidence close bypass using a partial list of nearby bodies.
        return new View<>(List.copyOf(points),List.copyOf(measured),frame.actors.size(),
                incomplete||detailOverflow,!incomplete,stalled(key,actor,x,y,z,tx,ty,tz));
    }
    private boolean stalled(K key,A actor,double x,double y,double z,double tx,double ty,double tz) {
        Track<K> track=tracks.get(actor);
        if(track==null||!track.key.equals(key))return false;
        int prior=0;Sample anchor=null;
        for(Sample sample:track.history) {
            long age=tick-sample.tick;
            if(age<1||age>STALE_TICKS||Math.abs(sample.y-y)>0.1||!stableTarget(sample,tx,ty,tz))continue;
            prior++;
            if(anchor==null&&age>=3)anchor=sample;
        }
        if(prior<3||anchor==null)return false;
        // Reject even if endpoints happen to be close when a recorded intermediate sample
        // moved significantly; no velocity guess, measured displacement across callbacks.
        for(Sample sample:track.history)
            if(sample.tick>=anchor.tick&&sample.tick<tick&&
                Math.hypot(sample.x-anchor.x,sample.z-anchor.z)>MAX_STALLED_DISPLACEMENT)return false;
        double moved=Math.hypot(x-anchor.x,z-anchor.z);
        double progress=Math.hypot(anchor.x-anchor.tx,anchor.z-anchor.tz)-Math.hypot(x-tx,z-tz);
        return moved<=MAX_STALLED_DISPLACEMENT&&progress<=MAX_STALLED_PROGRESS;
    }
    private static boolean stableTarget(Sample s,double x,double y,double z) {
        return Math.abs(s.ty-y)<=0.1&&Math.hypot(s.tx-x,s.tz-z)<=MAX_TARGET_DRIFT;
    }
    int size(){return tracks.size();}
    int targets(){return groups.size();}
}
