package com.mentality.tacticalflow.performance;

import com.mentality.tacticalflow.TacticalFlow;
import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.diagnostics.Capture.FallbackReason;
import com.mentality.tacticalflow.graph.WalkGraph;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.LandPathNodeMaker;
import net.minecraft.entity.ai.pathing.MobNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNode;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Opt-in, server-thread-only integration for Vanilla melee searches. A shared field supplies
 * fresh Path nodes, never a shared Path. The Vanilla navigator remains responsible for target
 * resolution, existing-path reuse, path following, adjustment/recalculation and combat.
 */
public final class PerformanceRouter {
    static final int MAX_TARGETS = 4;
    static final int MAX_BUILD_JOBS = 2;
    static final int BUILD_UNITS_PER_TICK = 1536;
    static final int ROUTE_UNITS_PER_TICK = 4096;
    static final int MAX_ROUTE_ATTEMPTS_PER_TICK = 128;
    static final int BUILD_SLICE = 128;
    static final long BUILD_SOFT_NS = 2_000_000L, ROUTE_SOFT_NS = 2_000_000L;
    static final int IDLE_TTL = 120, BUILD_TTL = 100, GEOMETRY_TTL = 600, FAILED_TTL = 40;
    static final int GOAL_FRESHNESS = 16;
    static final int REUSE_RADIUS = TerrainSnapshot.RADIUS - 8;

    private record Key(ServerWorld world, ServerPlayerEntity player) {}
    private static volatile State active; // null when off; no retained server on shutdown.
    private PerformanceRouter() {}

    private static final class State {
        final MinecraftServer server;
        final Thread owner;
        final TargetCache<Key,BlockPos,Job> cache =
            new TargetCache<>(MAX_TARGETS, MAX_BUILD_JOBS, IDLE_TTL, BUILD_TTL, GEOMETRY_TTL, FAILED_TTL);
        final TickBudget routes = new TickBudget(ROUTE_UNITS_PER_TICK);
        long tick, routeNanos;
        int attempts, buildCursor;
        boolean warned;
        Scope scope;
        State(MinecraftServer server) { this.server = server; owner = Thread.currentThread(); }
    }

    private static final class Job {
        TerrainSnapshot.Builder builder;
        TerrainSnapshot snapshot;
        final ExactGoalField<BlockPos,TerrainSnapshot.FlatField> goals = new ExactGoalField<>();
        Job(ServerWorld world, BlockPos center) { builder = new TerrainSnapshot.Builder(world, center); }

        // Geometry is immutable after publication, independent of any exact goal. A moving target
        // does not restart this sampling stage until it leaves the retained region.
        int stepGeometry(int limit) {
            long before = builder.workDone();
            var status = builder.step(limit);
            int used = Math.toIntExact(builder.workDone() - before);
            if (status != TerrainSnapshot.Status.RUNNING) {
                snapshot = builder.completedSnapshot().orElse(null);
                builder = null;
            }
            return used;
        }
    }

    public static boolean canChangeMode(MinecraftServer server){
        State s=active;return server.isOnThread()&&!Diagnostics.isCapturing(server)&&
            (s==null||s.server==server&&s.owner==Thread.currentThread());
    }
    public static boolean setEnabled(MinecraftServer server, boolean enabled) {
        if (!server.isOnThread() || (enabled != isEnabled(server) && Diagnostics.isCapturing(server))) return false;
        State s = active;
        if (enabled) {
            // Combined explicitly starts Performance first, then opts Tactical
            // into sharing. Do not silently activate both through the old setter.
            if(TacticalRouter.isEnabled(server)&&!isEnabled(server))return false;
            if (s == null) active = new State(server);
            else if (s.server != server) return false;
        } else if (s != null) {
            if (s.server != server) return false;
            active = null;
        }
        return true;
    }
    public static boolean isEnabled(MinecraftServer server) {
        State s = active;
        return s != null && s.server == server;
    }
    public static String status(MinecraftServer server) {
        State s = active;
        if (s == null || s.server != server) return "Performance OFF (Vanilla navigation)";
        if (s.owner != Thread.currentThread()) return "Performance ON";
        int partial = 0, readyFields = 0;
        for (Key key : s.cache.keys()) {
            var slot = s.cache.get(key);
            if (slot.phase != TargetCache.Phase.READY || !grounded(key.player)) continue;
            var field = slot.value.goals.forGoal(key.player.getBlockPos());
            if (field != null) {
                if (field.isComplete()) readyFields++;
                else partial++;
            }
        }
        return "Performance ON; targets=" + s.cache.size() + "/" + MAX_TARGETS +
            ", geometry building=" + s.cache.building() + "/" + MAX_BUILD_JOBS +
            ", geometry ready=" + s.cache.ready() + ", exact fields partial=" + partial +
            ", exact fields complete=" + readyFields;
    }
    public static void onShutdown(MinecraftServer server) {
        State s = active;
        if (s != null && s.server == server) active = null;
    }

