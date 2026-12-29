package com.mentality.tacticalflow.tactical;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TacticalReservationsTest {
    @Test void exactTargetOccupancyAndStableCommitment() {
        var cache=new TacticalReservations<String,Integer,Object>(2,4,40);
        var a=cache.observe("p",1,1);
        var b=cache.observe("p",2,1);
        var c=cache.observe("q",3,1);
        cache.accept(a,0,new Object(),1);
        assertEquals(1,cache.occupancy(b)[0]);
        assertEquals(0,cache.occupancy(a)[0]); // exclude own slot
        assertEquals(0,cache.occupancy(c)[0]);
        long commitment=a.commitUntil;
        cache.accept(a,0,new Object(),10);
        assertEquals(commitment,a.commitUntil); // no renewal on every path request
        cache.accept(a,1,new Object(),11);
        assertEquals(0,cache.occupancy(b)[0]);
        assertEquals(1,cache.occupancy(b)[1]);
        assertEquals(11+TacticalDecision.COMMIT_TICKS,a.commitUntil);
        cache.release(a);
        assertEquals(0,cache.occupancy(b)[1]);
        assertEquals(0,cache.assignedCount());
    }
    @Test void capacityTargetChangeCooldownAndExpiryStayBounded() {
        var cache=new TacticalReservations<String,Integer,Object>(2,3,40);
        var a=cache.observe("p",1,1);
        var b=cache.observe("q",2,1);
        assertNull(cache.observe("r",3,1));
        var c=cache.observe("q",3,2);
        assertNull(cache.observe("q",4,2));
        cache.accept(a,2,new Object(),2);
        var moved=cache.observe("q",1,3);
        assertNotSame(a,moved);
        assertEquals(1,cache.groupCount());
        assertEquals(0,cache.assignedCount());
        cache.accept(b,4,new Object(),3);
        cache.fail(b,4,4,20);
        assertEquals(24,b.cooldownUntil);
        assertEquals(0,cache.occupancy(c)[4]);
        assertEquals(0,b.allowedMask(24)&(1<<4));
        assertEquals(TacticalDecision.ALL_SECTORS,b.allowedMask(44));
        cache.prune(41,key->true);
        assertEquals(3,cache.actorCount());
        cache.prune(44,key->true);
        assertEquals(0,cache.actorCount());
        assertEquals(0,cache.groupCount());
        var d=cache.observe("p",7,45);
        cache.accept(d,0,new Object(),45);
        cache.prune(46,key->false);
        assertEquals(0,cache.actorCount());
        assertEquals(0,cache.assignedCount());
    }

    @Test void vacatingAndReleasingNeverLeaveGhostOccupancyOrRenewSameCommitment() {
        var cache=new TacticalReservations<String,Integer,Object>(1,2,40);
        var a=cache.observe("p",1,1);
        var b=cache.observe("p",2,1);
        Object original=new Object();
        cache.accept(a,2,original,1);
        long deadline=a.commitUntil;
        cache.vacate(a);
        assertEquals(0,cache.assignedCount());
        assertEquals(0,cache.occupancy(b)[2]);
        assertEquals(TacticalDecision.DIRECT,a.sector);
        assertEquals(2,a.preferredSector);
        assertSame(original,a.token); // path/progress may still be observed
        assertEquals(deadline,a.commitUntil);
        cache.vacate(a); // idempotent
        assertEquals(0,cache.assignedCount());
        cache.release(a);
        assertNull(a.token);
        assertEquals(2,a.preferredSector);
        cache.accept(a,2,new Object(),8);
        assertEquals(1,cache.assignedCount());
        assertEquals(deadline,a.commitUntil);
        cache.release(a);
        cache.accept(a,2,new Object(),25);
        assertEquals(deadline,a.commitUntil); // expired deadline doesn't silently restart
        cache.accept(a,6,new Object(),26);
        assertEquals(26+TacticalDecision.COMMIT_TICKS,a.commitUntil);
        assertEquals(6,a.preferredSector);
        assertEquals(1,cache.occupancy(b)[6]);
        cache.remove(1);
        assertEquals(0,cache.assignedCount());
        assertEquals(0,cache.occupancy(b)[6]);
    }

    @Test void independentFailureMasksExpireEvenAfterAcceptingAnotherSector() {
        var cache=new TacticalReservations<String,Integer,Object>(1,2,60);
        var a=cache.observe("p",1,1);
        cache.accept(a,2,new Object(),1);
        cache.fail(a,2,2,5);
        assertEquals(TacticalDecision.DIRECT,a.preferredSector);
        assertEquals(0,cache.assignedCount());
        assertEquals(7,a.cooldownUntil);
        // Try another sector after the ordinary cooldown; the first remains blocked.
        cache.accept(a,6,new Object(),7);
        cache.fail(a,6,9,5);
        cache.accept(a,0,new Object(),14);
        assertEquals(1,cache.assignedCount());
        assertEquals(0,a.allowedMask(14)&(1<<2));
        assertEquals(0,a.allowedMask(14)&(1<<6));
        assertNotEquals(0,a.allowedMask(27)&(1<<2));
        assertEquals(0,a.allowedMask(27)&(1<<6));
        assertEquals(TacticalDecision.ALL_SECTORS,a.allowedMask(34));
        // Invalid caller input is rejected before touching the occupied reservation.
        assertThrows(NullPointerException.class,()->cache.accept(a,3,null,15));
        assertThrows(IllegalArgumentException.class,()->cache.fail(a,9,15,20));
        assertEquals(0,a.sector);
        assertEquals(1,cache.assignedCount());
    }
    @Test void measuredNearPositionsReplaceOnlyTheirOwnPredictedReservations() {
        var cache=new TacticalReservations<String,Integer,Object>(2,8,40);
        var self=cache.observe("p",1,1);
        var present=cache.observe("p",2,1);
        var approaching=cache.observe("p",3,1);
        var otherTarget=cache.observe("q",5,1);
        cache.accept(self,1,new Object(),1);
        cache.accept(present,2,new Object(),1);
        cache.accept(approaching,3,new Object(),1);
        cache.accept(otherTarget,2,new Object(),1);
        var measured=java.util.List.of(
                new CrowdMemory.ActorPoint<>(2,new CrowdPolicy.Point(.5,-2.5)),
                new CrowdMemory.ActorPoint<>(4,new CrowdPolicy.Point(3.5,.5)), // direct pressure, no reservation
                new CrowdMemory.ActorPoint<>(5,new CrowdPolicy.Point(.5,-2.5)), // stale old different-target reservation
                new CrowdMemory.ActorPoint<>(2,new CrowdPolicy.Point(.5,-2.5)), // duplicate suppressed
                new CrowdMemory.ActorPoint<>(1,new CrowdPolicy.Point(.5,3.5))); // self excluded
        var loads=cache.loads(self,measured,.5,.5);
        assertEquals(0,loads.predictedOnly()[2]);
        assertEquals(1,loads.predictedOnly()[3]);
        assertEquals(1,loads.actual()[0]);
        assertEquals(2,loads.actual()[6]);
        assertEquals(0,loads.combined()[1]);
        assertEquals(0,loads.combined()[2]);
        assertEquals(1,loads.combined()[3]);
        assertEquals(2,loads.combined()[6]);
        assertEquals(4,cache.assignedCount()); // estimates never change actual reservation state
        loads.combined()[3]=123;
        assertEquals(1,cache.occupancy(self)[3]);
    }

    @Test void offHooksNeedNoMinecraftState() {
        assertFalse(TacticalRouter.isEnabled(null));
        assertFalse(TacticalRouter.speculative());
        assertNull(TacticalRouter.enter(null,null,null,null));
        assertNull(TacticalRouter.tryAlternative(null,null,null,null,35,0,1,560));
        assertDoesNotThrow(()->TacticalRouter.tick(null));
        assertDoesNotThrow(()->TacticalRouter.exit(null,false));
        assertDoesNotThrow(()->TacticalRouter.observeGoalTick(null));
    }
}
