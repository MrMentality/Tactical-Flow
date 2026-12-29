package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class PathOwnershipTest {
    @Test void vanillaPathsOwnEveryMutableNodeAndIndex() {
        var points=List.of(new Cell(0,64,0),new Cell(1,64,0),new Cell(2,64,0),new Cell(3,64,0));
        var goal=new BlockPos(3,64,0);
        var a=PerformanceRouter.makePath(points,goal,3);
        var b=PerformanceRouter.makePath(points,goal,3);
        assertNotSame(a,b);
        assertEquals(goal,a.getTarget());
        assertEquals(3,a.getLength());
        assertTrue(a.reachesTarget());
        assertEquals(1F,a.getManhattanDistanceFromTarget());
        for(int i=0;i<3;i++) {
            assertNotSame(a.getNode(i),b.getNode(i));
            assertEquals(PathNodeType.WALKABLE,b.getNode(i).type);
        }
        a.next();
        a.getNode(0).visited=true;
        a.setLength(1);
        assertEquals(0,b.getCurrentNodeIndex());
        assertFalse(b.getNode(0).visited);
        assertEquals(3,b.getLength());
    }
}