    private static boolean sameRegion(BlockPos center, BlockPos current, int radius) {
        return center.getY() == current.getY()
            && Math.abs((long)center.getX()-current.getX()) <= radius
            && Math.abs((long)center.getZ()-current.getZ()) <= radius;
    }
    static boolean reusableRegion(BlockPos center, BlockPos current) {
        return sameRegion(center,current,REUSE_RADIUS);
    }

    /** At server tick HEAD, after the diagnostics timer starts. No world-global scan. */
    public static void tick(MinecraftServer server) {
        State s = active;
        if (s == null || s.server != server || s.owner != Thread.currentThread()) return;
        s.tick++;
        s.routes.reset();
        s.attempts = 0;
        s.routeNanos = 0;
        s.cache.prune(s.tick, key -> {
            var slot = s.cache.get(key);
            // Connection/dimension/faction-like target validity really invalidates the slot.
            // Temporary airborne/water/vehicle state forbids a shared path, not cached geometry.
            if (!validIdentity(key.player, key.world)) return false;
            BlockPos now = key.player.getBlockPos();
            if (grounded(key.player) && !sameRegion(slot.anchor,now,TerrainSnapshot.RADIUS)) {
                obsoleteOnRegionMove(slot,now);
                return false;
            }
            return true;
        });

        long buildStart = System.nanoTime();
        // Demonstrated recent demand only. At most two geometry snapshots in progress.
        for (Key key : s.cache.keys()) {
            if (s.cache.building() == MAX_BUILD_JOBS || System.nanoTime() - buildStart >= BUILD_SOFT_NS) break;
            var slot = s.cache.get(key);
            if (slot.phase != TargetCache.Phase.OBSERVING || !slot.demand ||
                s.tick - slot.lastSeen > GOAL_FRESHNESS || !grounded(key.player) ||
                !reusableRegion(slot.anchor,key.player.getBlockPos())) continue;
            long time = System.nanoTime();
            try {
                if (s.cache.start(slot, new Job(key.world, slot.anchor), s.tick))
                    Diagnostics.flowGeometryStarted();
            } catch (RuntimeException e) {
                s.cache.fail(slot, s.tick);
                warn(s, e);
            } finally { Diagnostics.flowBuildWork(0, System.nanoTime() - time); }
        }

        // A root is generated only after an actual scoped pathfinder request for that exact
        // block, still current on this tick. Moving without useful pursuit demand costs no BFS.
        // Old exact fields may be paused temporarily, never used for a different root.
        for (Key key : s.cache.keys()) {
            if (System.nanoTime() - buildStart >= BUILD_SOFT_NS) break;
            var slot = s.cache.get(key);
            if (slot.phase != TargetCache.Phase.READY || !grounded(key.player)) continue;
            BlockPos root = key.player.getBlockPos().toImmutable();
            if (!slot.recentlyRequested(root,s.tick,GOAL_FRESHNESS) || !reusableRegion(slot.anchor,root)) continue;
            Job job = slot.value;
            if (job.goals.matches(root)) continue;
            long time = System.nanoTime();
            try {
                var field = job.snapshot.newField(root);
                var change = job.goals.replace(root,field,TerrainSnapshot.FlatField::isComplete);
                if (change.obsolete()) Diagnostics.flowGoalObsolete();
                if (field != null) {
                    Diagnostics.flowBuildStarted();
                    if (change.reused()) Diagnostics.flowGeometryReused();
                }
            } catch (RuntimeException e) {
                // A failed exact root should not poison unrelated terrain, or repeat every tick.
                if (!job.goals.matches(root)) {
                    var change = job.goals.replace(root,null,TerrainSnapshot.FlatField::isComplete);
                    if (change.obsolete()) Diagnostics.flowGoalObsolete();
                } else job.goals.fail();
                warn(s,e);
            } finally { Diagnostics.flowBuildWork(0,System.nanoTime()-time); }
        }

        // Fields get their own jobs sharing the same global operation/time budgets as terrain.
        // A field with finalized near-root nodes can serve those nodes before the queue is empty.
        var jobs = new ArrayList<Key>(MAX_TARGETS);
        for (Key key : s.cache.keys()) {
            var slot = s.cache.get(key);
            if (slot.phase != TargetCache.Phase.READY || !grounded(key.player)) continue;
            BlockPos goal = key.player.getBlockPos();
            var field = slot.value.goals.forGoal(goal);
            if (field != null && !field.isComplete() &&
                slot.recentlyRequested(goal,s.tick,GOAL_FRESHNESS)) jobs.add(key);
        }
        for (Key key : s.cache.keys())
            if (s.cache.get(key).phase == TargetCache.Phase.BUILDING) jobs.add(key);
        if (jobs.isEmpty()) return;
        int cursor = Math.floorMod(s.buildCursor++, jobs.size());
        int remaining = BUILD_UNITS_PER_TICK;
        while (!jobs.isEmpty() && remaining > 0 && System.nanoTime() - buildStart < BUILD_SOFT_NS) {
            Key key = jobs.get(cursor);
            var slot = s.cache.get(key);
            int share = Math.min(BUILD_SLICE, remaining);
            long time = System.nanoTime();
            int used = 0;
            boolean terminal = false;
            boolean geometry = slot.phase == TargetCache.Phase.BUILDING;
            try {
                if (geometry) {
                    used = slot.value.stepGeometry(share);
                    terminal = slot.value.builder == null;
                } else {
                    var field = slot.value.goals.forGoal(key.player.getBlockPos());
                    long before = field.workDone();
                    terminal = field.step(share);
                    used = Math.toIntExact(field.workDone() - before);
                }
                if (used < 0 || used > share || (used == 0 && !terminal))
                    throw new IllegalStateException("Field build made invalid progress");
                if (terminal) {
                    if (geometry) {
                        if (slot.value.snapshot != null) {
                            s.cache.complete(slot,s.tick);
                            Diagnostics.flowGeometryCompleted();
                        } else s.cache.fail(slot,s.tick);
                    } else Diagnostics.flowBuildCompleted();
                }
            } catch (RuntimeException e) {
                // Charge the allocated slice on interruption; keep exact unsupported root or
                // terrain failure cooldown to avoid repeating an exception for every zombie.
                used = share;
                terminal = true;
                if (geometry) s.cache.fail(slot,s.tick);
                else slot.value.goals.fail();
                warn(s,e);
            } finally {
                remaining -= used;
                Diagnostics.flowBuildWork(used,System.nanoTime() - time);
            }
            if (terminal) {
                jobs.remove(cursor);
                if (cursor >= jobs.size()) cursor = 0;
            } else cursor = (cursor + 1) % jobs.size();
        }
    }

