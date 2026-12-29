package com.mentality.tacticalflow.graph;

import java.util.Arrays;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Distances and preferred forward steps to the closest reachable goal. Construct using a
 * single-owner, incremental computation; publish only a completed immutable result.
 * There is no live-world, entity or gameplay dependency.
 */
public final class FlowField {
    public static final int MAX_GOALS = 32;
    private final WalkGraph graph;
    private final long[] distance;
    private final int[] next;

    private FlowField(WalkGraph graph, long[] distance, int[] next) {
        // Ownership transfer: a terminal Computation never writes these arrays again.
        this.graph = graph;
        this.distance = distance;
        this.next = next;
    }

    public OptionalLong costFrom(WalkGraph.Cell cell) {
        int i = graph.index(cell);
        return i < 0 || distance[i] == Long.MAX_VALUE ? OptionalLong.empty() : OptionalLong.of(distance[i]);
    }

    /** Empty for goals, unreachable cells, and cells outside this snapshot. */
    public Optional<WalkGraph.Cell> nextFrom(WalkGraph.Cell cell) {
        int i = graph.index(cell);
        return i < 0 || next[i] < 0 ? Optional.empty() : Optional.of(graph.cell(next[i]));
    }

    public enum Status { RUNNING, COMPLETE, BUDGET_EXHAUSTED }

    /**
     * Setup costs O(V) for initializing bounded primitive arrays. The subsequent search charges
     * one unit for each indexed-heap pop and one for each incoming edge examined. One operation
     * can cost O(log V); the budget is an operation count, not a wall-clock deadline. No partial
     * result is available, even where an intermediate tentative distance happens to be finite.
     */
    public static final class Computation {
        private final WalkGraph graph;
        private final long[] distance;
        private final int[] next;
        private final IndexedHeap frontier;
        private final long totalBudget;
        private long work;
        private int to, edge, end;
        private Status status = Status.RUNNING;
        private FlowField result;

        public Computation(WalkGraph graph, Collection<WalkGraph.Cell> goals, long totalBudget) {
            this.graph = Objects.requireNonNull(graph);
            Objects.requireNonNull(goals);
            if (goals.isEmpty() || goals.size() > MAX_GOALS) throw new IllegalArgumentException("Invalid goal count");
            if (totalBudget < 1) throw new IllegalArgumentException("Budget must be positive");
            this.totalBudget = totalBudget;
            distance = new long[graph.cellCount()];
            Arrays.fill(distance, Long.MAX_VALUE);
            next = new int[graph.cellCount()];
            Arrays.fill(next, -1);
            frontier = new IndexedHeap(distance);
            for (WalkGraph.Cell goal : goals) {
                int i = graph.index(goal);
                if (i < 0) throw new IllegalArgumentException("Goal not in snapshot: " + goal);
                if (distance[i] != 0) {
                    distance[i] = 0;
                    frontier.changed(i);
                }
            }
        }

        public Status status() { return status; }
        public long workDone() { return work; }
        public Optional<FlowField> completedField() { return Optional.ofNullable(result); }

        public Status step(int sliceBudget) {
            if (sliceBudget < 1) throw new IllegalArgumentException("Slice must be positive");
            int used = 0;
            while (status == Status.RUNNING) {
                // A zero-work terminal transition must win even on an exactly sufficient budget.
                if (edge == end && frontier.isEmpty()) {
                    status = Status.COMPLETE;
                    result = new FlowField(graph, distance, next);
                } else if (work == totalBudget) {
                    status = Status.BUDGET_EXHAUSTED;
                } else if (used == sliceBudget) {
                    break;
                } else {
                    if (edge == end) {
                        to = frontier.removeMin();
                        edge = graph.firstIncoming(to);
                        end = graph.endIncoming(to);
                    } else {
                        int from = graph.predecessor(edge);
                        // Preserve the actual cost of forward travel from -> to. Strictly positive
                        // weights guarantee decreasing costs along next[] (never oscillate).
                        long candidate = distance[to] + graph.cost(edge++);
                        if (candidate < distance[from]) {
                            distance[from] = candidate;
                            next[from] = to;
                            frontier.changed(from);
                        } else if (candidate == distance[from] && to < next[from]) {
                            next[from] = to;
                        }
                    }
                    work++;
                    used++;
                }
            }
            return status;
        }
    }

    /** One entry per cell. On decrease-key there are no duplicate queue entries or stale pops. */
    private static final class IndexedHeap {
        private final long[] distance;
        private final int[] heap, at;
        private int size;

        IndexedHeap(long[] distance) {
            this.distance = distance;
            heap = new int[distance.length];
            at = new int[distance.length];
            Arrays.fill(at, -1);
        }

        boolean isEmpty() { return size == 0; }
        boolean before(int a, int b) {
            return distance[a] < distance[b] || distance[a] == distance[b] && a < b;
        }

        void changed(int node) {
            int i = at[node];
            if (i < 0) i = size++;
            while (i > 0) {
                int parent = (i - 1) >>> 1;
                if (!before(node, heap[parent])) break;
                heap[i] = heap[parent];
                at[heap[i]] = i;
                i = parent;
            }
            heap[i] = node;
            at[node] = i;
        }

        int removeMin() {
            int min = heap[0];
            int last = heap[--size];
            at[min] = -1;
            if (size == 0) return min;
            int i = 0;
            while (2 * i + 1 < size) {
                int child = 2 * i + 1;
                if (child + 1 < size && before(heap[child + 1], heap[child])) child++;
                if (!before(heap[child], last)) break;
                heap[i] = heap[child];
                at[heap[i]] = i;
                i = child;
            }
            heap[i] = last;
            at[last] = i;
            return min;
        }
    }
}
