package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.graph.FlowField;
import com.mentality.tacticalflow.graph.WalkGraph;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

final class FieldRouteTest {
    static WalkGraph.Cell cell(int x,int y,int z) { return new WalkGraph.Cell(x,y,z); }
    static FlowField line(List<WalkGraph.Cell> points) {
        WalkGraph.Builder b = new WalkGraph.Builder(points.size(), Math.max(0,points.size()-1));
        for (var c:points) b.addCell(c);
        for (int i=1;i<points.size();i++) b.addEdge(points.get(i-1),points.get(i),10);
        var c = new FlowField.Computation(b.build(),List.of(points.get(points.size()-1)),100);
        assertEquals(FlowField.Status.COMPLETE,c.step(100));
        return c.completedField().orElseThrow();
    }
    static TickBudget budget(int n) { var b=new TickBudget(n); b.reset(); return b; }

    @Test void boundedExtractionExactEndpointAndIndependentLists() {
        var points = List.of(cell(0,0,0),cell(1,0,0),cell(2,0,0),cell(3,0,0));
        var f = line(points);
        var b = budget(8);
        var first = FieldRoute.extract(f,points.get(0),points.get(3),4,3,b);
        var second = FieldRoute.extract(f,points.get(0),points.get(3),4,3,b);
        assertEquals(points,first);
        assertEquals(first,second);
        assertNotSame(first,second);
        first.remove(0);
        assertEquals(points,second);
        assertEquals(0,b.remaining());
        assertTrue(FieldRoute.extract(f,points.get(0),points.get(3),4,3,b).isEmpty());
    }
    @Test void unsafeAndIncompleteRoutesFallback() {
        var points=List.of(cell(0,0,0),cell(1,0,0),cell(2,0,0),cell(3,0,0));
        var f=line(points);
        assertTrue(FieldRoute.extract(f,points.get(0),points.get(3),3,3,budget(10)).isEmpty());
        assertTrue(FieldRoute.extract(f,points.get(0),points.get(3),4,2.9,budget(10)).isEmpty());
        assertTrue(FieldRoute.extract(f,points.get(2),points.get(3),4,3,budget(10)).isEmpty());
        assertTrue(FieldRoute.extract(f,cell(9,0,0),points.get(3),4,3,budget(10)).isEmpty());
        var vertical=List.of(cell(0,0,0),cell(1,1,0),cell(2,1,0));
        assertTrue(FieldRoute.extract(line(vertical),vertical.get(0),vertical.get(2),4,10,budget(10)).isEmpty());
        var diagonal=List.of(cell(0,0,0),cell(1,0,1),cell(2,0,2));
        assertTrue(FieldRoute.extract(line(diagonal),diagonal.get(0),diagonal.get(2),4,10,budget(10)).isEmpty());
    }
    @Test void globalBudgetCannotOverdrawAndOnlyResetsAtTick() {
        var b=budget(10);
        assertTrue(b.take(7));
        assertFalse(b.take(4));
        assertEquals(3,b.remaining());
        assertTrue(b.take(3));
        assertFalse(b.take(1));
        assertThrows(IllegalArgumentException.class,()->b.take(0));
        b.reset();
        assertTrue(b.take(10));
    }
}