    private static void obsoleteOnRegionMove(TargetCache.Slot<BlockPos,Job> slot, BlockPos now) {
        if (slot.phase != TargetCache.Phase.READY || slot.value.goals.matches(now)) return;
        if (slot.value.goals.hasUnfinished(TerrainSnapshot.FlatField::isComplete)) Diagnostics.flowGoalObsolete();
    }

    /** Only the two exact vanilla melee goal invocation sites create this synchronous scope. */
    public static final class Scope {
        final MobEntity mob;
        final ServerPlayerEntity target;
        boolean considered;
        FallbackReason reason = FallbackReason.UNSUPPORTED;
        Scope(MobEntity mob, ServerPlayerEntity target) { this.mob = mob; this.target = target; }
    }

    public static Scope enter(PathAwareEntity mob, EntityNavigation nav, Entity target) {
        State s = active;
        if (s == null || s.owner != Thread.currentThread() || s.scope != null ||
            mob.getServer() != s.server || mob.getClass() != ZombieEntity.class ||
            mob.getType() != EntityType.ZOMBIE || mob.isBaby() ||
            nav != mob.getNavigation() || nav.getClass() != MobNavigation.class ||
            !(target instanceof ServerPlayerEntity player) || mob.getTarget() != player) return null;
        return s.scope = new Scope(mob, player);
    }

