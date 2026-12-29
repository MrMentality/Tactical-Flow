package com.mentality.tacticalflow.diagnostics;

import com.mentality.tacticalflow.TacticalFlow;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.ai.pathing.MobNavigation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** No world scans, write commands, client packets or movement changes. Bounded capture-local counters only. */
public final class Diagnostics {
    private record Active(MinecraftServer server, Thread thread, Capture data) {}
    private static volatile Active active;
    private static volatile boolean writing;
    private static volatile String last = "No report yet.";
    private Diagnostics() {}

    /** The caller supplies the actual locked runtime mode, not a filename-derived label. */
    public static String start(MinecraftServer server, int duration, int mode) {
        if (active != null || writing) return null;
        active = new Active(server, Thread.currentThread(), new Capture(duration, mode, 23));
        return "Capture armed for " + duration + " ticks; starts next tick.";
    }
    public static boolean isCapturing(MinecraftServer server) {
        Active a = active;
        return a != null && a.server == server;
    }
    public static String status() {
        Active a = active;
        return a == null ? (writing ? "Writing CSV..." : last) :
            ("Capturing: " + a.data.size() + "/" + a.data.limit() + " complete ticks.");
    }
    public static String stop(MinecraftServer server) {
        Active a = active;
        if (a == null || a.server != server) return "No active capture.";
        a.data.stop();
        if (a.data.done()) finish(a);
        return "Capture stopping after the current complete tick.";
    }
    public static void onShutdown(MinecraftServer server) {
        Active a = active;
        if (a != null && a.server == server) {
            a.data.shutdown();
            finish(a);
        }
    }
    public static void beginTick(MinecraftServer server) {
        Active a = active;
        if (a != null && a.server == server) a.data.beginTick(System.nanoTime());
    }
    public static void endTick(MinecraftServer server) {
        Active a = active;
        if (a == null || a.server != server) return;
        a.data.finishTick(System.nanoTime());
        if (a.data.done()) finish(a);
    }
    private static Capture local() {
        Active a = active;
        return a != null && a.thread == Thread.currentThread() && a.data.isOpen() ? a.data : null;
    }
    private static boolean eligible(PathAwareEntity mob) {
        return mob.getType() == EntityType.ZOMBIE && !mob.isBaby()
            && mob.getTarget() instanceof ServerPlayerEntity
            && mob.getNavigation().getClass() == MobNavigation.class;
    }
    private static boolean eligiblePlayer(ServerPlayerEntity player) {
        return player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    public static Capture.Sector sector(double dx, double dz, double playerYaw) {
        return Capture.sector(dx, dz, playerYaw);
    }
    public static Capture.Sector sector(ServerPlayerEntity target, BlockPos waypoint) {
        return sector(waypoint.getX() + 0.5 - target.getX(), waypoint.getZ() + 0.5 - target.getZ(), target.getYaw());
    }
    public static void goalTick(PathAwareEntity mob) {
        Capture c = local();
        if (c == null || !eligible(mob)) return;
        c.goalTick(); // keep previous eligible-goal semantics unchanged
        ServerPlayerEntity player = (ServerPlayerEntity)mob.getTarget();
        if (!eligiblePlayer(player)) return;
        double dx = mob.getX()-player.getX(), dz = mob.getZ()-player.getZ();
        double dy = Math.abs(mob.getY()-player.getY()), squared = dx*dx + dz*dz;
        if (dy <= 2 && squared <= 36) {
            c.approachSample(mob.getId(), player.getId(), sector(dx,dz,player.getYaw()), dy <= 1 && squared <= 6.25);
            c.approachTargetGround(player.isOnGround());
        }
    }
    public static void tacticalTargetAssessment(Capture.TargetAssessment assessment) {
        Capture c = local(); if (c != null) c.tacticalTargetAssessment(assessment);
    }
    public static void tacticalLowAirborneReturned() {
        Capture c=local(); if(c!=null)c.tacticalLowAirborneReturned();
    }
    public static void tacticalMeasuredOccupancyUsed() {
        Capture c=local(); if(c!=null)c.tacticalMeasuredOccupancyUsed();
    }
    public static void tacticalAccepted(Capture.Kind kind, Capture.Sector selectedSector, long elapsedNs) {
        Capture c = local(); if (c != null) c.tacticalAccepted(kind, selectedSector, elapsedNs);
    }
    public static void tacticalFallback(Capture.Kind kind, Capture.TacticalFallback reason,
                                        Capture.TacticalUnsupported detail, long elapsedNs) {
        Capture c = local(); if (c != null) c.tacticalFallback(kind, reason, detail, elapsedNs);
    }
    public static void tacticalInstalled(Capture.Kind kind, Capture.Sector selectedSector) {
        Capture c = local(); if (c != null) c.tacticalInstalled(kind, selectedSector);
    }
    public static void tacticalHeld(Capture.Sector selectedSector, boolean advanced) {
        Capture c = local(); if (c != null) c.tacticalHeld(selectedSector, advanced);
    }
    public static void tacticalWaypointPassed(Capture.Sector selectedSector) {
        Capture c = local(); if (c != null) c.tacticalWaypointPassed(selectedSector);
    }
    public static void tacticalPressureDirect() {
        Capture c = local(); if (c != null) c.tacticalPressureDirect();
    }
    public static void tacticalSpliceReturned() {
        Capture c = local(); if (c != null) c.tacticalSpliceReturned();
    }
    public static void tacticalSpeculativeReturned() {
        Capture c = local(); if (c != null) c.tacticalSpeculativeReturned();
    }
    public static void tacticalCachedRequest(Capture.Kind kind) {
        Capture c = local(); if (c != null) c.tacticalCachedRequest(kind);
    }
    public static void tacticalCrowdObserved(Capture.CrowdSource source,int inspected,int nearby,boolean blocked,boolean truncated,long elapsedNs) {
        Capture c=local(); if(c!=null)c.tacticalCrowdObserved(source,inspected,nearby,blocked,truncated,elapsedNs);
    }
    public static void tacticalCloseRerouteRequired(Capture.Kind kind) {
        Capture c=local(); if(c!=null)c.tacticalCloseRerouteRequired(kind);
    }
    public static void tacticalCloseRerouteCost(Capture.Kind kind,long elapsedNs) {
        Capture c=local(); if(c!=null)c.tacticalCloseRerouteCost(kind,elapsedNs);
    }
    public static void tacticalPressureOverride(Capture.Kind kind) {
        Capture c=local(); if(c!=null)c.tacticalPressureOverride(kind);
    }
    public static void tacticalCloseBypassReturned(Capture.Kind kind) {
        Capture c=local(); if(c!=null)c.tacticalCloseBypassReturned(kind);
    }
    public static void tacticalCloseBypassInstalled() {
        Capture c=local(); if(c!=null)c.tacticalCloseBypassInstalled();
    }
    public static void tacticalCloseBypassHeld(boolean advanced) {
        Capture c=local(); if(c!=null)c.tacticalCloseBypassHeld(advanced);
    }
    public static void tacticalRouteKept(Capture.Kind kind,boolean closeBypass) {
        Capture c=local(); if(c!=null)c.tacticalRouteKept(kind,closeBypass);
    }
    public static void tacticalRouteRetargeted(Capture.Kind kind) {
        Capture c=local(); if(c!=null)c.tacticalRouteRetargeted(kind);
    }
    public static void tacticalRouteRetired(Capture.RouteRetireReason reason,boolean closeBypass) {
        Capture c=local(); if(c!=null)c.tacticalRouteRetired(reason,closeBypass);
    }
    public static void tacticalCloseSkip(Capture.Kind kind,Capture.CloseSkip reason) {
        Capture c=local(); if(c!=null)c.tacticalCloseSkip(kind,reason);
    }
    /** Sample bearing before Vanilla tryAttack can move or kill either actor. Null means no observation. */
    public static Capture.Sector beforeAttack(PathAwareEntity mob, Entity target) {
        Capture c = local();
        if (c == null || !eligible(mob) || mob.getTarget() != target ||
                !(target instanceof ServerPlayerEntity player) || !eligiblePlayer(player)) return null;
        return sector(mob.getX()-player.getX(), mob.getZ()-player.getZ(), player.getYaw());
    }
    public static void attackResult(PathAwareEntity mob, Entity target, Capture.Sector observedSector, boolean success) {
        Capture c = local();
        if (c == null || observedSector == null) return;
        c.attackResult(mob.getId(), target.getId(), observedSector, success);
    }
    public static void requestStart(PathAwareEntity mob, Capture.Kind k) {
        Capture c = local();
        if (c != null && eligible(mob)) c.beginRequest(k, mob, System.nanoTime());
    }
    public static void requestEnd(PathAwareEntity mob, Capture.Kind k) {
        Capture c = local();
        if (c != null && c.tracking(k, mob)) c.finishRequest(k, mob, System.nanoTime());
    }
    public static void searchStart(MobEntity mob) {
        Capture c = local();
        if (c != null && c.matchesActor(mob)) c.beginSearch(mob,System.nanoTime(),c.combinedOpen()&&TacticalRouter.speculative());
    }
    public static void searchEnd(MobEntity mob) {
        Capture c = local();
        if (c != null && c.matchesActor(mob)) c.finishSearch(mob, System.nanoTime());
    }
    public static boolean isRecording() { return local() != null; }
    public static Object combinedEpoch(){Capture c=local();return c!=null&&c.combinedOpen()?c.combinedEpoch():null;}
    public static void combined(Capture.CombinedEvent event){Capture c=local();if(c!=null)c.combined(event);}
    public static void flowHit(long elapsedNs) {
        Capture c = local(); if (c != null) c.flowRoute(true, elapsedNs);
    }
    public static void flowFallback(long elapsedNs) {
        flowFallback(elapsedNs, Capture.FallbackReason.UNSUPPORTED);
    }
    public static void flowFallback(long elapsedNs, Capture.FallbackReason reason) {
        Capture c = local(); if (c != null) c.flowRoute(false, elapsedNs, reason);
    }
    public static void flowGeometryStarted() {
        Capture c = local(); if (c != null) c.flowGeometryStarted();
    }
    public static void flowGeometryCompleted() {
        Capture c = local(); if (c != null) c.flowGeometryCompleted();
    }
    public static void flowGeometryReused() {
        Capture c = local(); if (c != null) c.flowGeometryReused();
    }
    public static void flowGoalObsolete() {
        Capture c = local(); if (c != null) c.flowGoalObsolete();
    }
    public static void flowBuildStarted() {
        Capture c = local(); if (c != null) c.flowBuildStarted();
    }
    public static void flowBuildCompleted() {
        Capture c = local(); if (c != null) c.flowBuildCompleted();
    }
    public static void flowBuildWork(int units, long elapsedNs) {
        Capture c = local(); if (c != null) c.flowBuildWork(units, elapsedNs);
    }
    /** At most one immutable capture is in flight. All file IO happens off the server tick. */
    private static void finish(Active a) {
        writing = true;
        active = null;
        Capture data = a.data; // never retain the MinecraftServer on the writer thread
        Path dir = FabricLoader.getInstance().getGameDir().resolve("tacticalflow-reports");
        Thread writer = new Thread(() -> {
            Path tmp = null;
            try {
                Files.createDirectories(dir);
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid report directory");
                String prefix = switch (data.mode()) { case 1 -> "performance-"; case 2 -> "tactical-"; case 3 -> "combined-"; default -> "baseline-"; };
                Path target = dir.resolve(prefix + UUID.randomUUID() + ".csv");
                tmp = Files.createTempFile(dir, ".capture-", ".tmp");
                try (var out = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) { data.writeCsv(out); }
                try { Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException e) { Files.move(tmp, target); }
                last = "Saved " + data.size() + " ticks: tacticalflow-reports/" + target.getFileName();
                TacticalFlow.LOG.info(last);
            } catch (Exception e) {
                last = "Failed to write capture; check the server log.";
                TacticalFlow.LOG.error(last, e);
            } finally {
                if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
                writing = false;
            }
        }, "Tactical Flow report");
        // Finish the final small write even if the server is already stopping.
        writer.setDaemon(false);
        writer.start();
    }
}
