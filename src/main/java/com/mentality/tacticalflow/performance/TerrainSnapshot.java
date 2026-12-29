package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.graph.WalkGraph;
import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ChunkLevelType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/**
 * Phase 2's deliberately small, conservative dry-ground adapter. It models only ordinary
 * static full-block supports and two air blocks for adult zombie body clearance. A one-block
 * horizontal halo also excludes unknown collision/pathfinding hazards around the route.
 * Each reusable geometry region retains exact 3D coordinates on its center's Y plane,
 * with only same-height cardinal edges:
 * jumps, drops, slabs, doors, liquids and unusual blocks retain vanilla navigation.
 *
 * The incremental snapshot can span ticks, so it is only a prediction. Always revalidate a
 * complete extracted route on the server thread before submitting it to vanilla navigation.
 * No World/Chunk/BlockState reference is retained by a completed snapshot.
 */
public final class TerrainSnapshot {
    public static final int RADIUS = 32;
    public static final int VERTICAL_RADIUS = 0;
    public static final int MAX_ROUTE_CELLS = 128;
    private static final int WIDTH = RADIUS * 2 + 1;
    private static final int CANDIDATES = WIDTH * WIDTH;
    // The sample volume includes its clearance/hazard halo.
    private static final int SAMPLE_WIDTH = WIDTH + 2;
    private static final int SAMPLE_HEIGHT = 4;
    private static final int SAMPLE_COLUMNS = SAMPLE_WIDTH * SAMPLE_WIDTH;

    static final byte UNKNOWN = 0, AIR = 1, SOLID = 2;

    private final Cell center;
    private final boolean[] standable;
    private final int lowX, lowZ, cellCount;

    private TerrainSnapshot(Cell center, boolean[] standable, int cellCount) {
        this.center = center;
        this.standable = standable; // terminal builder transfers exclusive ownership
        this.cellCount = cellCount;
        lowX = center.x() - RADIUS;
        lowZ = center.z() - RADIUS;
    }

    /** Coverage is an exact Y plane, independent of whether the region center is traversable. */
    public BlockPos center() { return position(center); }
    public boolean covers(BlockPos pos) { return covers(cell(pos)); }
    boolean covers(Cell point) { return index(point) >= 0; }
    public boolean contains(BlockPos pos) { return contains(cell(pos)); }
    boolean contains(Cell point) {
        int i = index(point);
        return i >= 0 && standable[i];
    }
    public int cellCount() { return cellCount; }

    private int index(Cell point) {
        if (point.y() != center.y()) return -1;
        long x = (long) point.x() - lowX, z = (long) point.z() - lowZ;
        return x < 0 || x >= WIDTH || z < 0 || z >= WIDTH ? -1 : ((int) x * WIDTH + (int) z);
    }

    private Cell cellAt(int index) {
        return new Cell(lowX + index / WIDTH, center.y(), lowZ + index % WIDTH);
    }

    /**
     * Reference graph for regression/oracle tests (cost 10 for each flat cardinal edge).
     * Production fields traverse the identical compact implicit graph and never incur
     * this one-off map/sort/materialization cost.
     */
    WalkGraph referenceGraph() {
        var builder = new WalkGraph.Builder(CANDIDATES, 4 * CANDIDATES);
        for (int i = 0; i < CANDIDATES; i++)
            if (standable[i]) builder.addCell(cellAt(i));
        for (int i = 0; i < CANDIDATES; i++) {
            if (!standable[i]) continue;
            Cell from = cellAt(i);
            if (i >= WIDTH && standable[i-WIDTH]) builder.addEdge(from, cellAt(i-WIDTH), 10);
            if (i % WIDTH != 0 && standable[i-1]) builder.addEdge(from, cellAt(i-1), 10);
            if (i % WIDTH != WIDTH-1 && standable[i+1]) builder.addEdge(from, cellAt(i+1), 10);
            if (i < CANDIDATES-WIDTH && standable[i+WIDTH]) builder.addEdge(from, cellAt(i+WIDTH), 10);
        }
        return builder.build();
    }

    public static Cell cell(BlockPos pos) { return new Cell(pos.getX(), pos.getY(), pos.getZ()); }
    public static BlockPos position(Cell cell) { return new BlockPos(cell.x(), cell.y(), cell.z()); }

    public enum Status { RUNNING, COMPLETE, UNAVAILABLE }

    /**
     * Independent re-root operation over reusable immutable selected terrain. Null means
     * that exact root isn't present in the prediction; the caller must retain Vanilla
     * rather than choose a guessed nearby target. The current live root and the entire
     * returned route still require revalidation.
     */
    public FlatField newField(BlockPos root) { return newField(cell(root)); }
    FlatField newField(Cell root) {
        int i = index(root);
        return i < 0 || !standable[i] ? null : new FlatField(this, i);
    }

