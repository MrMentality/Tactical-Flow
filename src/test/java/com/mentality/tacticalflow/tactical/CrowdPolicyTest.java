package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.mentality.tacticalflow.tactical.CrowdPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

final class CrowdPolicyTest {
    private static final double REACH_SQ=2.04;
    private static final int ALL=TacticalDecision.ALL_SECTORS,DIRECT=TacticalDecision.DIRECT;
    private static final double PLAYER=.5;
    private static Point pt(double x,double z){return new Point(x,z);}
    private static Cell at(int x,int z){return new Cell(x,64,z);}
    private static Assessment from(double actorX,double actorZ,List<Point> others){
        return assess(actorX,actorZ,PLAYER,PLAYER,
                Math.pow(actorX-PLAYER,2)+Math.pow(actorZ-PLAYER,2),REACH_SQ,others);
    }
    private static int choose(int id,double actorX,double actorZ,Assessment crowd,int allowed,int previous){
        return TacticalDecision.chooseCrowded(id,actorX,actorZ,PLAYER,PLAYER,0,-1,true,
                new int[8],allowed,previous,20,1,crowd);
    }

    @Test void onlyActualOutsideMeleeCloseFollowerWithForwardAllyEnters() {
        var blocked=from(.5,-1.7,List.of(pt(.5,-.5)));
        assertTrue(blocked.eligible());
        assertEquals(1,blocked.forwardBlockers());
        // Ordinary front actor already able to attack remains Vanilla even with a blocker.
        assertFalse(assess(.5,-1.7,PLAYER,PLAYER,REACH_SQ,REACH_SQ,List.of(pt(.5,-.5))).eligible());
        assertFalse(from(.5,-.65,List.of(pt(.5,-.1))).eligible());
        assertFalse(from(.5,-1.7,List.of()).eligible());
        // Teammate merely beside/behind, far away or beyond the target is no proof.
        for(Point ally:List.of(pt(1.6,-1.0),pt(.5,-2.0),pt(.5,.4),pt(.5,1.3)))
            assertFalse(from(.5,-1.7,List.of(ally)).eligible(),ally.toString());
        assertFalse(from(.5,-8,List.of(pt(.5,-7))).eligible());
        assertFalse(assess(.5,-1.7,PLAYER,PLAYER,Double.NaN,REACH_SQ,List.of(pt(.5,-.5))).eligible());
        assertFalse(assess(.5,-1.7,PLAYER,PLAYER,3,Double.POSITIVE_INFINITY,List.of(pt(.5,-.5))).eligible());
    }

    @Test void actualCrowdLoadsChooseFreeMirrorFlanksEvenForBlockedPressureActor() {
        assertTrue(TacticalDecision.keepsDirectPressure(0));
        var rightBusy=from(.5,-1.7,List.of(pt(.5,-.5),pt(2.5,.5),pt(2.5,-1.5)));
        var leftBusy=from(.5,-1.7,List.of(pt(.5,-.5),pt(-1.5,.5),pt(-1.5,-1.5)));
        assertTrue(rightBusy.eligible());assertTrue(leftBusy.eligible());
        assertTrue(rightBusy.arrivalLoads()[0]>0);assertTrue(leftBusy.arrivalLoads()[4]>0);
        // Existing commitment to an occupied arrival cannot override the free side.
        int pick=choose(0,.5,-1.7,rightBusy,ALL,0);
        int mirrored=choose(0,.5,-1.7,leftBusy,ALL,4);
        assertTrue(pick>=0 && offsetX(pick)<0,"free left");
        assertTrue(mirrored>=0 && offsetX(mirrored)>0,"free right");
        assertEquals(DIRECT,choose(0,.5,-1.7,rightBusy,1<<0,DIRECT));
        assertEquals(DIRECT,choose(0,.5,-1.7,leftBusy,1<<4,DIRECT));
        // No real blocker = no bypass for a pressure cohort or any other mob.
        var ordinary=from(.5,-1.7,List.of());
        assertEquals(DIRECT,choose(0,.5,-1.7,ordinary,ALL,DIRECT));
        assertEquals(DIRECT,choose(3,.5,-1.7,ordinary,ALL,DIRECT));
    }

    @Test void unknownAndOversizedSnapshotsDoNotPretendToKnowFreeSectors() {
        var raw=new ArrayList<Point>();raw.add(pt(.5,-.5));
        var valid=from(.5,-1.7,raw);
        assertTrue(valid.eligible());assertEquals(1,valid.observations());
        raw.clear();
        valid.arrivalLoads()[0]=123;
        valid.sectorLoads()[0]=123;
        assertEquals(1,valid.observations());
        assertNotEquals(123,valid.arrivalLoads()[0]);
        assertNotEquals(123,valid.sectorLoads()[0]);
        assertFalse(from(.5,-1.7,Collections.nCopies(MAX_OBSERVATIONS+1,pt(.5,-.5))).eligible());
        assertFalse(from(.5,-1.7,List.of(pt(Double.NaN,0))).eligible());
        assertFalse(from(.5,-1.7,null).eligible());
        assertEquals(DIRECT,choose(3,.6,-1.7,valid,ALL,DIRECT)); // moved actor; stale frame
    }