    public static void exit(Scope scope) {
        if (scope == null) return;
        State s = active;
        if (s != null && s.scope == scope) s.scope = null;
    }

    /**
     * Called at the actual low-level pathfinder HEAD, *after* Vanilla's validity and path-reuse
     * checks. Null leaves the entire original calculation intact. No client, health or combat
     * state is changed. Each invocation validates live geometry before accepting a field path.
     */
    public static Path tryPath(MobEntity mob, Set<BlockPos> targets, float followRange,
                               int distance, float rangeMultiplier) {
        State s = active;
        // Defensive guard in addition to the HEAD hook. A nested Tactical
        // waypoint search is never a direct shared-field request.
        if (s == null || s.owner != Thread.currentThread() || TacticalRouter.speculative()) return null;
        Scope scope = s.scope;
        if (scope == null || scope.mob != mob || scope.considered) return null;
        scope.considered = true;
        long startTime = System.nanoTime();
        Path chosen = null;
        try {
            if (s.attempts >= MAX_ROUTE_ATTEMPTS_PER_TICK || s.routeNanos >= ROUTE_SOFT_NS)
                return reject(scope,FallbackReason.BUDGET);
            s.attempts++;
            chosen = path(s, (ZombieEntity)mob, scope, targets, followRange, distance, rangeMultiplier);
            return chosen;
        } catch (RuntimeException e) {
            warn(s, e);
            return reject(scope,FallbackReason.ERROR);
        } finally {
            long elapsed = System.nanoTime() - startTime;
            s.routeNanos += elapsed;
            if (chosen == null) Diagnostics.flowFallback(elapsed,scope.reason);
            else Diagnostics.flowHit(elapsed); // The shared solver supplied a Path, not a gameplay success verdict.
        }
    }

    private static boolean grounded(Entity e) {
        return e.isAlive() && !e.isRemoved() && e.isOnGround() && !e.hasVehicle() && !e.hasPassengers()
            && !e.isTouchingWater() && !e.isInLava() && !e.isSwimming()
            && Math.abs(e.getY() - e.getBlockPos().getY()) < 0.0001;
    }
    private static boolean validIdentity(ServerPlayerEntity p, ServerWorld w) {
        // Current connection instance, dimension and status; never retain an old player on relog.
        return p.getServerWorld() == w && w.getServer().getPlayerManager().getPlayer(p.getUuid()) == p
            && p.isAlive() && !p.isRemoved() && !p.isCreative() && !p.isSpectator();
    }