    /**
     * Exact uniform-cost reverse BFS over symmetric cardinal edges. One queue pop and
     * four constant-time neighbor checks count as one work unit. A discovered node has
     * its final minimum distance and a full descending chain to this immutable exact
     * root, even before the whole region is searched. Empty query results on unvisited
     * nodes mean "not available", never proof of unreachable until isComplete().
     * All mutable calculation state belongs to this field, not the shared terrain or
     * Minecraft Path instances. Single owner only; never read mutable state off-thread.
     */
    public static final class FlatField {
        private final TerrainSnapshot terrain;
        private final int root;
        private final Cell goal;
        // next[i] == 0: undiscovered. Positive values are parent index + 1.
        private final int[] next = new int[CANDIDATES];
        private final int[] distance = new int[CANDIDATES];
        private final int[] queue = new int[CANDIDATES];
        private int head, tail;

        private FlatField(TerrainSnapshot terrain, int root) {
            this.terrain = terrain;
            this.root = root;
            this.goal = terrain.cellAt(root);
            next[root] = root + 1;
            queue[tail++] = root;
        }

        public Cell goal() { return goal; }
        public long workDone() { return head; }
        public boolean isComplete() { return head == tail; }

        public boolean step(int units) {
            if (units < 1) throw new IllegalArgumentException("Positive field budget required");
            for (int used = 0; used < units && head < tail; used++) {
                int i = queue[head++];
                // Canonical x,z neighbor ordering. First discovery is a deterministic tie.
                if (i >= WIDTH) discover(i, i-WIDTH);
                if (i % WIDTH != 0) discover(i, i-1);
                if (i % WIDTH != WIDTH-1) discover(i, i+1);
                if (i < CANDIDATES-WIDTH) discover(i, i+WIDTH);
            }
            return isComplete();
        }

        private void discover(int parent, int node) {
            if (!terrain.standable[node] || next[node] != 0) return;
            next[node] = parent + 1;
            distance[node] = distance[parent] + 1;
            queue[tail++] = node;
        }

        public Optional<Cell> nextFrom(Cell point) {
            int i = terrain.index(point);
            return i < 0 || i == root || next[i] == 0
                    ? Optional.empty() : Optional.of(terrain.cellAt(next[i] - 1));
        }

        public OptionalLong costFrom(Cell point) {
            int i = terrain.index(point);
            return i < 0 || next[i] == 0 ? OptionalLong.empty() : OptionalLong.of(10L * distance[i]);
        }
    }

    /**
     * Bounded, synchronous read access. The only production implementation reads already
     * available entity-ticking chunks; the separate small interface lets tests exercise
     * terrain decisions and invalidation without a game server or a fake server class.
     */
    @FunctionalInterface
    interface Access {
        byte read(int x, int y, int z);
        default boolean begin() { return true; }
        default void end() {}
    }

    /**
     * Each work unit is one sampled four-block vertical column or one candidate stance
     * with bounded array lookups. No edge materialization/sort or significant freeze at
     * completion; the implicit graph makes constant-size local transitions. The adapter
     * builds one immutable reusable region independently of a moving player root. Budget
     * units are abstract, not milliseconds, and all live access stays on the server thread.
     */
    public static final class Builder {
        private enum Stage { SAMPLE, CELLS }
        private final Access access;
        private final Cell center;
        private final byte[] sampled = new byte[SAMPLE_COLUMNS * SAMPLE_HEIGHT];
        private final boolean[] standable = new boolean[CANDIDATES];
        private final int lowX, lowY, lowZ;
        private Stage stage = Stage.SAMPLE;
        private Status status = Status.RUNNING;
        private int cursor, count;
        private long work;
        private TerrainSnapshot result;

        public Builder(ServerWorld world, BlockPos center) {
            this(new LiveAccess(world), cell(center));
        }

        Builder(Access access, Cell center) {
            this.access = Objects.requireNonNull(access);
            this.center = Objects.requireNonNull(center);
            // Refuse an invalid synthetic/corrupt coordinate rather than overflow the halo.
            lowX = Math.subtractExact(center.x(), RADIUS);
            lowY = center.y();
            lowZ = Math.subtractExact(center.z(), RADIUS);
            Math.subtractExact(lowX, 1);
            Math.subtractExact(lowY, 1);
            Math.subtractExact(lowZ, 1);
            Math.addExact(center.x(), RADIUS + 1);
            Math.addExact(center.y(), 2);
            Math.addExact(center.z(), RADIUS + 1);
        }

