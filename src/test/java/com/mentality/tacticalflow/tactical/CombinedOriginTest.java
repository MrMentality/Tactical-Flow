package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Actual mapped 1.20.1 Path ownership and pure geometry at the field handoff
 * boundary; not an emulated Mixin invocation or a live terrain/solver test. */
final class CombinedOriginTest {
    private static final BlockPos PLAYER=new BlockPos(0,64,0),WAYPOINT=new BlockPos(3,64,0);
    // Use the exact existing package-private Performance path factory without
    // broadening its production API for a fixture in another package.
    private static Path field(List<Cell> route,BlockPos endpoint,int tolerance)throws Exception{
        Method factory=PerformanceRouter.class.getDeclaredMethod("makePath",List.class,BlockPos.class,int.class);
        factory.setAccessible(true);return (Path)factory.invoke(null,route,endpoint,route.size()-tolerance);
    }
    private static List<Cell> straight(int minZ,int maxZ){var route=new ArrayList<Cell>();for(int z=minZ;z<=maxZ;z++)route.add(new Cell(0,64,z));return route;}
    private static List<BlockPos> coords(Path p){var result=new ArrayList<BlockPos>();for(int i=0;i<p.getLength();i++)result.add(p.getNode(i).getBlockPos());return List.copyOf(result);}
    @Test void fieldFreshButNeverSpeculativeAndCachedSemanticsRemainDistinct(){
        assertFalse(DirectOrigin.FIELD.cached());assertFalse(DirectOrigin.FIELD.allowsSpeculation());
        assertFalse(DirectOrigin.NATIVE.cached());assertTrue(DirectOrigin.NATIVE.allowsSpeculation());
        assertTrue(DirectOrigin.CACHED.cached());assertFalse(DirectOrigin.CACHED.allowsSpeculation());
    }
    @Test void actualPerformancePathFallbackIsSameExactPrivateObjectAndLocalAlternativePreservesEndpointTolerance()throws Exception{
        for(int tolerance=0;tolerance<=1;tolerance++){
            var route=straight(-16,0);Path shared=field(route,PLAYER,tolerance),otherActor=field(route,PLAYER,tolerance);
            var before=coords(shared);assertNotSame(shared,otherActor);assertTrue(TacticalPath.directSupported(shared,PLAYER,tolerance));
            assertEquals(tolerance,shared.getManhattanDistanceFromTarget());assertEquals(0,shared.getCurrentNodeIndex());
            assertSame(shared,TacticalRouter.finishFieldHandoff(shared,null));assertNull(TacticalRouter.finishFieldHandoff(null,null));
            var plans=TacticalPath.splicePlans(shared,WAYPOINT,PLAYER,TacticalPath.leg(WAYPOINT,PLAYER,true),
                .5,-15.5,.5,.5,35,tolerance);
            assertFalse(plans.isEmpty());var plan=plans.get(0);Path chosen=plan.path();
            assertSame(chosen,TacticalRouter.finishFieldHandoff(shared,chosen));assertNull(TacticalRouter.finishFieldHandoff(null,chosen));
            assertNotSame(shared,chosen);assertEquals(PLAYER,chosen.getTarget());assertEquals(tolerance,chosen.getManhattanDistanceFromTarget());
            assertEquals(WAYPOINT,chosen.getNode(plan.waypointIndex()).getBlockPos());assertEquals(0,chosen.getCurrentNodeIndex());
            for(int i=0;i<=plan.retainedThrough();i++){
                assertNotSame(shared.getNode(i),chosen.getNode(i));assertNull(chosen.getNode(i).previous);
                assertNotSame(shared.getNode(i),otherActor.getNode(i));
            }
            chosen.next();chosen.getNode(0).visited=true;
            assertEquals(before,coords(shared));assertEquals(before,coords(otherActor));assertEquals(0,shared.getCurrentNodeIndex());
            assertFalse(shared.getNode(0).visited);assertFalse(otherActor.getNode(0).visited);
            assertTrue(TacticalPath.splicePlans(shared,WAYPOINT,PLAYER,TacticalPath.leg(WAYPOINT,PLAYER,true),
                .5,-15.5,.5,.5,2,tolerance).isEmpty());
            assertSame(shared,TacticalRouter.finishFieldHandoff(shared,null)); // no extra A* on failed local proof
        }
    }
    @Test void actualFieldInputSupportsSameWaypointRetentionGeometryWithoutMutatingPriorTokenPath()throws Exception{
        Path shared=field(straight(-16,0),PLAYER,1);
        var old=TacticalPath.splicePlans(shared,WAYPOINT,PLAYER,TacticalPath.leg(WAYPOINT,PLAYER,true),.5,-15.5,.5,.5,35,1).get(0);
        old.path().next();old.path().next();int index=old.path().getCurrentNodeIndex();
        var actor=old.path().getNode(index).getBlockPos();var endpoint=PLAYER.add(0,0,1);
        assertEquals(0,actor.getX());
        Path freshField=field(straight(actor.getZ(),1),endpoint,1);var before=coords(freshField);var oldBefore=coords(old.path());
        var plans=TacticalRetention.plans(freshField,old.path(),old.waypointIndex(),actor,endpoint,
            actor.getX()+.5,actor.getZ()+.5,.5,1.5,35,1,false);
        assertFalse(plans.isEmpty());var plan=plans.get(0);
        assertSame(plan.path(),TacticalRouter.finishFieldHandoff(freshField,plan.path()));
        assertEquals(WAYPOINT,plan.path().getNode(plan.waypointIndex()).getBlockPos());assertEquals(endpoint,plan.path().getTarget());
        assertEquals(index,plan.path().getCurrentNodeIndex());assertEquals(index,old.path().getCurrentNodeIndex());
        assertEquals(oldBefore,coords(old.path()));assertEquals(before,coords(freshField));assertEquals(0,freshField.getCurrentNodeIndex());
        assertSame(freshField,TacticalRouter.finishFieldHandoff(freshField,null));
    }
}
