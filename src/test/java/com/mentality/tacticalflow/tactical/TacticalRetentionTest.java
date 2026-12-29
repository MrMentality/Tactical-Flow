package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.performance.TerrainSnapshot;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

final class TacticalRetentionTest {
    private static Path path(BlockPos target,int[][] coords,int index) {
        var nodes=new ArrayList<PathNode>();
        for(int[] c:coords){
            var n=new PathNode(c[0],64,c[1]);n.type=PathNodeType.WALKABLE;n.penalty=0;
            if(!nodes.isEmpty())n.previous=nodes.get(nodes.size()-1);
            nodes.add(n);
        }
        Path p=new Path(nodes,target,true);p.setCurrentNodeIndex(index);return p;
    }
    private static Path old() {
        return path(new BlockPos(0,64,0),new int[][]{{0,-8},{1,-8},{2,-8},{3,-8},{3,-7},{3,-6},{3,-5},{3,-4},
             {3,-3},{3,-2},{3,-1},{3,0},{2,0},{1,0},{0,0}},5);
    }
    private static Path direct(int tolerance) {
        int[][] coords=tolerance==0?new int[][]{{3,-6},{2,-5},{1,-4},{0,-3},{0,-2},{0,-1},{0,0},{0,1}}:
            new int[][]{{3,-6},{2,-5},{1,-4},{0,-3},{0,-2},{0,-1},{0,0}};
        return path(new BlockPos(0,64,1),coords,0);
    }
    @Test void retainCurrentCursorAndOwnedCardinalPrefixToNewExactTarget() {
        for(int tolerance=0;tolerance<=1;tolerance++){
            Path previous=old();Path currentDirect=direct(tolerance);
            BlockPos newTarget=new BlockPos(0,64,1);
            var plans=TacticalRetention.plans(currentDirect,previous,11,new BlockPos(3,64,-6),newTarget,
                3.5,-5.5,.5,1.5,35,tolerance,false);
            assertFalse(plans.isEmpty());
            var plan=plans.get(0);Path route=plan.path();
            assertEquals(5,route.getCurrentNodeIndex());assertEquals(5,previous.getCurrentNodeIndex());
            assertEquals(newTarget,route.getTarget());assertEquals(new BlockPos(0,64,0),previous.getTarget());
            assertEquals((float)tolerance,route.getManhattanDistanceFromTarget());
            assertEquals(new BlockPos(3,64,0),route.getNode(plan.waypointIndex()).getBlockPos());
            assertEquals(new BlockPos(3,64,-6),TerrainSnapshot.position(plan.liveRemaining().get(0)));
            assertEquals(newTarget,TerrainSnapshot.position(plan.liveRemaining().get(plan.liveRemaining().size()-1)));
            assertFalse(route.equalsPath(previous));
            for(int i=0;i<=11;i++){
                assertNotSame(previous.getNode(i),route.getNode(i));assertNull(route.getNode(i).previous);
            }
            for(int i=1;i<plan.liveRemaining().size();i++){
                var a=plan.liveRemaining().get(i-1);var b=plan.liveRemaining().get(i);
                assertEquals(1,Math.abs(a.x()-b.x())+Math.abs(a.z()-b.z()));assertEquals(a.y(),b.y());
            }
        }
    }
    @Test void staleTargetPassedWaypointAndUnsupportedRemainingDiagonalAreRejected(){
        Path previous=old();
        assertFalse(TacticalRetention.targetMovedSlightly(previous,new BlockPos(0,64,3)));
        assertFalse(TacticalRetention.targetMovedSlightly(previous,new BlockPos(0,65,0)));
        assertTrue(TacticalRetention.targetMovedSlightly(previous,new BlockPos(0,64,2)));
        previous.setCurrentNodeIndex(12);
        assertTrue(TacticalRetention.plans(direct(0),previous,11,new BlockPos(3,64,-6),new BlockPos(0,64,1),
            3.5,-5.5,.5,1.5,35,0,false).isEmpty());
        Path diagonal=path(new BlockPos(0,64,0),new int[][]{{0,-8},{1,-7},{2,-6},{3,-5},{3,-4},{3,-3},{3,-2},{3,-1},{3,0},{2,0},{1,0},{0,0}},2);
        assertTrue(TacticalRetention.plans(direct(0),diagonal,8,new BlockPos(2,64,-6),new BlockPos(0,64,1),
            2.5,-5.5,.5,1.5,35,0,false).isEmpty());
    }
    @Test void fractionalFirstEdgeRequiresOnlyAppropriateLoadedSideStrip() {
        var route=java.util.List.of(new com.mentality.tacticalflow.graph.WalkGraph.Cell(0,64,0),
            new com.mentality.tacticalflow.graph.WalkGraph.Cell(1,64,0));
        assertTrue(TacticalRouter.firstEdgeSideClearance(route,0.5,0.5).isEmpty());
        assertEquals(java.util.List.of(new com.mentality.tacticalflow.graph.WalkGraph.Cell(0,64,-1),
            new com.mentality.tacticalflow.graph.WalkGraph.Cell(1,64,-1)),
            TacticalRouter.firstEdgeSideClearance(route,0.5,0.15));
        assertEquals(java.util.List.of(new com.mentality.tacticalflow.graph.WalkGraph.Cell(0,64,1),
            new com.mentality.tacticalflow.graph.WalkGraph.Cell(1,64,1)),
            TacticalRouter.firstEdgeSideClearance(route,0.5,0.85));
    }
}