        public long workDone() { return work; }
        public Status status() { return status; }
        public Optional<TerrainSnapshot> completedSnapshot() { return Optional.ofNullable(result); }

        public Status step(int units) {
            if (units < 1) throw new IllegalArgumentException("Positive terrain budget required");
            if (status != Status.RUNNING) return status;
            if (!access.begin()) {
                status = Status.UNAVAILABLE;
                return status;
            }
            try {
                for (int used = 0; used < units && status == Status.RUNNING; used++, work++) {
                    if (stage == Stage.SAMPLE) {
                        int x = cursor / SAMPLE_WIDTH, z = cursor % SAMPLE_WIDTH;
                        for (int y = 0; y < SAMPLE_HEIGHT; y++)
                            sampled[cursor * SAMPLE_HEIGHT + y] = access.read(lowX + x - 1, lowY + y - 1, lowZ + z - 1);
                        if (++cursor == SAMPLE_COLUMNS) {
                            cursor = 0;
                            stage = Stage.CELLS;
                        }
                    } else {
                        int x = lowX + cursor / WIDTH, z = lowZ + cursor % WIDTH;
                        if (isStance(this::fromSample, x, lowY, z)) {
                            standable[cursor] = true;
                            count++;
                        }
                        if (++cursor == CANDIDATES) {
                            if (count == 0) status = Status.UNAVAILABLE;
                            else {
                                result = new TerrainSnapshot(center, standable, count);
                                status = Status.COMPLETE;
                            }
                        }
                    }
                }
            } finally {
                // In particular, do not retain a WorldChunk across tick slices.
                access.end();
            }
            return status;
        }

        private byte fromSample(int x, int y, int z) {
            int sx = x - lowX + 1, sy = y - lowY + 1, sz = z - lowZ + 1;
            return sampled[(sx * SAMPLE_WIDTH + sz) * SAMPLE_HEIGHT + sy];
        }
    }

