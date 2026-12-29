package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.graph.FlowField;
import com.mentality.tacticalflow.graph.WalkGraph;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

/** Extract a bounded sequence from a completed field. Never hand a shared mutable path to a mob. */
final class FieldRoute {
    private FieldRoute() {}
    static List<WalkGraph.Cell> extract(FlowField field, WalkGraph.Cell start, WalkGraph.Cell goal,
                                       int maxNodes, double maxLength, TickBudget budget) {
        return extract(field::nextFrom, start, goal, maxNodes, maxLength, budget);
    }
    static int exactNodes(OptionalLong cost, double followRange) {
        if (cost.isEmpty() || !Double.isFinite(followRange) || cost.getAsLong() % 10 != 0) return 0;
        long steps = cost.getAsLong() / 10;
        return steps < 2 || steps >= TerrainSnapshot.MAX_ROUTE_CELLS || steps > followRange ? 0 : (int)steps + 1;
    }
    static boolean reserve(TickBudget budget,int nodes) {
        // One extraction operation per cell and at most 36+12*(n-1) live reads.
        return nodes >= 3 && nodes <= TerrainSnapshot.MAX_ROUTE_CELLS && budget.take(nodes * 13 + 24);
    }
    // A flat field's discovered nodes have exact distance before the entire BFS ends.
    // The caller has already reserved extraction + validation for exactly nodes cells.
    static List<WalkGraph.Cell> extractReserved(TerrainSnapshot.FlatField field, WalkGraph.Cell start,
                                                WalkGraph.Cell exactGoal, int nodes) {
        if (!field.goal().equals(exactGoal) || nodes < 3 || nodes > TerrainSnapshot.MAX_ROUTE_CELLS)
            return List.of();
        var result = extract(field::nextFrom, start, exactGoal, nodes, nodes - 1, null);
        return result.size() == nodes ? result : List.of();
    }
    private static List<WalkGraph.Cell> extract(Function<WalkGraph.Cell,Optional<WalkGraph.Cell>> nextStep,
                                       WalkGraph.Cell start, WalkGraph.Cell goal,
                                       int maxNodes, double maxLength, TickBudget budget) {
        if (maxNodes < 2 || !Double.isFinite(maxLength) || maxLength <= 0) return List.of();
        var route = new ArrayList<WalkGraph.Cell>();
        WalkGraph.Cell cursor = start;
        double length = 0;
        while (route.size() < maxNodes) {
            if (budget != null && !budget.take(1)) return List.of();
            route.add(cursor);
            if (cursor.equals(goal)) {
                // Very short routes retain vanilla melee/start behavior.
                return route.size() >= 3 ? route : List.of();
            }
            var next = nextStep.apply(cursor);
            if (next.isEmpty()) return List.of();
            var step = next.get();
            long dx = (long)step.x()-cursor.x(), dy = (long)step.y()-cursor.y(), dz = (long)step.z()-cursor.z();
            if (Math.abs(dx) + Math.abs(dz) != 1 || dy != 0) return List.of();
            length += 1; // flat cardinal steps only
            if (length > maxLength) return List.of();
            cursor = step;
        }
        return List.of();
    }
}
