package com.mentality.tacticalflow.performance;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.OptionalLong;
import static org.junit.jupiter.api.Assertions.*;

/** Tests actual region/goal cache and exact flat solver together, with deterministic terrain. */
final class RegionLifecycleTest {
    private static BlockPos p(int x) { return new BlockPos(x,64,0); }
    private static TerrainSnapshot snapshot() {
        var builder = new TerrainSnapshot.Builder((x,y,z) -> {
            if (x==12 && y==64 && z==0) return TerrainSnapshot.UNKNOWN;
            return y==63 ? TerrainSnapshot.SOLID : TerrainSnapshot.AIR;
        },TerrainSnapshot.cell(p(0)));
        while(builder.status()==TerrainSnapshot.Status.RUNNING) builder.step(128);
        return builder.completedSnapshot().orElseThrow();
    }
    private static TerrainSnapshot.FlatField solve(TerrainSnapshot terrain,BlockPos root) {
        var f=terrain.newField(root);
        assertNotNull(f);
        while(!f.isComplete()) f.step(128);
        return f;
    }
    @Test void regionRetainedWhileExactGoalAndIncompleteFieldAreReplaced() {
        var cache = new TargetCache<String,BlockPos,TerrainSnapshot>(4,2,120,100,600,40);
        var region = cache.observeRegion("player",p(0),11,1,PerformanceRouter::reusableRegion);
        assertSame(region,cache.observeRegion("player",p(2),22,2,PerformanceRouter::reusableRegion));
        assertEquals(p(0),region.anchor);
        assertEquals(p(2),region.latest);
        assertTrue(region.recentlyRequested(p(2),2,16));
        assertFalse(region.recentlyRequested(p(0),2,16));
        assertTrue(region.demand);
        TerrainSnapshot geometry=snapshot();
        assertTrue(cache.start(region,geometry,2));
        // Even while a snapshot build is not READY, an in-guard move does not restart the job.
        assertSame(region,cache.observeRegion("player",p(4),11,3,PerformanceRouter::reusableRegion));
        assertSame(geometry,region.value);
        assertEquals(TargetCache.Phase.BUILDING,region.phase);
        cache.complete(region,4);

        var fields = new ExactGoalField<BlockPos,TerrainSnapshot.FlatField>();
        var first=geometry.newField(p(4));
        assertNotNull(first);
        first.step(1);
        assertFalse(first.isComplete());
        var init=fields.replace(p(4),first,TerrainSnapshot.FlatField::isComplete);
        assertFalse(init.obsolete()); assertFalse(init.reused());
        assertSame(first,fields.forGoal(p(4)));
        assertNull(fields.forGoal(p(5))); // Old root cannot masquerade as current root.

        assertSame(region,cache.observeRegion("player",p(5),33,5,PerformanceRouter::reusableRegion));
        assertSame(geometry,region.value);
        assertEquals(0,cache.building()); // No geometry job due to exact root change.
        var second=solve(geometry,p(5));
        assertEquals(TerrainSnapshot.cell(p(5)),second.goal());
        var change=fields.replace(p(5),second,TerrainSnapshot.FlatField::isComplete);
        assertTrue(change.obsolete()); assertTrue(change.reused());
        assertNull(fields.forGoal(p(4)));
        assertSame(second,fields.forGoal(p(5)));
        assertEquals(TerrainSnapshot.cell(p(4)),first.goal()); // Discard did not mutate old field.
        assertEquals(OptionalLong.of(30),second.costFrom(TerrainSnapshot.cell(p(2))));
    }
    @Test void unsupportedExactRootDoesNotPoisonOtherRootsOrRefreshTerrainAge() {
        var cache=new TargetCache<String,BlockPos,TerrainSnapshot>(4,2,120,100,600,40);
        var slot=cache.observeRegion("p",p(0),1,0,PerformanceRouter::reusableRegion);
        cache.observeRegion("p",p(0),2,0,PerformanceRouter::reusableRegion);
        var geometry=snapshot();
        assertTrue(cache.start(slot,geometry,0));
        cache.complete(slot,1);
        var fields=new ExactGoalField<BlockPos,TerrainSnapshot.FlatField>();
        fields.replace(p(0),solve(geometry,p(0)),TerrainSnapshot.FlatField::isComplete);
        // Unknown material at x=12 makes this exact root ineligible, not a guessed nearest root.
        assertSame(slot,cache.observeRegion("p",p(12),1,2,PerformanceRouter::reusableRegion));
        assertTrue(geometry.covers(p(12)));
        assertNull(geometry.newField(p(12)));
        fields.replace(p(12),null,TerrainSnapshot.FlatField::isComplete);
        assertTrue(fields.matches(p(12)));
        assertNull(fields.forGoal(p(12)));
        assertNull(fields.forGoal(p(0)));
        assertThrows(IllegalStateException.class,()->fields.replace(p(12),null,TerrainSnapshot.FlatField::isComplete));
        assertSame(slot,cache.observeRegion("p",p(0),2,3,PerformanceRouter::reusableRegion));
        assertTrue(fields.replace(p(0),solve(geometry,p(0)),TerrainSnapshot.FlatField::isComplete).reused());
        assertNotNull(fields.forGoal(p(0)));
        // Region TTL is not reset when a field is rebuilt; sustained use cannot retain stale
        // geometry forever. Idle timeout would also evict, so keep demand fresh.
        for(int tick=4;tick<601;tick+=10)
            assertSame(slot,cache.observeRegion("p",p(1),2,tick,PerformanceRouter::reusableRegion));
        assertNotSame(slot,cache.observeRegion("p",p(1),2,601,PerformanceRouter::reusableRegion));
    }
    @Test void exactDemandFreshnessExpiresWithoutInvalidatingPausedSameRoot() {
        var cache=new TargetCache<String,BlockPos,TerrainSnapshot>(4,2,120,100,600,40);
        var slot=cache.observeRegion("p",p(0),1,1,PerformanceRouter::reusableRegion);
        cache.observeRegion("p",p(0),2,1,PerformanceRouter::reusableRegion);
        var terrain=snapshot();
        assertTrue(cache.start(slot,terrain,1));
        cache.complete(slot,2);
        var partial=terrain.newField(p(0));
        assertNotNull(partial);
        partial.step(2);
        var fields=new ExactGoalField<BlockPos,TerrainSnapshot.FlatField>();
        fields.replace(p(0),partial,TerrainSnapshot.FlatField::isComplete);
        long oldWork=partial.workDone();
        assertTrue(slot.recentlyRequested(p(0),17,16));
        assertFalse(slot.recentlyRequested(p(0),18,16));
        assertFalse(slot.recentlyRequested(p(1),5,16));
        // Simulate motion without a new actual solver request: no new generation, old
        // partial field hidden for the other goal, same exact root remains reusable.
        assertNull(fields.forGoal(p(1)));
        assertSame(partial,fields.forGoal(p(0)));
        assertEquals(oldWork,partial.workDone());
        assertEquals(2,slot.since);
        assertSame(terrain,slot.value);
    }
    @Test void regionRecenterAndExactYBoundaryAreDistinctFromRootMotion() {
        var cache = new TargetCache<String,BlockPos,String>(4,2,120,100,600,40);
        var a=cache.observeRegion("p",p(0),1,1,PerformanceRouter::reusableRegion);
        assertSame(a,cache.observeRegion("p",p(24),2,2,PerformanceRouter::reusableRegion));
        assertTrue(cache.start(a,"building",2));
        var b=cache.observeRegion("p",p(25),1,3,PerformanceRouter::reusableRegion);
        assertNotSame(a,b);
        assertEquals(0,cache.building()); // New region, no old work dangling.
        assertEquals(p(25),b.anchor);
        assertFalse(b.demand);
        var upper=new BlockPos(25,65,0);
        assertNotSame(b,cache.observeRegion("p",upper,1,4,PerformanceRouter::reusableRegion));
    }
    @Test void partialFieldCanSupplyExactChainWithUpfrontBoundedWork() {
        var terrain=snapshot();
        var field=terrain.newField(p(0));
        assertNotNull(field);
        field.step(1);
        assertFalse(field.isComplete());
        assertTrue(field.costFrom(TerrainSnapshot.cell(p(4))).isEmpty());
        assertEquals(0,FieldRoute.exactNodes(field.costFrom(TerrainSnapshot.cell(p(4))),35));
        while(field.costFrom(TerrainSnapshot.cell(p(4))).isEmpty()) field.step(1);
        assertFalse(field.isComplete());
        int nodes=FieldRoute.exactNodes(field.costFrom(TerrainSnapshot.cell(p(4))),35);
        assertEquals(5,nodes);
        var tooSmall=new TickBudget(88);
        tooSmall.reset();
        assertFalse(FieldRoute.reserve(tooSmall,nodes)); // 13*5+24=89; no partial debit.
        assertEquals(88,tooSmall.remaining());
        var enough=new TickBudget(89);
        enough.reset();
        assertTrue(FieldRoute.reserve(enough,nodes));
        assertEquals(0,enough.remaining());
        var route=FieldRoute.extractReserved(field,TerrainSnapshot.cell(p(4)),TerrainSnapshot.cell(p(0)),nodes);
        assertEquals(nodes,route.size());
        assertEquals(TerrainSnapshot.cell(p(4)),route.get(0));
        assertEquals(TerrainSnapshot.cell(p(0)),route.get(nodes-1));
        assertTrue(FieldRoute.extractReserved(field,TerrainSnapshot.cell(p(4)),TerrainSnapshot.cell(p(1)),nodes).isEmpty());
        assertEquals(0,FieldRoute.exactNodes(OptionalLong.of(40),3.99));
        assertEquals(0,FieldRoute.exactNodes(OptionalLong.of(41),35));
        assertEquals(0,FieldRoute.exactNodes(OptionalLong.of(1280),200));
    }
}
