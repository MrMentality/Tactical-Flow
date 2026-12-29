package com.mentality.tacticalflow.graph;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * An immutable, bounded snapshot of directed, traversable transitions, not a Minecraft world
 * adapter. The caller must supply valid standable cells and validate every forward edge (including
 * clearance and direction). No six-neighbour, symmetric or single-height assumptions are made.
 */
public final class WalkGraph {
    public record Cell(int x, int y, int z) implements Comparable<Cell> {
        @Override public int compareTo(Cell other) {
            int c = Integer.compare(x, other.x);
            if (c == 0) c = Integer.compare(y, other.y);
            return c != 0 ? c : Integer.compare(z, other.z);
        }
    }

    /** Limits of the Phase 1 reference implementation, not tuned gameplay settings. */
    public static final int MAX_CELLS = 32_768;
    public static final int MAX_EDGES = 262_144;
    private final Cell[] cells;
    private final int[] inOffset, inSource, forwardCost;

    private WalkGraph(Builder builder) {
        cells = builder.outgoing.keySet().toArray(Cell[]::new);
        Arrays.sort(cells); // canonical ids independent of builder insertion order
        inOffset = new int[cells.length + 1];
        for (Map<Cell, Integer> edges : builder.outgoing.values()) {
            for (Cell to : edges.keySet()) inOffset[index(to) + 1]++;
        }
        for (int i = 1; i < inOffset.length; i++) inOffset[i] += inOffset[i - 1];
        int[] cursor = inOffset.clone();
        inSource = new int[builder.edgeCount];
        forwardCost = new int[builder.edgeCount];
        // Sources are written in canonical order within each destination's predecessor list.
        for (int from = 0; from < cells.length; from++) {
            for (var edge : builder.outgoing.get(cells[from]).entrySet()) {
                int slot = cursor[index(edge.getKey())]++;
                inSource[slot] = from;
                forwardCost[slot] = edge.getValue();
            }
        }
    }

    public int cellCount() { return cells.length; }
    public int edgeCount() { return inSource.length; }
    public boolean contains(Cell cell) { return index(cell) >= 0; }
    int index(Cell cell) { return Arrays.binarySearch(cells, Objects.requireNonNull(cell)); }
    Cell cell(int index) { return cells[index]; }
    int firstIncoming(int node) { return inOffset[node]; }
    int endIncoming(int node) { return inOffset[node + 1]; }
    int predecessor(int edge) { return inSource[edge]; }
    int cost(int edge) { return forwardCost[edge]; }

    /** Configurable caps limit snapshot memory before additions, not merely after the build. */
    public static final class Builder {
        private final int cellLimit, edgeLimit;
        private final Map<Cell, Map<Cell, Integer>> outgoing = new HashMap<>();
        private int edgeCount;

        public Builder(int cellLimit, int edgeLimit) {
            if (cellLimit < 1 || cellLimit > MAX_CELLS || edgeLimit < 0 || edgeLimit > MAX_EDGES)
                throw new IllegalArgumentException("Invalid graph limits");
            this.cellLimit = cellLimit;
            this.edgeLimit = edgeLimit;
        }

        public Builder addCell(Cell cell) {
            Objects.requireNonNull(cell);
            if (outgoing.containsKey(cell)) return this;
            if (outgoing.size() == cellLimit) throw new IllegalStateException("Cell limit reached");
            outgoing.put(cell, new HashMap<>());
            return this;
        }

        public Builder addEdge(Cell from, Cell to, int forwardCost) {
            if (forwardCost <= 0) throw new IllegalArgumentException("Forward cost must be positive");
            Map<Cell, Integer> edges = outgoing.get(Objects.requireNonNull(from));
            if (edges == null || !outgoing.containsKey(Objects.requireNonNull(to)))
                throw new IllegalArgumentException("Both endpoints must be registered");
            if (from.equals(to) || edges.containsKey(to))
                throw new IllegalArgumentException("Self or duplicate edge");
            if (edgeCount == edgeLimit) throw new IllegalStateException("Edge limit reached");
            edges.put(to, forwardCost);
            edgeCount++;
            return this;
        }

        public WalkGraph build() { return new WalkGraph(this); }
    }
}
