package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import com.mentality.tacticalflow.performance.TerrainSnapshot;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class TacticalPathTest {
    private static final BlockPos PLAYER=new BlockPos(0,64,0), WAYPOINT=new BlockPos(3,64,0);
    private static Path path(BlockPos target,boolean reaches,int[][] cells) {
        var nodes=new ArrayList<PathNode>();
        for(int[] cell:cells) {
            var n=new PathNode(cell[0],64,cell[1]); n.type=PathNodeType.WALKABLE; n.penalty=0;
            if(!nodes.isEmpty()) n.previous=nodes.get(nodes.size()-1);
            nodes.add(n);
        }
        return new Path(nodes,target,reaches);
    }
    private static Path direct(int tolerance) {
        int[][] coords=new int[9-tolerance][2];
        for(int i=0;i<coords.length;i++) coords[i]=new int[]{0,-8+i};
        return path(PLAYER,true,coords);
    }
    private static Path flank() {
        return path(WAYPOINT,true,new int[][]{{0,-8},{1,-7},{2,-6},{3,-5},{3,-4},{3,-3},{3,-2},{3,-1},{3,0}});
    }
    private static Path join(Path direct,Path prefix,List<Cell> tail,int tolerance) {
        return TacticalPath.assemble(direct,prefix,WAYPOINT,PLAYER,tail,0.5,-7.5,0.5,0.5,35,tolerance);
    }
    @Test void exactVanillaToleranceAndPrivateNodeOwnership() {
        for(int tolerance=0;tolerance<=1;tolerance++) {
            Path a=direct(tolerance), b=flank();
            var tail=TacticalPath.leg(WAYPOINT,PLAYER,true);
            var result=join(a,b,tail,tolerance);
            assertNotNull(result);
            assertEquals(PLAYER,result.getTarget());
            assertTrue(result.reachesTarget());
            assertEquals(tolerance,result.getManhattanDistanceFromTarget());
            assertEquals(b.getLength()+tail.size()-1-tolerance,result.getLength());
            for(int i=0;i<b.getLength();i++) {
                assertNotSame(result.getNode(i),b.getNode(i));
                assertNull(result.getNode(i).previous);
                assertEquals(b.getNode(i).type,result.getNode(i).type);
                assertEquals(b.getNode(i).penalty,result.getNode(i).penalty);
            }
            result.next();
            result.getNode(0).visited=true;
            assertEquals(0,b.getCurrentNodeIndex());
            assertEquals(0,a.getCurrentNodeIndex());
            assertFalse(b.getNode(0).visited);
            assertFalse(a.getNode(0).visited);
            assertEquals(tolerance==0?PLAYER:new BlockPos(1,64,0),result.getEnd().getBlockPos());
        }
    }
    @Test void incompleteDirectOrWaypointsNeverSubstitute() {
        var partial=path(PLAYER,false,new int[][]{{0,-8},{0,-7}});
        assertFalse(TacticalPath.directSupported(partial,PLAYER,0));
        assertNull(join(partial,flank(),TacticalPath.leg(WAYPOINT,PLAYER,true),0));
        var wrong=path(WAYPOINT,true,new int[][]{{0,-8},{1,-7}});
        assertFalse(TacticalPath.directSupported(wrong,WAYPOINT,0));
        assertNull(join(direct(0),wrong,TacticalPath.leg(WAYPOINT,PLAYER,true),0));
        assertFalse(TacticalPath.directSupported(direct(1),PLAYER,0));
    }
    @Test void rejectPrefixCrossingMeleeEnvelopeAndUnsafeCustomEdges() {
        assertFalse(TacticalPath.avoidsPlayer(-3,0,3,0,0,0));
        assertTrue(TacticalPath.avoidsPlayer(-3,2,3,2,0,0));
        var crossing=path(WAYPOINT,true,new int[][]{{0,-8},{0,-7},{0,-6},{0,-5},{0,-4},{0,-3},{0,-2},{0,-1},{0,0},{1,0},{2,0},{3,0}});
        assertNull(join(direct(0),crossing,TacticalPath.leg(WAYPOINT,PLAYER,true),0));
        assertNull(join(direct(0),flank(),List.of(new Cell(3,64,0),new Cell(1,64,0),new Cell(0,64,0)),0));
        assertNull(join(direct(0),flank(),List.of(new Cell(3,64,0),new Cell(2,65,0),new Cell(1,64,0),new Cell(0,64,0)),0));
        var hazard=flank(); hazard.getNode(2).type=PathNodeType.WATER;
        assertNull(join(direct(0),hazard,TacticalPath.leg(WAYPOINT,PLAYER,true),0));
        assertNull(TacticalPath.assemble(direct(0),flank(),WAYPOINT,PLAYER,TacticalPath.leg(WAYPOINT,PLAYER,true),
             0.5,-7.5,0.5,0.5,8,0));
    }
    @Test void localLegCardinalBoundedAndExact() {
        var diagonal=new BlockPos(-2,64,2);
        var x=TacticalPath.leg(diagonal,PLAYER,true);
        var z=TacticalPath.leg(diagonal,PLAYER,false);
        assertEquals(5,x.size()); assertEquals(5,z.size());
        assertNotEquals(x,z);
        assertEquals(new Cell(-2,64,2),x.get(0));
        assertEquals(new Cell(0,64,0),x.get(4));
        for(int i=1;i<x.size();i++)
            assertEquals(1,Math.abs(x.get(i).x()-x.get(i-1).x())+Math.abs(x.get(i).z()-x.get(i-1).z()));
        assertTrue(TacticalPath.leg(new BlockPos(10,64,0),PLAYER,true).isEmpty());
        assertTrue(TacticalPath.leg(new BlockPos(0,65,0),PLAYER,true).isEmpty());
    }
    @Test void lateralLocalSpliceBothSidesWithExactToleranceAndCachedProgress() {
        for(int sign:new int[]{-1,1}) for(int tolerance=0;tolerance<=1;tolerance++) {
            // Long straight frontal approach permits the baseline six-block lateral detour.
            int[][] coords=new int[17-tolerance][2];
            for(int i=0;i<coords.length;i++)coords[i]=new int[]{0,-16+i};
            Path original=path(PLAYER,true,coords);
            original.setCurrentNodeIndex(2);
            BlockPos waypoint=new BlockPos(sign*3,64,0);
            double actorZ=-13.5;
            var plans=TacticalPath.splicePlans(original,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                0.5,actorZ,0.5,0.5,35,tolerance);
            assertFalse(plans.isEmpty(),"sign="+sign+" tolerance="+tolerance);
            var plan=plans.get(0);
            Path route=plan.path();
            assertEquals(2,route.getCurrentNodeIndex());
            assertEquals(2,original.getCurrentNodeIndex());
            assertEquals(PLAYER,route.getTarget());
            assertEquals((float)tolerance,route.getManhattanDistanceFromTarget());
            assertEquals(waypoint,route.getNode(plan.waypointIndex()).getBlockPos());
            assertEquals(PLAYER,TerrainSnapshot.position(plan.customLeg().get(plan.customLeg().size()-1)));
            assertEquals(sign,route.getNode(route.getLength()-1-(tolerance==0?1:0)).x);
            assertTrue(route.getLength()<=TacticalPath.MAX_NODES);
            assertFalse(TacticalPath.sameRemaining(original,route));
            for(int i=0;i<=plan.retainedThrough();i++){
                assertNotSame(original.getNode(i),route.getNode(i));
                assertNull(route.getNode(i).previous);
                assertEquals(original.getNode(i).getBlockPos(),route.getNode(i).getBlockPos());
            }
            for(int i=1;i<plan.customLeg().size();i++){
                Cell a=plan.customLeg().get(i-1),b=plan.customLeg().get(i);
                assertEquals(1,Math.abs(a.x()-b.x())+Math.abs(a.z()-b.z()));
                assertEquals(a.y(),b.y());
            }
            // Too-small remaining follow range, and off-path cached actor are refused.
            assertTrue(TacticalPath.splicePlans(original,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                0.5,actorZ,0.5,0.5,13,tolerance).isEmpty());
            assertTrue(TacticalPath.splicePlans(original,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                4.5,actorZ,0.5,0.5,35,tolerance).isEmpty());
        }
    }
    @Test void cachedEquivalentAndUnsafeLocalPlansDoNotSubstitute() {
        Path original=direct(0);
        Path identical=direct(0);
        original.setCurrentNodeIndex(3);identical.setCurrentNodeIndex(3);
        assertTrue(TacticalPath.sameRemaining(original,identical));
        // A waypoint beyond the player would require crossing the protected melee envelope.
        var rear=new BlockPos(0,64,3);
        assertTrue(TacticalPath.splicePlans(original,rear,PLAYER,TacticalPath.leg(rear,PLAYER,true),
            0.5,-4.5,0.5,0.5,35,0).isEmpty());
    }
    @Test void preferredTailForDiagonalFlankApproachesFromSideNotFront() {
        for(int sign:new int[]{-1,1}) {
            BlockPos waypoint=new BlockPos(sign*2,64,-2);
            int sector=sign>0?7:5;
            // Faces north: the final X leg is lateral; final Z leg would be frontal.
            List<List<Cell>> orders=TacticalRouter.tailOrders(waypoint,PLAYER,sector,0,-1,42);
            assertEquals(2,orders.size());
            var chosen=orders.get(0);
            assertEquals(new Cell(sign,64,0),chosen.get(chosen.size()-2));
            assertEquals(new Cell(0,64,-1),orders.get(1).get(orders.get(1).size()-2));
        }
    }
    @Test void crowdedClosePlansUseBothFreeSidesWithoutRetainingBlockedPrefix() {
        for(int sign:new int[]{-1,1})for(int tolerance=0;tolerance<=1;tolerance++){
            Path original=path(PLAYER,true,tolerance==0?new int[][]{{0,-2},{0,-1},{0,0}}:
                    new int[][]{{0,-2},{0,-1}});
            original.setCurrentNodeIndex(1);
            var start=new BlockPos(0,64,-2);
            var waypoint=new BlockPos(2*sign,64,0);
            double actorZ=-1.7;
            var crowd=CrowdPolicy.assess(.5,actorZ,.5,.5,2.2*2.2,2.04,
                    List.of(new CrowdPolicy.Point(.5,-.5)));
            assertTrue(crowd.eligible());
            var plans=TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                    .5,actorZ,.5,.5,35,tolerance,crowd);
            assertFalse(plans.isEmpty(),"sign="+sign+" tolerance="+tolerance);
            var plan=plans.get(0);
            Path route=plan.path();
            assertEquals(-1,plan.retainedThrough());
            assertEquals(1,route.getCurrentNodeIndex());
            assertEquals(1,original.getCurrentNodeIndex());
            assertEquals(start,route.getNode(0).getBlockPos());
            assertEquals(new BlockPos(sign,64,-2),route.getNode(1).getBlockPos());
            assertEquals(waypoint,route.getNode(plan.waypointIndex()).getBlockPos());
            assertEquals(PLAYER,route.getTarget());
            assertTrue(route.reachesTarget());
            assertEquals(tolerance,route.getManhattanDistanceFromTarget());
            assertEquals(PLAYER,TerrainSnapshot.position(plan.customLeg().get(plan.customLeg().size()-1)));
            assertNotSame(original.getNode(0),route.getNode(0));
            assertNull(route.getNode(0).previous);
            assertFalse(TacticalPath.sameRemaining(original,route));
            assertTrue(CrowdPolicy.clearRoute(crowd,plan.customLeg(),plan.waypointIndex()));
            // The same old blocked-route proposal cannot be accepted for stale pose,
            // actual near-melee attacker, or too-small remaining follow range.
            assertTrue(TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                    .6,actorZ,.5,.5,35,tolerance,crowd).isEmpty());
            assertTrue(TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                    .5,actorZ,.5,.5,2,tolerance,crowd).isEmpty());
            var melee=CrowdPolicy.assess(.5,actorZ,.5,.5,2.0,2.04,List.of(new CrowdPolicy.Point(.5,-.5)));
            assertFalse(melee.eligible());
            assertTrue(TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                    .5,actorZ,.5,.5,35,tolerance,melee).isEmpty());
        }
    }

    @Test void fractionalInsideClearanceCanEscapeOutwardWithoutForcingInwardFirstCellCenter() {
        // z=-1.0 means actor block center z=-.5 lies inward of actual position.
        // A constrained first lateral diagonal would move inward too. The explicit
        // short outward-step candidate leaves the actor's current cell, then turns.
        double actorZ=-1.0;
        Path original=path(PLAYER,true,new int[][]{{0,-1},{0,0}});
        var start=new BlockPos(0,64,-1);var waypoint=new BlockPos(2,64,0);
        var crowd=CrowdPolicy.assess(.5,actorZ,.5,.5,1.5*1.5,2.04,
                List.of(new CrowdPolicy.Point(.5,-.05)));
        assertTrue(crowd.eligible());
        var plans=TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                .5,actorZ,.5,.5,35,0,crowd);
        assertFalse(plans.isEmpty());
        var route=plans.get(0).path();
        assertEquals(1,route.getCurrentNodeIndex());
        assertEquals(new BlockPos(0,64,-2),route.getNode(1).getBlockPos());
        assertTrue(CrowdPolicy.clearRoute(crowd,plans.get(0).customLeg(),plans.get(0).waypointIndex()));
    }

    @Test void nearToleranceOneSingleNodePathIsAllowedOnlyForExactBlockedCloseRoute() {
        double actorZ=-1.0;
        var start=new BlockPos(0,64,-1);var waypoint=new BlockPos(-2,64,0);
        Path one=path(PLAYER,true,new int[][]{{0,-1}});
        assertFalse(TacticalPath.directSupported(one,PLAYER,1)); // far rules preserved
        assertTrue(TacticalPath.closeDirectSupported(one,PLAYER,1));
        assertFalse(TacticalPath.closeDirectSupported(one,PLAYER,0));
        assertFalse(TacticalPath.closeDirectSupported(path(PLAYER,true,new int[][]{{0,0}}),PLAYER,0));
        var crowd=CrowdPolicy.assess(.5,actorZ,.5,.5,2.25,2.04,
                List.of(new CrowdPolicy.Point(.5,-.05)));
        assertTrue(crowd.eligible());
        var plans=TacticalPath.crowdedPlans(one,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                .5,actorZ,.5,.5,35,1,crowd);
        assertFalse(plans.isEmpty());
        assertEquals(1,plans.get(0).path().getManhattanDistanceFromTarget());
        one.next();
        assertFalse(TacticalPath.closeDirectSupported(one,PLAYER,1)); // finished is not usable
    }

    @Test void exactFractionalPositionToFirstNodeIsCheckedWithoutInventingCenterSegment() {
        // Already outside attack reach but within the old clearance. Starting slightly
        // inside block -2, a directly lateral first step moves outward; returning first
        // to the actor cell center is not part of this proposed path.
        double actorZ=-1.02;
        var start=new BlockPos(0,64,-2);var waypoint=new BlockPos(2,64,0);
        Path original=path(PLAYER,true,new int[][]{{0,-2},{0,-1},{0,0}});
        var crowd=CrowdPolicy.assess(.5,actorZ,.5,.5,1.52*1.52,2.04,
                List.of(new CrowdPolicy.Point(.5,-.05)));
        assertTrue(crowd.eligible());
        var plans=TacticalPath.crowdedPlans(original,start,waypoint,PLAYER,TacticalPath.leg(waypoint,PLAYER,true),
                .5,actorZ,.5,.5,35,0,crowd);
        assertFalse(plans.isEmpty());
        var first=plans.get(0).path().getNode(1);
        assertTrue(CrowdPolicy.avoidsOrEscapes(.5,actorZ,first.x+.5,first.z+.5,.5,.5,crowd.clearance()));
        assertEquals(1,plans.get(0).path().getCurrentNodeIndex());
        // A blocker solely on the actual fractional-to-first-center segment is seen,
        // even if the old imaginary segment from actor-cell center would be clear.
        var obstructed=CrowdPolicy.assess(.5,actorZ,.5,.5,1.52*1.52,2.04,
                List.of(new CrowdPolicy.Point(.5,-.05),new CrowdPolicy.Point(1.0,-1.15)));
        assertTrue(obstructed.eligible());
        assertFalse(CrowdPolicy.clearRoute(obstructed,plans.get(0).customLeg(),plans.get(0).waypointIndex()));
    }

}
