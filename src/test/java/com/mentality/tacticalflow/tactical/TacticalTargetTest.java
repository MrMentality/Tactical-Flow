package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

final class TacticalTargetTest {
    private static final BlockPos ACTOR=new BlockPos(-3,181,4),GOAL=new BlockPos(0,181,0);
    private static TacticalTarget.Assessment assess(double x,double y,double z,boolean grounded,boolean dry,boolean airShape,
                                                    double velocity,double fall,Set<BlockPos> targets,BlockPos solved) {
        return TacticalTarget.assess(ACTOR,BlockPos.ofFloored(x,y,z),targets,solved,x,y,z,grounded,dry,airShape,velocity,fall);
    }
    private static TacticalTarget.Assessment air(double x,double y,double z){
        return assess(x,y,z,false,true,true,0.4,0,Set.of(GOAL),GOAL);
    }
    @Test void boundedActualObservedLowAirAndGroundedExactTargetRemainSupported(){
        var ground=assess(.5,181,.5,true,true,false,0,0,Set.of(GOAL),GOAL);
        assertEquals(TacticalTarget.State.GROUNDED,ground.state());assertTrue(ground.supported());assertFalse(ground.airborne());
        assertEquals(0,TacticalTarget.proofReadBudget(ground));assertTrue(TacticalTarget.prove(ground,c->false,c->false));
        for(double y:new double[]{181,181.000001,181.6037637,181.75}){
            var a=air(.5,y,.5);
            assertEquals(TacticalTarget.State.LOW_AIRBORNE,a.state());assertTrue(a.supported());assertTrue(a.airborne());
            assertEquals(GOAL,a.endpoint());assertEquals(List.of(new Cell(0,181,0)),a.footprint());
            assertEquals(37,TacticalTarget.proofReadBudget(a));assertTrue(TacticalTarget.prove(a,c->true,c->true));
        }
    }
    @Test void rejectsUnsupportedPoseMediumHighFallPartialAndMismatchedNativeEndpoint(){
        assertEquals(TacticalTarget.State.AIRBORNE,air(.5,181.751,.5).state());
        assertEquals(TacticalTarget.State.AIRBORNE,air(.5,180.99,.5).state());
        assertEquals(TacticalTarget.State.PARTIAL_Y,assess(.5,181.2,.5,true,true,true,0,0,Set.of(GOAL),GOAL).state());
        assertEquals(TacticalTarget.State.MEDIUM_OR_POSE,assess(.5,181.2,.5,false,false,true,0,0,Set.of(GOAL),GOAL).state());
        assertEquals(TacticalTarget.State.MEDIUM_OR_POSE,assess(.5,181.2,.5,false,true,false,0,0,Set.of(GOAL),GOAL).state());
        assertEquals(TacticalTarget.State.AIRBORNE,assess(.5,181.2,.5,false,true,true,0.51,0,Set.of(GOAL),GOAL).state());
        assertEquals(TacticalTarget.State.AIRBORNE,assess(.5,181.2,.5,false,true,true,0,1.01,Set.of(GOAL),GOAL).state());
        assertEquals(TacticalTarget.State.AIRBORNE,assess(.5,181.2,.5,false,true,true,Double.NaN,0,Set.of(GOAL),GOAL).state());
        for(Set<BlockPos> target:Set.of(Set.<BlockPos>of(),Set.of(GOAL.up()),Set.of(GOAL.east()),Set.of(GOAL,GOAL.east())))
            assertEquals(TacticalTarget.State.ENDPOINT,assess(.5,181.2,.5,false,true,true,0,0,target,GOAL).state());
        assertEquals(TacticalTarget.State.ENDPOINT,assess(.5,181.2,.5,false,true,true,0,0,Set.of(GOAL),GOAL.east()).state());
        assertEquals(TacticalTarget.State.ENDPOINT,assess(.5,181.2,.5,false,true,true,0,0,Set.of(GOAL),null).state());
        assertEquals(TacticalTarget.State.ENDPOINT,assess(1.05,181.2,.5,false,true,true,0,0,Set.of(GOAL),GOAL).state());
    }
    @Test void allFractionalFootprintColumnsMustHaveLiveFloorAndThirdAirLayer(){
        var a=air(.1,181.6,.9);
        assertEquals(TacticalTarget.State.LOW_AIRBORNE,a.state());
        assertEquals(Set.of(new Cell(-1,181,0),new Cell(-1,181,1),new Cell(0,181,0),new Cell(0,181,1)),Set.copyOf(a.footprint()));
        assertEquals(148,TacticalTarget.proofReadBudget(a));
        var stance=new ArrayList<Cell>();var ceiling=new ArrayList<Cell>();
        assertTrue(TacticalTarget.prove(a,c->{stance.add(c);return true;},c->{ceiling.add(c);return true;}));
        assertEquals(a.footprint(),stance);assertEquals(a.footprint(),ceiling);
        for(Cell blocked:a.footprint()){
            // No incomplete floor/unknown neighboring chunk or upper collision can pass.
            assertFalse(TacticalTarget.prove(a,c->!c.equals(blocked),c->true));
            assertFalse(TacticalTarget.prove(a,c->true,c->!c.equals(blocked)));
        }
        assertFalse(TacticalTarget.prove(air(.1,182.0,.9),c->true,c->true));
    }
    @Test void firstRetargetClockDoesNotExpireAnInitiallyLongHealthyPursuit(){
        assertTrue(TacticalRouter.retargetLineageOpen(Long.MIN_VALUE,200));
        assertTrue(TacticalRouter.retargetLineageOpen(200,200));assertTrue(TacticalRouter.retargetLineageOpen(200,239));
        assertFalse(TacticalRouter.retargetLineageOpen(200,240));assertFalse(TacticalRouter.retargetLineageOpen(200,199));
    }
}
