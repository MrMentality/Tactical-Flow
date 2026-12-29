package com.mentality.tacticalflow.graph;

import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class FlowFieldTest {
    private static Cell at(int x, int y, int z) { return new Cell(x, y, z); }

    private static FlowField solve(WalkGraph graph, List<Cell> goals, int slice) {
        long cap = (long) graph.cellCount() + graph.edgeCount();
        var job = new FlowField.Computation(graph, goals, cap);
        while (job.status() == FlowField.Status.RUNNING) {
            long before = job.workDone();
            job.step(slice);
            assertTrue(job.workDone() - before <= slice);
            if (job.status() == FlowField.Status.RUNNING) assertTrue(job.completedField().isEmpty());
        }
        assertEquals(FlowField.Status.COMPLETE, job.status());
        assertTrue(job.workDone() <= cap);
        return job.completedField().orElseThrow();
    }

    @Test void stackedFloorsAndDropsAreDirectionalAndOcclusionIsNotACheapShortcut() {
        Cell upper = at(0, 3, 0), lower = at(0, 0, 0), upperFar = at(1, 3, 0);
        Cell behindWall = at(1, 0, 0), waypoint = at(0, 0, 1);
        var graph = new WalkGraph.Builder(5, 5)
                .addCell(upper).addCell(lower).addCell(upperFar).addCell(behindWall).addCell(waypoint)
                .addEdge(upperFar, upper, 2).addEdge(upper, lower, 4)
                .addEdge(lower, waypoint, 3).addEdge(waypoint, behindWall, 7).build();
        var down = solve(graph, List.of(behindWall), 1);
        assertEquals(OptionalLong.of(16), down.costFrom(upperFar));
        assertEquals(Optional.of(waypoint), down.nextFrom(lower)); // not through the wall
        var up = solve(graph, List.of(upper), 2);
        assertTrue(up.costFrom(lower).isEmpty());                   // cannot undo the drop
        assertTrue(up.nextFrom(behindWall).isEmpty());
        assertEquals(OptionalLong.of(0), up.costFrom(upper));
        assertTrue(up.nextFrom(upper).isEmpty());
        assertTrue(up.costFrom(at(55, 3, 2)).isEmpty());
    }

    @Test void forwardEdgeCostsAreNotReversedAndSumBeyondSignedIntRange() {
        Cell a = at(0, 0, 0), b = at(1, 0, 0), c = at(2, 0, 0);
        var graph = new WalkGraph.Builder(3, 4).addCell(a).addCell(b).addCell(c)
                .addEdge(a, b, Integer.MAX_VALUE).addEdge(b, a, 1)
                .addEdge(b, c, Integer.MAX_VALUE).addEdge(c, b, 2).build();
        assertEquals(OptionalLong.of(2L * Integer.MAX_VALUE), solve(graph, List.of(c), 9).costFrom(a));
        assertEquals(OptionalLong.of(3), solve(graph, List.of(a), 9).costFrom(c));
    }

    @Test void sharedForkUsesStableTieAndNearestReachableGoal() {
        Cell start = at(0, 64, 0), left = at(-1, 64, 1), right = at(1, 64, 1);
        Cell leftGoal = at(-2, 64, 2), rightGoal = at(2, 64, 2);
        var cells = List.of(start, left, right, leftGoal, rightGoal);
        for (int seed = 0; seed < 10; seed++) {
            var rng = new Random(seed);
            var order = new ArrayList<>(cells);
            Collections.shuffle(order, rng);
            var builder = new WalkGraph.Builder(5, 4);
            order.forEach(builder::addCell);
            var edges = new ArrayList<>(List.of(List.of(start, left), List.of(start, right),
                    List.of(left, leftGoal), List.of(right, rightGoal)));
            Collections.shuffle(edges, rng);
            edges.forEach(e -> builder.addEdge(e.get(0), e.get(1), 1));
            var goals = new ArrayList<>(List.of(leftGoal, rightGoal));
            Collections.shuffle(goals, rng);
            var result = solve(builder.build(), goals, 1 + seed);
            assertEquals(Optional.of(left), result.nextFrom(start));
            assertEquals(OptionalLong.of(2), result.costFrom(start));
            assertEquals(Optional.of(rightGoal), result.nextFrom(right));
        }
    }

    @Test void boundedSlicesAndTotalCapNeverPublishAnIncompleteField() {
        Cell sink = at(0, 0, 0);
        var builder = new WalkGraph.Builder(17, 16).addCell(sink);
        for (int i = 1; i <= 16; i++) {
            Cell from = at(i, 0, 0);
            builder.addCell(from).addEdge(from, sink, i);
        }
        var graph = builder.build();
        var cut = new FlowField.Computation(graph, List.of(sink), 3);
        assertEquals(FlowField.Status.RUNNING, cut.step(1));
        assertEquals(1, cut.workDone());                         // popped sink, no edges processed
        assertEquals(FlowField.Status.BUDGET_EXHAUSTED, cut.step(5));
        assertEquals(3, cut.workDone());                         // not all incoming edges at once
        assertEquals(FlowField.Status.BUDGET_EXHAUSTED, cut.step(100));
        assertTrue(cut.completedField().isEmpty());
        var exact = new FlowField.Computation(graph, List.of(sink), 33);
        assertEquals(FlowField.Status.COMPLETE, exact.step(33)); // 17 pops + 16 transitions
        assertEquals(33, exact.workDone());
        var field = exact.completedField().orElseThrow();
        exact.step(1);
        assertSame(field, exact.completedField().orElseThrow());
        assertEquals(OptionalLong.of(16), field.costFrom(at(16, 0, 0)));
    }

    @Test void invalidInputsFailAndBuilderEditsNeverLeakIntoAnEarlierSnapshot() {
        Cell a = at(0, 0, 0), b = at(1, 0, 0), c = at(2, 0, 0);
        var builder = new WalkGraph.Builder(2, 1).addCell(a).addCell(b);
        var old = builder.build();
        assertThrows(IllegalArgumentException.class, () -> builder.addEdge(a, a, 1));
        assertThrows(IllegalArgumentException.class, () -> builder.addEdge(a, c, 2));
        assertThrows(IllegalArgumentException.class, () -> builder.addEdge(a, b, 0));
        assertThrows(IllegalArgumentException.class, () -> builder.addEdge(a, b, -5));
        assertThrows(IllegalStateException.class, () -> builder.addCell(c));
        assertThrows(IllegalArgumentException.class, () -> new WalkGraph.Builder(WalkGraph.MAX_CELLS + 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new WalkGraph.Builder(1, WalkGraph.MAX_EDGES + 1));
        builder.addEdge(a, b, 1);
        assertThrows(IllegalArgumentException.class, () -> builder.addEdge(a, b, 1));
        assertThrows(IllegalStateException.class, () -> builder.addEdge(b, a, 1));
        assertTrue(solve(old, List.of(b), 1).costFrom(a).isEmpty());
        assertEquals(OptionalLong.of(1), solve(builder.build(), List.of(b), 1).costFrom(a));
        assertThrows(IllegalArgumentException.class, () -> new FlowField.Computation(old, List.of(c), 4));
        assertThrows(IllegalArgumentException.class, () -> new FlowField.Computation(old, List.of(), 4));
        assertThrows(IllegalArgumentException.class, () -> new FlowField.Computation(old, List.of(a), 0));
        assertThrows(IllegalArgumentException.class, () -> new FlowField.Computation(old, Collections.nCopies(33, a), 1));
        assertThrows(IllegalArgumentException.class, () -> new FlowField.Computation(old, List.of(a), 4).step(0));
    }

    @Test void deterministicShadowCorpusMatchesIndependentForwardPointToPointSearch() {
        // Oracle follows the fixture's FORWARD matrix from each start. It never uses the field's
        // predecessor list, queue, chosen successors or costs. Fixtures are not live world data.
        for (int seed = 0; seed < 120; seed++) {
            var rng = new Random(0x71acf10L + seed);
            int n = 6 + rng.nextInt(20);
            var cells = new Cell[n];
            var forward = new int[n][n];
            var builder = new WalkGraph.Builder(n, n * (n - 1));
            for (int i = 0; i < n; i++) {
                cells[i] = at(i % 5, (i / 5) % 2, i / 10);
                builder.addCell(cells[i]);
            }
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    if (i != j && rng.nextInt(9) == 0) {
                        forward[i][j] = 1 + rng.nextInt(20);
                        builder.addEdge(cells[i], cells[j], forward[i][j]);
                    }
                }
            }
            int g1 = rng.nextInt(n), g2 = rng.nextInt(n);
            var field = solve(builder.build(), List.of(cells[g1], cells[g2]), 1 + rng.nextInt(7));
            for (int start = 0; start < n; start++) {
                long expected = forwardOracle(start, g1, g2, forward);
                String where = "seed=" + seed + ", start=" + start;
                if (expected == Long.MAX_VALUE) {
                    assertEquals(OptionalLong.empty(), field.costFrom(cells[start]), where);
                    assertTrue(field.nextFrom(cells[start]).isEmpty(), where);
                } else {
                    assertEquals(OptionalLong.of(expected), field.costFrom(cells[start]), where);
                    int pos = start;
                    long cost = 0;
                    for (int steps = 0; pos != g1 && pos != g2; steps++) {
                        assertTrue(steps < n, where); // strict progress, no cycle
                        int next = Arrays.asList(cells).indexOf(field.nextFrom(cells[pos]).orElseThrow());
                        assertTrue(next >= 0 && forward[pos][next] > 0, where);
                        cost += forward[pos][next];
                        pos = next;
                    }
                    assertTrue(field.nextFrom(cells[pos]).isEmpty(), where);
                    assertEquals(expected, cost, where);
                }
            }
        }
    }

    private static long forwardOracle(int start, int g1, int g2, int[][] edges) {
        long[] best = new long[edges.length];
        Arrays.fill(best, Long.MAX_VALUE);
        best[start] = 0;
        // Bellman-Ford: n-1 rounds, positive costs, no heap/Dijkstra dependency.
        for (int round = 1; round < edges.length; round++) {
            boolean changed = false;
            for (int from = 0; from < edges.length; from++) {
                if (best[from] == Long.MAX_VALUE) continue;
                for (int to = 0; to < edges.length; to++) {
                    if (edges[from][to] > 0 && best[from] + edges[from][to] < best[to]) {
                        best[to] = best[from] + edges[from][to];
                        changed = true;
                    }
                }
            }
            if (!changed) break;
        }
        return Math.min(best[g1], best[g2]);
    }
}
