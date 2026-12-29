package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.graph.FlowField;
import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static com.mentality.tacticalflow.performance.TerrainSnapshot.*;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSnapshotTest {
    private static Cell at(int x, int y, int z) { return new Cell(x, y, z); }

    /**
     * In-memory terrain contract fixture. This is not a mock game server and does not
     * claim actual movement parity; it exercises the same classification/geometry pipeline
     * after the live adapter translates bounded WorldChunk reads to three material kinds.
     */
    private static final class Fixture implements TerrainSnapshot.Access {
        final Map<Cell, Byte> overrides = new HashMap<>();
        boolean available = true;
        int reads;
        boolean upperFloor;

        @Override public boolean begin() { return available; }
        @Override public byte read(int x, int y, int z) {
            reads++;
            Byte override = overrides.get(at(x, y, z));
            if (override != null) return override;
            return y == 63 || (upperFloor && y == 66) ? SOLID : AIR;
        }
    }

    private static TerrainSnapshot finish(TerrainSnapshot.Builder builder, int slice) {
        while (builder.status() == Status.RUNNING) {
            long before = builder.workDone();
            builder.step(slice);
            assertTrue(builder.workDone() - before <= slice);
            if (builder.status() == Status.RUNNING) assertTrue(builder.completedSnapshot().isEmpty());
        }
        assertEquals(Status.COMPLETE, builder.status());
        return builder.completedSnapshot().orElseThrow();
    }

    private static TerrainSnapshot build(Fixture fixture, Cell goal) {
        return finish(new TerrainSnapshot.Builder(fixture, goal), 71);
    }

    private static FlatField solve(TerrainSnapshot snapshot, Cell root) {
        FlatField field = snapshot.newField(root);
        assertNotNull(field);
        while (!field.isComplete()) {
            long before = field.workDone();
            field.step(71);
            assertTrue(field.workDone() - before <= 71);
        }
        assertTrue(field.workDone() <= snapshot.cellCount());
        return field;
    }

    @Test void boundedSampleSlabIncludesOuterHaloWithoutLoadingMoreCells() {
        var terrain = new Fixture();
        var builder = new TerrainSnapshot.Builder(terrain, at(-16, 64, 15));
        assertEquals(0, builder.workDone());
        TerrainSnapshot snap = finish(builder, 3);
        int width = RADIUS * 2 + 1;
        assertEquals(width * width, snap.cellCount());
        assertEquals(4 * width * (width - 1), snap.referenceGraph().edgeCount());
        // One sampled column (four original block reads), one candidate, no graph freeze.
        assertEquals((width + 2) * (width + 2) * 4, terrain.reads);
        assertEquals((width + 2L) * (width + 2) + (long) width * width, builder.workDone());
        assertTrue(snap.contains(at(-16 - RADIUS, 64, 15 + RADIUS)));
        assertFalse(snap.contains(at(-16 - RADIUS - 1, 64, 15)));
        assertEquals(OptionalLong.of(10L * RADIUS * 2),
                solve(snap, at(-16, 64, 15)).costFrom(at(-16 - RADIUS, 64, 15 + RADIUS)));
        assertSame(snap, builder.completedSnapshot().orElseThrow());
        long terminalWork = builder.workDone();
        assertEquals(Status.COMPLETE, builder.step(9));
        assertEquals(terminalWork, builder.workDone());
    }

    @Test void wallRequiresCardinalDetourAndUnknownDoorOrFluidHaloIsIneligible() {
        var terrain = new Fixture();
        for (int z = -2; z <= 2; z++) {
            terrain.overrides.put(at(0, 64, z), SOLID);
            terrain.overrides.put(at(0, 65, z), SOLID);
        }
        terrain.overrides.put(at(5, 65, 0), UNKNOWN); // e.g. water/door/slab/special or unloaded
        Cell start = at(-3, 64, 0), goal = at(3, 64, 0);
        TerrainSnapshot snap = build(terrain, goal);
        FlatField field = solve(snap, goal);
        assertEquals(OptionalLong.of(120), field.costFrom(start));
        assertFalse(snap.contains(at(0, 64, 0)));
        assertFalse(snap.contains(at(5, 64, 0)));
        assertFalse(snap.contains(at(4, 64, 0)));
        assertFalse(snap.contains(at(5, 64, 1)));
        List<Cell> route = new ArrayList<>();
        route.add(start);
        Cell p = start;
        while (!p.equals(goal)) {
            p = field.nextFrom(p).orElseThrow();
            route.add(p);
            assertTrue(route.size() <= 13);
        }
        assertEquals(13, route.size());
        int before = terrain.reads;
        assertTrue(TerrainSnapshot.validateRoute(terrain, route));
        assertEquals(36 + 12 * (route.size() - 1), terrain.reads - before); // includes turns
        // Destroy a support or unload/change the chunk footprint after the old field was built.
        terrain.overrides.put(at(route.get(3).x(), 63, route.get(3).z()), AIR);
        assertFalse(TerrainSnapshot.validateRoute(terrain, route));
        assertEquals(OptionalLong.of(120), field.costFrom(start)); // immutable stale prediction
    }

    @Test void separateYFieldsDoNotJoinStackedFloorsOrGuessStepsAndDrops() {
        var terrain = new Fixture();
        terrain.upperFloor = true;
        var lower = build(terrain, at(0, 64, 0));
        var higher = build(terrain, at(0, 67, 0));
        assertTrue(lower.contains(at(4, 64, 0)));
        assertTrue(higher.contains(at(4, 67, 0)));
        assertFalse(lower.contains(at(4, 67, 0)));
        assertFalse(higher.contains(at(4, 64, 0)));
        assertFalse(TerrainSnapshot.validateRoute(terrain,
                List.of(at(0, 64, 0), at(1, 65, 0))));
        assertFalse(TerrainSnapshot.validateRoute(terrain,
                List.of(at(0, 67, 0), at(1, 64, 0))));
        assertFalse(TerrainSnapshot.validateRoute(terrain,
                List.of(at(0, 64, 0), at(1, 64, 1))));
        assertFalse(TerrainSnapshot.validateRoute(terrain,
                List.of(at(0, 64, 0), at(2, 64, 0))));
        assertTrue(TerrainSnapshot.validateRoute(terrain,
                List.of(at(0, 64, 0), at(1, 64, 0))));
    }

    @Test void unavailableSnapshotsNeverYieldGraphEvenAfterPartialCollection() {
        var fixture = new Fixture();
        var builder = new TerrainSnapshot.Builder(fixture, at(0, 64, 0));
        assertEquals(Status.RUNNING, builder.step(5));
        assertEquals(5, builder.workDone());
        fixture.available = false;
        int reads = fixture.reads;
        assertEquals(Status.UNAVAILABLE, builder.step(80));
        assertEquals(reads, fixture.reads);
        assertTrue(builder.completedSnapshot().isEmpty());
        assertEquals(5, builder.workDone());
        assertFalse(TerrainSnapshot.validateRoute(fixture, List.of(at(0, 64, 0))));
        assertEquals(reads, fixture.reads);
        fixture.available = true;
        fixture.overrides.put(at(0, 65, 0), UNKNOWN);
        TerrainSnapshot unsupportedCenter = build(fixture, at(0, 64, 0));
        assertTrue(unsupportedCenter.covers(at(0, 64, 0)));
        assertFalse(unsupportedCenter.contains(at(0, 64, 0)));
        assertNull(unsupportedCenter.newField(at(0, 64, 0))); // no guessed nearby root
        assertNotNull(unsupportedCenter.newField(at(3, 64, 0))); // reuse same terrain
        var whollyUnknown = new TerrainSnapshot.Builder((x,y,z) -> UNKNOWN, at(0, 64, 0));
        assertEquals(Status.UNAVAILABLE, whollyUnknown.step(Integer.MAX_VALUE));
        assertTrue(whollyUnknown.completedSnapshot().isEmpty());
    }

    @Test void liveChangesDuringSnapshotAreRejectedAtRouteValidationAndUnboundedRoutesRejected() {
        var fixture = new Fixture();
        var builder = new TerrainSnapshot.Builder(fixture, at(0, 64, 0));
        int width = 2 * RADIUS + 1;
        // A reusable topology intentionally retains an earlier prediction after live changes;
        // it must not be interpreted as authoritative. Re-rooting doesn't touch the live world.
        assertEquals(Status.RUNNING, builder.step((width + 2) * (width + 2)));
        fixture.overrides.put(at(1, 65, 0), UNKNOWN);
        TerrainSnapshot snap = finish(builder, 31);
        assertNotNull(snap.newField(at(0, 64, 0)));
        assertFalse(TerrainSnapshot.validateRoute(fixture,
                List.of(at(0, 64, 0), at(-1, 64, 0))));
        fixture.overrides.clear();
        var oversized = new ArrayList<Cell>();
        for (int i = 0; i <= MAX_ROUTE_CELLS; i++) oversized.add(at(i, 64, 0));
        int reads = fixture.reads;
        assertFalse(TerrainSnapshot.validateRoute(fixture, oversized));
        assertFalse(TerrainSnapshot.validateRoute(fixture, List.of()));
        assertEquals(reads, fixture.reads);
        assertThrows(IllegalArgumentException.class, () -> builder.step(0));
    }
    @Test void reusableTopologyKeepsExactCurrentRootsAndDoesNotReadWorldDuringBfs() {
        var terrain = new Fixture();
        var snap = build(terrain, at(0, 64, 0));
        int reads = terrain.reads;
        Cell first = at(0, 64, 0), second = at(5, 64, -2);
        var firstField = snap.newField(first);
        assertNotNull(firstField);
        assertEquals(OptionalLong.of(0L), firstField.costFrom(first));
        assertEquals(OptionalLong.empty(), firstField.costFrom(second));
        assertTrue(firstField.nextFrom(first).isEmpty());
        assertFalse(firstField.step(1));
        assertEquals(1, firstField.workDone());
        Cell neighbor = at(1, 64, 0);
        // Reached frontier nodes have a final chain, not a tentative route or false root.
        assertEquals(OptionalLong.of(10), firstField.costFrom(neighbor));
        assertEquals(Optional.of(first), firstField.nextFrom(neighbor));
        var secondField = snap.newField(second);
        assertNotNull(secondField);
        assertEquals(second, secondField.goal());
        assertEquals(OptionalLong.empty(), secondField.costFrom(first));
        var completed = solve(snap, second);
        assertEquals(OptionalLong.of(70), completed.costFrom(first));
        assertTrue(completed.nextFrom(second).isEmpty());
        assertEquals(first, firstField.goal());
        assertEquals(OptionalLong.empty(), firstField.costFrom(second));
        assertEquals(reads, terrain.reads);
        assertNull(snap.newField(at(0, 65, 0)));
        assertNull(snap.newField(at(RADIUS + 1, 64, 0)));
        assertThrows(IllegalArgumentException.class, () -> secondField.step(0));
    }

    @Test void exactLazyBfsMatchesReferenceDijkstraAcrossMovingRootsAndDisconnectedCells() {
        var terrain = new Fixture();
        // Full block barriers, unknown halos and an isolated pocket; all decisions from
        // sampled terrain. Independently search the materialized directed graph.
        for (int z = -RADIUS; z <= RADIUS; z++) {
            if (z == 3 || z == 4) continue;
            terrain.overrides.put(at(0, 64, z), SOLID);
        }
        for (int x = 1; x <= 8; x++) terrain.overrides.put(at(x, 65, 8), UNKNOWN);
        for (int z = -1; z <= 1; z++) for (int x = -12; x <= -10; x++) {
            if (x != -11 || z != 0) terrain.overrides.put(at(x, 64, z), SOLID);
        }
        var snap = build(terrain, at(0, 64, 0)); // center may be a wall
        var refGraph = snap.referenceGraph();
        assertNull(snap.newField(at(0,64,0)));
        for (Cell root : List.of(at(-2,64,0), at(4,64,0), at(4,64,3))) {
            var oracleJob = new FlowField.Computation(refGraph, List.of(root),
                    refGraph.cellCount() + refGraph.edgeCount());
            while (oracleJob.status() == FlowField.Status.RUNNING) oracleJob.step(37);
            var expected = oracleJob.completedField().orElseThrow();
            var lazy = snap.newField(root);
            assertNotNull(lazy);
            // Capture a true partially computed view to prove every exposed chain.
            assertFalse(lazy.step(100));
            for (int x = -RADIUS; x <= RADIUS; x++) for (int z = -RADIUS; z <= RADIUS; z++) {
                Cell start = at(x,64,z);
                if (lazy.costFrom(start).isPresent()) {
                    assertEquals(expected.costFrom(start), lazy.costFrom(start));
                    assertChain(lazy, start);
                } else assertTrue(lazy.nextFrom(start).isEmpty());
            }
            while (!lazy.isComplete()) lazy.step(17);
            assertTrue(lazy.workDone() <= snap.cellCount());
            assertTrue(lazy.costFrom(at(-11,64,0)).isEmpty()); // isolated pocket
            for (int x = -RADIUS; x <= RADIUS; x++) for (int z = -RADIUS; z <= RADIUS; z++) {
                Cell start = at(x,64,z);
                assertEquals(expected.costFrom(start), lazy.costFrom(start), "root="+root+", start="+start);
                if (lazy.costFrom(start).isPresent()) assertChain(lazy, start);
                else assertTrue(lazy.nextFrom(start).isEmpty());
            }
        }
    }

    private static void assertChain(FlatField field, Cell start) {
        Cell p = start;
        long cost = field.costFrom(start).orElseThrow();
        long steps = 0;
        while (!p.equals(field.goal())) {
            Cell next = field.nextFrom(p).orElseThrow();
            assertEquals(1, Math.abs(next.x()-p.x()) + Math.abs(next.z()-p.z()));
            assertEquals(p.y(), next.y());
            assertEquals(field.costFrom(p).orElseThrow()-10, field.costFrom(next).orElseThrow());
            p = next;
            assertTrue(++steps <= cost/10);
        }
        assertEquals(cost, steps * 10);
        assertTrue(field.nextFrom(field.goal()).isEmpty());
    }

}