    private static Path reject(Scope scope,FallbackReason reason) { scope.reason = reason; return null; }
    private static Path path(State s, ZombieEntity zombie, Scope scope,
                             Set<BlockPos> targets, float range, int distance, float multiplier) {
        ServerPlayerEntity target = scope.target;
        if (!(zombie.getWorld() instanceof ServerWorld world) || !validIdentity(target,world) || !grounded(target) ||
            zombie.getTarget() != target || !grounded(zombie) || zombie.canBreakDoors() || zombie.isConvertingInWater() ||
            Float.compare(zombie.getWidth(), 0.6F) != 0 || Float.compare(zombie.getHeight(), 1.95F) != 0 ||
            Float.compare(zombie.getStepHeight(), 0.6F) != 0 ||
            !Float.isFinite(range) || range < 3 || multiplier != 1F || (distance != 0 && distance != 1))
            return reject(scope,FallbackReason.UNSUPPORTED);
        var maker = zombie.getNavigation().getNodeMaker();
        if (maker.getClass() != LandPathNodeMaker.class || !maker.canEnterOpenDoors() || maker.canOpenDoors() ||
            maker.canSwim() || maker.canWalkOverFences() ||
            zombie.getPathfindingPenalty(PathNodeType.WALKABLE) != PathNodeType.WALKABLE.getDefaultPenalty())
            return reject(scope,FallbackReason.UNSUPPORTED);
        BlockPos endpoint = target.getBlockPos().toImmutable();
        if (targets.size() != 1 || !targets.contains(endpoint)) return reject(scope,FallbackReason.TARGET_OR_RANGE);
        BlockPos start = zombie.getBlockPos();
        // Vanilla follow range remains the upper bound; avoid starting shared work for nearby
        // melee or actors far beyond this bounded snapshot.
        long dx = (long)start.getX()-endpoint.getX(), dy = (long)start.getY()-endpoint.getY(),
            dz = (long)start.getZ()-endpoint.getZ();
        if (Math.abs(dx) > TerrainSnapshot.RADIUS || dy != 0 || Math.abs(dz) > TerrainSnapshot.RADIUS ||
            dx*dx + dy*dy + dz*dz > (double)range*range ||
            Math.abs(dx)+Math.abs(dy)+Math.abs(dz) < 3) return reject(scope,FallbackReason.TARGET_OR_RANGE);
        Key key = new Key(world,target);
        var previous = s.cache.get(key);
        if (previous != null && !reusableRegion(previous.anchor,endpoint)) obsoleteOnRegionMove(previous,endpoint);
        var slot = s.cache.observeRegion(key,endpoint,zombie.getId(),s.tick,PerformanceRouter::reusableRegion);
        if (slot == null) return reject(scope,FallbackReason.BUDGET);
        if (slot.phase != TargetCache.Phase.READY) return reject(scope,FallbackReason.WAITING);
        Job job = slot.value;
        if (!job.snapshot.covers(start)) return reject(scope,FallbackReason.TARGET_OR_RANGE);
        if (!job.snapshot.contains(start) || !job.snapshot.contains(endpoint))
            return reject(scope,FallbackReason.NO_ROUTE);
        if (!job.goals.matches(endpoint)) return reject(scope,FallbackReason.WAITING);
        var field = job.goals.forGoal(endpoint);
        if (field == null) return reject(scope,FallbackReason.NO_ROUTE);
        WalkGraph.Cell from = TerrainSnapshot.cell(start);
        var cost = field.costFrom(from);
        if (cost.isEmpty()) return reject(scope,field.isComplete() ? FallbackReason.NO_ROUTE : FallbackReason.WAITING);
        int nodes = FieldRoute.exactNodes(cost,range);
        if (nodes == 0) return reject(scope,FallbackReason.NO_ROUTE);
        // Reserve exact known chain length and complete live-read allowance BEFORE allocating
        // or extracting. Unreached/unsupported paths do not consume O(route) work.
        if (!FieldRoute.reserve(s.routes,nodes)) return reject(scope,FallbackReason.BUDGET);
        List<WalkGraph.Cell> route = FieldRoute.extractReserved(field,from,TerrainSnapshot.cell(endpoint),nodes);
        if (route.isEmpty()) return reject(scope,FallbackReason.NO_ROUTE);
        // The builder spans ticks; snapshot may mix earlier/later states. Only live, loaded,
        // conservative validation of the *whole* sequence permits a hit. Reject a stale field
        // after the first invalid route to avoid charging many mobs for the same stale terrain.
        if (!TerrainSnapshot.validateRoute(world, route)) {
            s.cache.fail(slot, s.tick);
            return reject(scope,FallbackReason.VALIDATION);
        }
        if (!target.getBlockPos().equals(endpoint)) return reject(scope,FallbackReason.TARGET_OR_RANGE);
        int length = route.size() - distance; // Vanilla repath allows one Manhattan block short.
        if (length < 2) return reject(scope,FallbackReason.NO_ROUTE);
        return makePath(route, endpoint, length);
    }

    /** Package-private so ownership and Vanilla path metadata can be tested directly. */
    static Path makePath(List<WalkGraph.Cell> route, BlockPos endpoint, int length) {
        var nodes = new ArrayList<PathNode>(length);
        for (int i = 0; i < length; i++) {
            var cell = route.get(i);
            PathNode node = new PathNode(cell.x(), cell.y(), cell.z());
            node.type = PathNodeType.WALKABLE;
            node.penalty = PathNodeType.WALKABLE.getDefaultPenalty();
            nodes.add(node);
        }
        return new Path(nodes, endpoint.toImmutable(), true);
    }

    private static void warn(State s, RuntimeException e) {
        if (!s.warned) {
            s.warned = true;
            TacticalFlow.LOG.warn("Shared path unavailable; retaining Vanilla navigation. First failure this mode activation:", e);
        }
    }
}