    @Test void outwardEscapeAndCurvedLRouteAreAllowedButNoCrossingPlayerOrAlly() {
        var crowd=from(.5,-1.02,List.of(pt(.5,-0.05)));
        assertTrue(crowd.eligible()); // actual actor just outside reach, inside old 2 block gate
        assertTrue(crowd.clearance()>1.5);
        // Chord to rear crosses target. Outward movement from a fractional position is safe.
        assertFalse(avoidsOrEscapes(.5,-1.02,.5,2.5,PLAYER,PLAYER,crowd.clearance()));
        assertTrue(avoidsOrEscapes(.5,-1.02,.5,-1.5,PLAYER,PLAYER,crowd.clearance()));
        assertFalse(avoidsOrEscapes(.5,-1.02,1.5,-.5,PLAYER,PLAYER,crowd.clearance()));
        var detour=List.of(at(0,-2),at(0,-3),at(1,-3),at(2,-3),at(2,-2),at(2,-1),at(2,0),at(1,0),at(0,0));
        // For this actor z=-1.02 floor=-2; route must include exact start cell.
        assertFalse(clearRoute(crowd,List.of(at(0,-1),at(2,0),at(0,0)),1));
        assertTrue(clearRoute(crowd,detour,6));
        // Actual observed blocker in the lateral corridor prevents this route.
        var occupied=from(.5,-1.02,List.of(pt(.5,-0.05),pt(1.5,-2.5)));
        assertFalse(clearRoute(occupied,detour,6));
    }

    @Test void incompleteArrivalAndTailBeforeMeleeAreValidated() {
        var clear=from(.5,-1.7,List.of(pt(.5,-.5)));
        var route=List.of(at(0,-2),at(1,-2),at(2,-2),at(2,-1),at(2,0),at(1,0),at(0,0));
        assertTrue(clearRoute(clear,route,4));
        var blockedArrival=from(.5,-1.7,List.of(pt(.5,-.5),pt(2.5,.5)));
        assertFalse(clearRoute(blockedArrival,route,4));
        var blockedTail=from(.5,-1.7,List.of(pt(.5,-.5),pt(1.85,.5)));
        assertFalse(clearRoute(blockedTail,route,4)); // ally in approach before reach circle
        assertTrue(acceptableDetour(2,7));
        assertFalse(acceptableDetour(2,7.01));
        assertFalse(acceptableDetour(4.5,10.01));
    }
    @Test void actualSectorOccupancyIsIndependentOfQueryActorDistanceAndMirrorSymmetric() {
        assertEquals(0,occupiedSector(pt(3.5,.5),.5,.5));
        assertEquals(4,occupiedSector(pt(-2.5,.5),.5,.5));
        assertEquals(2,occupiedSector(pt(.5,3.5),.5,.5));
        assertEquals(6,occupiedSector(pt(.5,-2.5),.5,.5));
        assertEquals(DIRECT,occupiedSector(pt(.5,.5),.5,.5));
        assertEquals(DIRECT,occupiedSector(pt(8,.5),.5,.5));
        assertEquals(DIRECT,occupiedSector(pt(Double.NaN,.5),.5,.5));
    }

    @Test void safelyElevatedTargetUsesRealAttackGateAndLongerHorizontalTailValidation() {
        double dy=0.6038,actualDistanceSq=2.2*2.2+dy*dy;
        var positions=List.of(pt(.5,-.5),pt(1.5,1.23));
        var ground=from(.5,-1.7,positions);
        var elevated=assess(.5,-1.7,.5,.5,actualDistanceSq,REACH_SQ,dy,positions);
        assertTrue(ground.eligible());assertTrue(elevated.eligible());
        // Both reach the same arrival; the ally is just outside the grounded
        // contact prefix but obstructs the longer current low-air horizontal goal.
        var route=List.of(at(0,-2),at(1,-2),at(2,-2),at(2,-1),at(2,0),at(1,0),at(0,0));
        assertTrue(clearRoute(ground,route,4));
        assertFalse(clearRoute(elevated,route,4));
        assertFalse(assess(.5,-1.7,.5,.5,REACH_SQ,REACH_SQ,dy,positions).eligible());
        assertFalse(assess(.5,-1.7,.5,.5,actualDistanceSq,REACH_SQ,0.76,positions).eligible());
    }

    @Test void neighboringOccupiedSectorsInfluenceCloseChoiceWithoutInventingBlockedArrival() {
        var samples=List.of(pt(.5,-.5),pt(-2.5,-2.5),pt(-2.7,-2.5),
                pt(-2.5,3.5),pt(-2.7,3.5));
        var crowd=from(.5,-1.7,samples);
        assertTrue(crowd.eligible());
        // Both actual lateral arrival cells are open; only their neighboring
        // directional sectors differ in measured load.
        assertEquals(0,crowd.arrivalLoads()[0]);
        assertEquals(0,crowd.arrivalLoads()[4]);
        assertEquals(0,crowd.sectorLoads()[4]);
        assertEquals(0,crowd.sectorLoads()[0]);
        assertTrue(crowd.sectorLoads()[3]+crowd.sectorLoads()[5]>=4);
        assertEquals(0,choose(0,.5,-1.7,crowd,(1<<0)|(1<<4),4));
        // Not a mandatory directional quota: an otherwise feasible single side is allowed.
        assertEquals(4,choose(0,.5,-1.7,crowd,1<<4,DIRECT));
    }

}