    private static boolean isStance(Access access, int x, int y, int z) {
        // Adult ordinary zombie: body is 0.6 wide and 1.95 high. A cell stands on
        // a static full cube, with two air cells above it; flat centre-to-centre
        // cardinal transitions then stay in the union of two such clear columns.
        if (access.read(x, y - 1, z) != SOLID ||
                access.read(x, y, z) != AIR || access.read(x, y + 1, z) != AIR) return false;

        // Nearby water/fire/malformed blocks, changing or partial shapes, and unloaded
        // sections are deliberately ineligible rather than assigned guessed costs.
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 2; dy++) {
                if (dx == 0 && dz == 0 && dy <= 1) continue;
                byte kind = access.read(x + dx, y + dy, z + dz);
                if (kind != AIR && kind != SOLID) return false;
            }
        }
        return true;
    }

    public static boolean validateRoute(ServerWorld world, List<Cell> route) {
        return validateRoute(new LiveAccess(world), route);
    }

    static boolean validateRoute(Access access, List<Cell> route) {
        if (route == null || route.isEmpty() || route.size() > MAX_ROUTE_CELLS || !access.begin()) return false;
        try {
            Cell previous = null;
            RouteWindow window = new RouteWindow(access);
            for (Cell point : route) {
                if (point == null || point.x() == Integer.MIN_VALUE || point.x() == Integer.MAX_VALUE ||
                        point.z() == Integer.MIN_VALUE || point.z() == Integer.MAX_VALUE ||
                        point.y() == Integer.MIN_VALUE || point.y() >= Integer.MAX_VALUE - 1) return false;
                if (previous != null && (previous.y() != point.y() ||
                        Math.abs((long) previous.x() - point.x()) + Math.abs((long) previous.z() - point.z()) != 1L))
                    return false;
                window.moveTo(point);
                if (!isStance(window, point.x(), point.y(), point.z())) return false;
                previous = point;
            }
            return true;
        } finally {
            access.end();
        }
    }

    /**
     * Per-call primitive rolling halo. Because validated edges are cardinal and the entire
     * validation is synchronous on the server thread, adjacent stances can reuse six columns
     * of the preceding read window. No cache allocations per node, no retained block state
     * across validation calls/ticks; successful paths read <=36 + 12*(steps-1) actual blocks.
     */
    private static final class RouteWindow implements Access {
        private final Access live;
        private byte[] current = new byte[36];
        private byte[] prior = new byte[36];
        private Cell center;

        RouteWindow(Access live) { this.live = live; }

        void moveTo(Cell next) {
            byte[] swap = current;
            current = prior;
            prior = swap;
            Arrays.fill(current, (byte) -1);
            if (center != null) {
                int dx = next.x() - center.x(), dz = next.z() - center.z();
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
                    if (Math.abs(x + dx) <= 1 && Math.abs(z + dz) <= 1) {
                        System.arraycopy(prior, index(x + dx, -1, z + dz), current, index(x, -1, z), 4);
                    }
                }
            }
            center = next;
        }

        @Override public byte read(int x, int y, int z) {
            int i = index(x - center.x(), y - center.y(), z - center.z());
            if (current[i] == -1) current[i] = live.read(x, y, z);
            return current[i];
        }

        private static int index(int dx, int dy, int dz) {
            return ((dx + 1) * 3 + dz + 1) * 4 + dy + 1;
        }
    }

    private static final class LiveAccess implements Access {
        private final ServerWorld world;
        private final BlockPos.Mutable pos = new BlockPos.Mutable();
        private int cx, cz;
        private boolean cached;
        private WorldChunk chunk;

        LiveAccess(ServerWorld world) { this.world = Objects.requireNonNull(world); }

        @Override public boolean begin() {
            if (Thread.currentThread() != world.getServer().getThread()) return false;
            cached = false;
            chunk = null;
            return true;
        }

        @Override public byte read(int x, int y, int z) {
            if (y < world.getBottomY() || y >= world.getTopY()) return UNKNOWN;
            var border = world.getWorldBorder();
            if (x < border.getBoundWest() || (double) x + 1 > border.getBoundEast() ||
                    z < border.getBoundNorth() || (double) z + 1 > border.getBoundSouth()) return UNKNOWN;
            int newX = x >> 4, newZ = z >> 4;
            if (!cached || cx != newX || cz != newZ) {
                cx = newX;
                cz = newZ;
                // 1.20.1 concrete ServerChunkManager#getWorldChunk uses getNow on the
                // existing holder FULL future; it does not add a ticket or wait/load.
                chunk = world.getChunkManager().getWorldChunk(cx, cz);
                if (chunk != null && chunk.getLevelType() != ChunkLevelType.ENTITY_TICKING) chunk = null;
                cached = true;
            }
            if (chunk == null) return UNKNOWN;
            return VanillaKinds.classify(chunk.getBlockState(pos.set(x, y, z)));
        }

        @Override public void end() {
            cached = false;
            chunk = null;
        }
    }

    /**
     * Explicit allow-list of ordinary static, dry terrain (no collision method on arbitrary
     * blocks, dynamic block classes, tags containing added blocks, nor guessed material type).
     */
    private static final class VanillaKinds {
        private static final Set<Block> SOLIDS = Set.of(
                Blocks.STONE, Blocks.SMOOTH_STONE, Blocks.COBBLESTONE, Blocks.MOSSY_COBBLESTONE,
                Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.CRACKED_STONE_BRICKS,
                Blocks.CHISELED_STONE_BRICKS, Blocks.GRANITE, Blocks.POLISHED_GRANITE,
                Blocks.DIORITE, Blocks.POLISHED_DIORITE, Blocks.ANDESITE, Blocks.POLISHED_ANDESITE,
                Blocks.DEEPSLATE, Blocks.COBBLED_DEEPSLATE, Blocks.BEDROCK,
                Blocks.GRASS_BLOCK, Blocks.DIRT, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT,
                Blocks.SANDSTONE, Blocks.CUT_SANDSTONE, Blocks.SMOOTH_SANDSTONE,
                Blocks.RED_SANDSTONE, Blocks.CUT_RED_SANDSTONE, Blocks.SMOOTH_RED_SANDSTONE,
                Blocks.OAK_PLANKS, Blocks.SPRUCE_PLANKS, Blocks.BIRCH_PLANKS, Blocks.JUNGLE_PLANKS,
                Blocks.ACACIA_PLANKS, Blocks.DARK_OAK_PLANKS, Blocks.MANGROVE_PLANKS,
                Blocks.CHERRY_PLANKS, Blocks.BAMBOO_PLANKS, Blocks.CRIMSON_PLANKS, Blocks.WARPED_PLANKS,
                Blocks.OAK_LOG, Blocks.SPRUCE_LOG, Blocks.BIRCH_LOG, Blocks.JUNGLE_LOG,
                Blocks.ACACIA_LOG, Blocks.DARK_OAK_LOG, Blocks.MANGROVE_LOG, Blocks.CHERRY_LOG,
                Blocks.BRICKS, Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN, Blocks.NETHERRACK,
                Blocks.END_STONE, Blocks.BLACKSTONE, Blocks.POLISHED_BLACKSTONE);

        private static byte classify(BlockState state) {
            if (!state.getFluidState().isEmpty()) return UNKNOWN;
            if (state.isOf(Blocks.AIR) || state.isOf(Blocks.CAVE_AIR)) return AIR;
            return SOLIDS.contains(state.getBlock()) ? SOLID : UNKNOWN;
        }
    }
}
