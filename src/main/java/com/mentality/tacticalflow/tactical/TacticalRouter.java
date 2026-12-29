package com.mentality.tacticalflow.tactical;

import com.mentality.tacticalflow.TacticalFlow;
import com.mentality.tacticalflow.diagnostics.Capture;
import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.graph.WalkGraph.Cell;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import com.mentality.tacticalflow.mixin.MobVisibilityCacheAccessor;
import com.mentality.tacticalflow.performance.TerrainSnapshot;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EntityPose;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.block.Blocks;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.LandPathNodeMaker;
import net.minecraft.entity.ai.pathing.MobNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNodeNavigator;
import net.minecraft.entity.ai.pathing.PathNodeType;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.mob.PathAwareEntity;
import net.minecraft.entity.mob.ZombieEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ChunkLevelType;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkCache;
import net.minecraft.world.chunk.WorldChunk;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Tactical alternatives only inside natural Vanilla melee requests. Keep exact original on failure. */
public final class TacticalRouter {
    static final int MAX_TARGETS=8,MAX_ACTORS=512,RESERVATION_TTL=40,COOLDOWN_TICKS=20;
    static final int MAX_ATTEMPTS_PER_TICK=32,MAX_SPECULATIVE_PER_TICK=8,MAX_CANDIDATES=3;
    static final int BLOCK_READS_PER_TICK=4096,MAX_NAVIGATOR_RANGE=1024;
    static final long SOFT_NS=2_000_000L;
    static final float MAX_FOLLOW_RANGE=64F;
    private record Key(ServerWorld world,ServerPlayerEntity player) {}
    static final int MAX_CROWD_SAMPLES_PER_TICK=512;
    private static final double CROWD_SAMPLE_RADIUS=CrowdMemory.RELEVANT_RADIUS+1.0;
    private static final long NO_RETARGET_LINEAGE=Long.MIN_VALUE;
    private record Candidate(int sector,BlockPos waypoint,List<List<Cell>> tails) {}
    private static final class RouteToken {
        final WeakReference<Path> path;
        final long pendingUntil;
        final Capture.Kind kind;
        final Capture.Sector sector;
        final int waypointIndex;
        int previousIndex;
        long lastHeldTick=Long.MIN_VALUE;
        final boolean closeBypass;
        final Object fieldEpoch; // capture-only origin, never attached to a native/cached successor
        final long createdTick,lineageStart;
        long lastProgressTick=Long.MIN_VALUE;
        double progressionX,progressionZ;
        boolean installed,passed,retired;
        RouteToken(Path path,long pendingUntil,Capture.Kind kind,Capture.Sector sector,int waypointIndex,
                   boolean closeBypass,Object fieldEpoch,long createdTick,long lineageStart,double x,double z) {
            this.path=new WeakReference<>(path);this.pendingUntil=pendingUntil;this.kind=kind;this.sector=sector;
            this.waypointIndex=waypointIndex;this.closeBypass=closeBypass;this.fieldEpoch=fieldEpoch;this.createdTick=createdTick;
            this.lineageStart=lineageStart;progressionX=x;progressionZ=z;previousIndex=path.getCurrentNodeIndex();
        }
    }
    private static volatile State active;
    private TacticalRouter() {}
    private static final class State {
        final MinecraftServer server;
        final Thread owner;
        final TacticalReservations<Key,UUID,RouteToken> reservations=new TacticalReservations<>(MAX_TARGETS,MAX_ACTORS,RESERVATION_TTL);
        final TacticalAdmission<UUID> admission=new TacticalAdmission<>(MAX_ACTORS,RESERVATION_TTL);
        final CrowdMemory<Key,UUID> crowd=new CrowdMemory<>(MAX_TARGETS,MAX_ACTORS);
        long tick,nanos;
        int attempts,speculative,reads,crowdSamples,crowdAssessments;
        boolean warned,crowdCapReported;
        Scope scope;
        State(MinecraftServer server){this.server=server;owner=Thread.currentThread();}
    }
    public static boolean canChangeMode(MinecraftServer server){
        State s=active;return server.isOnThread()&&!Diagnostics.isCapturing(server)&&
            (s==null||s.server==server&&s.owner==Thread.currentThread());
    }
    public static boolean setEnabled(MinecraftServer server,boolean enabled) {return setEnabled(server,enabled,false);}
    public static boolean setEnabled(MinecraftServer server,boolean enabled,boolean combined) {
        if(!server.isOnThread()||(enabled!=isEnabled(server)&&Diagnostics.isCapturing(server)))return false;
        State s=active;
        if(enabled){
            // Old standalone setter remains mutually exclusive. Only the
            // explicit Combined transition may enable Tactical beside Performance.
            if(PerformanceRouter.isEnabled(server)!=combined)return false;
            if(s==null)active=new State(server);
            else if(s.server!=server)return false;
        }else if(s!=null){if(s.server!=server)return false;active=null;}
        return true;
    }
    public static boolean isEnabled(MinecraftServer server){State s=active;return s!=null&&s.server==server;}
    public static String status(MinecraftServer server){
        State s=active;
        if(s==null||s.server!=server)return "Tactical OFF";
        if(s.owner!=Thread.currentThread())return "Tactical ON";
        return "Tactical ON; targets="+s.reservations.groupCount()+"/"+MAX_TARGETS+
            ", assigned="+s.reservations.assignedCount()+", actor records="+s.reservations.actorCount()+"/"+MAX_ACTORS+
            ", speculative this tick="+s.speculative+"/"+MAX_SPECULATIVE_PER_TICK+
            ", crowd records="+s.crowd.size()+"/"+MAX_ACTORS;
    }
    public static void onShutdown(MinecraftServer server){State s=active;if(s!=null&&s.server==server)active=null;}
    public static void tick(MinecraftServer server){
        State s=active;
        if(s==null||s.server!=server||s.owner!=Thread.currentThread())return;
        s.tick++;s.nanos=0;s.attempts=0;s.speculative=0;s.reads=0;s.crowdSamples=0;s.crowdAssessments=0;s.crowdCapReported=false;
        s.admission.beginTick(s.tick);
        s.crowd.beginTick(s.tick,key->validIdentity(key.player,key.world));
        s.reservations.prune(s.tick,key->validIdentity(key.player,key.world),
            (entry,expired)->reportRetired(entry,expired?Capture.RouteRetireReason.EXPIRED:Capture.RouteRetireReason.TARGET_INVALID));
    }
    public static boolean observing() {
        State s=active;return s!=null&&s.owner==Thread.currentThread();
    }
    private static void installed(RouteToken token){
        if(!token.installed){
            token.installed=true;Diagnostics.tacticalInstalled(token.kind,token.sector);
            if(token.closeBypass)Diagnostics.tacticalCloseBypassInstalled();
            if(fieldObserved(token))Diagnostics.combined(Capture.CombinedEvent.SHARED_OVERRIDE_INSTALLED);
        }
    }
    private static boolean fieldObserved(RouteToken token){
        return token.fieldEpoch!=null&&token.fieldEpoch==Diagnostics.combinedEpoch();
    }
    private static void reportRetired(TacticalReservations.Entry<Key,RouteToken> entry,Capture.RouteRetireReason reason) {
        RouteToken token=entry.token;
        if(token!=null&&!token.retired) {
            token.retired=true;
            if(token.installed)Diagnostics.tacticalRouteRetired(reason,token.closeBypass);
        }
    }
    private static void retire(State s,TacticalReservations.Entry<Key,RouteToken> entry,Capture.RouteRetireReason reason) {
        reportRetired(entry,reason);s.reservations.release(entry);
    }
    // Old one-argument hook remains disabled-safe for the extension's fixture tests.
    public static void observeGoalTick(PathAwareEntity mob){observeGoalTick(mob,Double.NaN);}
    /** Collect actual actor positions, then observe installed Path identity/index. Never re-path here. */
    public static void observeGoalTick(PathAwareEntity mob,double attackReachSq){
        State s=active;
        if(s==null||s.owner!=Thread.currentThread()||mob.getServer()!=s.server)return;
        UUID actor=mob.getUuid();
        if(mob.getClass()==ZombieEntity.class&&mob.getType()==EntityType.ZOMBIE&&!mob.isBaby()&&
            mob.getTarget() instanceof ServerPlayerEntity player&&mob.getWorld() instanceof ServerWorld world&&
            validIdentity(player,world)&&grounded(mob)&&sampleTargetOnPlane(player,mob.getBlockY())&&
            Float.compare(mob.getWidth(),0.6F)==0&&Float.compare(mob.getHeight(),1.95F)==0&&
            Double.isFinite(attackReachSq)&&attackReachSq>0&&
            Math.hypot(mob.getX()-player.getX(),mob.getZ()-player.getZ())<=CROWD_SAMPLE_RADIUS){
            long time=System.nanoTime();
            if(s.crowdSamples<MAX_CROWD_SAMPLES_PER_TICK) {
                s.crowdSamples++;
                var sample=s.crowd.observe(new Key(world,player),actor,mob.getX(),mob.getY(),mob.getZ(),
                    player.getX(),mob.getBlockY(),player.getZ());
                Diagnostics.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,1,sample.recorded()?1:0,false,sample.truncated(),System.nanoTime()-time);
            } else {
                s.crowd.markTruncated();
                if(!s.crowdCapReported){
                    s.crowdCapReported=true;
                    Diagnostics.tacticalCrowdObserved(Capture.CrowdSource.GOAL_TICK,0,0,false,true,System.nanoTime()-time);
                }
            }
        } else s.crowd.remove(actor);
        var entry=s.reservations.get(actor);
        if(entry==null)return;
        Key key=entry.key;
        if(mob.getWorld()!=key.world||mob.getTarget()!=key.player||!mob.isAlive()||!validIdentity(key.player,key.world)){
            reportRetired(entry,mob.getTarget()!=key.player?Capture.RouteRetireReason.TARGET_CHANGED:Capture.RouteRetireReason.TARGET_INVALID);
            s.reservations.remove(actor);return;
        }
        RouteToken token=entry.token;
        if(token==null)return;
        Path path=token.path.get();
        if(path!=null&&path==mob.getNavigation().getCurrentPath()){
            installed(token);
            int index=path.getCurrentNodeIndex();
            if(!token.passed&&index>token.waypointIndex){
                token.passed=true;Diagnostics.tacticalWaypointPassed(token.sector);s.reservations.vacate(entry);
            }
            if(path.isFinished()){retire(s,entry,Capture.RouteRetireReason.PATH_FINISHED);return;}
            if(token.lastHeldTick!=s.tick){
                token.lastHeldTick=s.tick;
                boolean advanced=index>token.previousIndex;
                if(advanced||Math.hypot(mob.getX()-token.progressionX,mob.getZ()-token.progressionZ)>=0.25){
                    token.lastProgressTick=s.tick;token.progressionX=mob.getX();token.progressionZ=mob.getZ();
                }
                Diagnostics.tacticalHeld(token.sector,advanced);
                if(token.closeBypass)Diagnostics.tacticalCloseBypassHeld(advanced);
                if(fieldObserved(token)){
                    Diagnostics.combined(Capture.CombinedEvent.SHARED_OVERRIDE_HELD);
                    if(advanced)Diagnostics.combined(Capture.CombinedEvent.SHARED_OVERRIDE_PROGRESS);
                }
                token.previousIndex=index;
            }
            entry.lastSeen=s.tick;
            // Do not discard an unfinished flank simply because it is close (<3.25).
            // Vacate only actual melee reach or waypoint pass; token continues to be observed.
            if(Double.isFinite(attackReachSq)&&mob.getSquaredDistanceToAttackPosOf(key.player)<=attackReachSq)
                s.reservations.vacate(entry);
        }else if(s.tick>token.pendingUntil)retire(s,entry,path==null?Capture.RouteRetireReason.EXPIRED:Capture.RouteRetireReason.PATH_REPLACED);
    }
    public static final class Scope {
        final MobEntity mob;final ServerPlayerEntity target;final Capture.Kind kind;
        final double attackReachSq;
        boolean considered,speculative,splice,pressure,closeRequired,closeBypass,retargeted,failed,lowAirborne;
        Object fieldEpoch;
        long closeStart,preCrowdStart;
        CrowdPolicy.Assessment preCrowd;
        CrowdMemory.View<UUID> preCrowdView;
        int failedSector=TacticalDecision.DIRECT;
        Path chosenPath;BlockPos waypoint;Capture.Sector reportedSector;
        int chosenSector=TacticalDecision.DIRECT,waypointIndex;
        TacticalReservations.Entry<Key,RouteToken> entry;
        Capture.TacticalFallback reason=Capture.TacticalFallback.UNSUPPORTED;
        Capture.TacticalUnsupported detail=Capture.TacticalUnsupported.OTHER;
        Scope(MobEntity m,ServerPlayerEntity p,Capture.Kind k,double reach){mob=m;target=p;kind=k;attackReachSq=reach;}
    }
    public static Scope enter(PathAwareEntity mob,EntityNavigation nav,Entity target,Capture.Kind kind){
        return enter(mob,nav,target,kind,Double.NaN);
    }
    public static Scope enter(PathAwareEntity mob,EntityNavigation nav,Entity target,Capture.Kind kind,double attackReachSq){
        State s=active;
        if(s==null||s.owner!=Thread.currentThread()||s.scope!=null||mob.getServer()!=s.server||
            mob.getClass()!=ZombieEntity.class||mob.getType()!=EntityType.ZOMBIE||mob.isBaby()||
            nav!=mob.getNavigation()||nav.getClass()!=MobNavigation.class||
            !(target instanceof ServerPlayerEntity player)||mob.getTarget()!=player)return null;
        return s.scope=new Scope(mob,player,kind,attackReachSq);
    }
    public static void exit(Scope scope,boolean accepted){
        if(scope==null)return;
        State s=active;
        if(s==null||s.scope!=scope)return;
        s.scope=null;
        if(scope.entry==null)return;
        if(scope.chosenPath!=null&&accepted){
            boolean nowInstalled=scope.mob.getNavigation().getCurrentPath()==scope.chosenPath;
            if(scope.kind==Capture.Kind.START||nowInstalled){
                reportRetired(scope.entry,Capture.RouteRetireReason.PATH_REPLACED);
                long pending=scope.kind==Capture.Kind.START?s.tick+2:s.tick;
                long lineage=scope.retargeted&&scope.entry.token!=null?
                    (scope.entry.token.lineageStart==NO_RETARGET_LINEAGE?s.tick:scope.entry.token.lineageStart):NO_RETARGET_LINEAGE;
                var token=new RouteToken(scope.chosenPath,pending,scope.kind,scope.reportedSector,scope.waypointIndex,
                    scope.closeBypass,scope.fieldEpoch,s.tick,lineage,scope.mob.getX(),scope.mob.getZ());
                s.reservations.accept(scope.entry,scope.chosenSector,token,s.tick);
                if(nowInstalled)installed(token);
                return;
            }
        }
        // Failed alternate search must not silently erase a route still actually followed.
        var old=scope.entry.token;
        if(old!=null&&old.path.get()!=null&&old.path.get()==scope.mob.getNavigation().getCurrentPath()&&!old.path.get().isFinished())
            return;
        reportRetired(scope.entry,Capture.RouteRetireReason.PATH_REPLACED);
        if(scope.failed)s.reservations.fail(scope.entry,scope.failedSector,s.tick,COOLDOWN_TICKS);
        else s.reservations.release(scope.entry);
    }
    private static void fail(Scope scope,int sector){scope.failed=true;scope.failedSector=sector;}
    public static boolean speculative(){State s=active;return s!=null&&s.owner==Thread.currentThread()&&s.scope!=null&&s.scope.speculative;}
    public static boolean combinedFor(MobEntity mob){
        State s=active;return s!=null&&s.owner==Thread.currentThread()&&mob.getServer()==s.server&&PerformanceRouter.isEnabled(s.server);
    }
    /** HEAD hit is not a native RETURN and may not have an exact Tactical scope
     * (Performance historically also accepts other ordinary melee-goal usages). */
    public static boolean canFieldHandoff(MobEntity mob){
        State s=active;return combinedFor(mob)&&s!=null&&s.scope!=null&&s.scope.mob==mob&&!s.scope.considered&&!s.scope.speculative;
    }
    /** Explicit handoff for a successful already live-validated fresh field Path.
     * This is not a cached-path request and never owns a speculative ChunkCache. */
    public static Path tryFieldAlternative(Path shared,MobEntity mob,Set<BlockPos> targets,
                                          float range,int distance,float multiplier,int navigatorRange){
        if(shared==null||!canFieldHandoff(mob))return null;
        return attempt(shared,null,mob,targets,range,distance,multiplier,navigatorRange,DirectOrigin.FIELD);
    }
    /** HEAD must return the very same supplied private field Path on any
     * Tactical rejection. A missing field remains a miss, never a new result. */
    public static Path finishFieldHandoff(Path shared,Path alternate){
        return shared==null?null:alternate!=null?alternate:shared;
    }
    /** Fresh native return: original complete direct result is already available. */
    public static Path tryAlternative(Path original,ChunkCache cache,MobEntity mob,Set<BlockPos> targets,
                                      float range,int distance,float multiplier,int navigatorRange){
        return attempt(original,cache,mob,targets,range,distance,multiplier,navigatorRange,DirectOrigin.NATIVE);
    }
    /** Only the actual Vanilla currentPath reuse branch; no new ChunkCache or native A*. */
    public static Path tryCachedAlternative(EntityNavigation nav,Path original,Set<BlockPos> targets,
                                            float range,int distance,float multiplier){
        State s=active;
        if(s==null||s.owner!=Thread.currentThread())return null;
        Scope scope=s.scope;
        if(scope==null||scope.speculative||scope.considered||scope.mob.getNavigation()!=nav||
            original==null||original!=nav.getCurrentPath()||original.isFinished())return null;
        var old=s.reservations.get(scope.mob.getUuid());
        if(old!=null&&old.token!=null&&old.token.path.get()==original){
            if(old.key.player!=scope.target||old.key.world!=scope.mob.getWorld()){
                reportRetired(old,Capture.RouteRetireReason.TARGET_CHANGED);
                s.reservations.remove(scope.mob.getUuid());
                return null;
            }
            installed(old.token);
            boolean blocked;
            try{blocked=provenHeldBlockage(s,scope,old.token);}
            catch(RuntimeException e){warn(s,e);blocked=false;}
            if(!blocked){
                Diagnostics.tacticalRouteKept(scope.kind,old.token.closeBypass);
                return null;
            }
            // Natural cache request with genuine observed stalled follower: the original
            // identity remains the fallback; only a validated short local bypass may replace it.
        }
        return attempt(original,null,scope.mob,targets,range,distance,multiplier,0,DirectOrigin.CACHED);
    }
    private static boolean provenHeldBlockage(State s,Scope scope,RouteToken token) {
        MobEntity mob=scope.mob;ServerPlayerEntity target=scope.target;
        if(s.attempts>=MAX_ATTEMPTS_PER_TICK||s.crowdAssessments>=MAX_ATTEMPTS_PER_TICK||s.nanos>=SOFT_NS||
            !Double.isFinite(scope.attackReachSq)||scope.attackReachSq<=0||
            (token.lastProgressTick!=Long.MIN_VALUE&&s.tick-token.lastProgressTick<3)||
            !(mob.getWorld() instanceof ServerWorld world)||!validIdentity(target,world)||mob.getTarget()!=target||
            !grounded(mob)||!sampleTargetOnPlane(target,mob.getBlockY())||sight(mob,target)<=0||
            Math.hypot(mob.getX()-target.getX(),mob.getZ()-target.getZ())>CrowdPolicy.MAX_CLOSE_DISTANCE)return false;
        double d=mob.getSquaredDistanceToAttackPosOf(target);
        if(!Double.isFinite(d)||d<=scope.attackReachSq)return false;
        long time=System.nanoTime();s.crowdAssessments++;
        var view=s.crowd.view(new Key(world,target),mob.getUuid(),mob.getX(),mob.getY(),mob.getZ(),target.getX(),mob.getBlockY(),target.getZ());
        var crowd=CrowdPolicy.assess(mob.getX(),mob.getZ(),target.getX(),target.getZ(),d,scope.attackReachSq,
            Math.abs(target.getY()-mob.getY()),view.points());
        boolean blocked=!view.truncated()&&view.stalled()&&crowd.eligible();
        long elapsed=System.nanoTime()-time;
        Diagnostics.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,view.inspected(),view.points().size(),
            blocked,view.truncated(),elapsed);
        if(blocked){scope.preCrowd=crowd;scope.preCrowdView=view;scope.preCrowdStart=time;return true;}
        s.nanos+=elapsed; // kept route still spent bounded crowd observation work
        return false;
    }
    private static Path attempt(Path original,ChunkCache cache,MobEntity mob,Set<BlockPos> targets,
                                float range,int distance,float multiplier,int navigatorRange,DirectOrigin origin){
        State s=active;
        if(s==null||s.owner!=Thread.currentThread())return null;
        Scope scope=s.scope;
        if(scope==null||scope.mob!=mob||scope.considered||scope.speculative)return null;
        scope.considered=true;
        if(origin.cached())Diagnostics.tacticalCachedRequest(scope.kind);
        long startTime=scope.preCrowd!=null?scope.preCrowdStart:System.nanoTime();Path choice=null;
        if(origin==DirectOrigin.FIELD)Diagnostics.combined(Capture.CombinedEvent.SHARED_HANDOFF);
        try{
            choice=choose(s,scope,original,cache,(ZombieEntity)mob,targets,range,distance,multiplier,navigatorRange,startTime,origin);
            return choice;
        }catch(RuntimeException e){
            if(scope.entry!=null)fail(scope,scope.chosenSector);
            warn(s,e);return reject(scope,Capture.TacticalFallback.ERROR);
        }finally{
            long elapsed=System.nanoTime()-startTime;s.nanos+=elapsed;
            s.admission.finish(mob.getUuid(),choice==null&&scope.reason==Capture.TacticalFallback.BUDGET);
            if(scope.closeRequired)Diagnostics.tacticalCloseRerouteCost(scope.kind,System.nanoTime()-scope.closeStart);
            if(choice==null){
                Diagnostics.tacticalFallback(scope.kind,scope.reason,scope.detail,elapsed);
                if(scope.pressure)Diagnostics.tacticalPressureDirect();
            }else{
                scope.chosenPath=choice;
                if(origin==DirectOrigin.FIELD){
                    scope.fieldEpoch=Diagnostics.combinedEpoch();
                    Diagnostics.combined(scope.retargeted?Capture.CombinedEvent.SHARED_RETARGET_RETURNED:Capture.CombinedEvent.SHARED_LOCAL_RETURNED);
                }
                scope.reportedSector=Diagnostics.sector(scope.target,scope.waypoint);
                Diagnostics.tacticalAccepted(scope.kind,scope.reportedSector,elapsed);
                if(scope.splice)Diagnostics.tacticalSpliceReturned();else Diagnostics.tacticalSpeculativeReturned();
                if(scope.closeBypass)Diagnostics.tacticalCloseBypassReturned(scope.kind);
                if(scope.retargeted)Diagnostics.tacticalRouteRetargeted(scope.kind);
                if(scope.lowAirborne)Diagnostics.tacticalLowAirborneReturned();
            }
        }
    }
    private static boolean ordinaryDry(Entity e){
        return e.isAlive()&&!e.isRemoved()&&!e.hasVehicle()&&!e.hasPassengers()&&
            !e.isTouchingWater()&&!e.isInLava()&&!e.isSwimming();
    }
    private static boolean grounded(Entity e){
        return ordinaryDry(e)&&e.isOnGround()&&TacticalTarget.sameGroundY(e.getY(),e.getBlockY());
    }
    private static boolean normalAirShape(ServerPlayerEntity p){
        if(p.getPose()!=EntityPose.STANDING||Float.compare(p.getWidth(),0.6F)!=0||Float.compare(p.getHeight(),1.8F)!=0||
            p.noClip||p.hasNoGravity()||p.isFallFlying()||p.getAbilities().flying||p.hasStatusEffect(StatusEffects.LEVITATION))return false;
        // Do not assume dimensions imply that another mod retained the centered box.
        var b=p.getBoundingBox();double half=(double)0.6F/2;
        return Math.abs(b.minX-(p.getX()-half))<1e-6&&Math.abs(b.maxX-(p.getX()+half))<1e-6&&
            Math.abs(b.minY-p.getY())<1e-6&&Math.abs(b.maxY-(p.getY()+(double)1.8F))<1e-6&&
            Math.abs(b.minZ-(p.getZ()-half))<1e-6&&Math.abs(b.maxZ-(p.getZ()+half))<1e-6;
    }
    // Cheap physical observation only. Do not query terrain merely to build a crowd frame.
    // A natural request must independently prove Vanilla endpoint and floor/head clearance.
    private static boolean sampleTargetOnPlane(ServerPlayerEntity p,int stanceY){
        return ordinaryDry(p)&&(p.isOnGround()?TacticalTarget.sameGroundY(p.getY(),stanceY):
            normalAirShape(p)&&TacticalTarget.lowAirborneY(p.getY(),stanceY)&&Double.isFinite(p.getVelocity().y)&&
            Math.abs(p.getVelocity().y)<=TacticalTarget.MAX_VERTICAL_SPEED&&p.fallDistance>=0&&
            p.fallDistance<=TacticalTarget.MAX_FALL_DISTANCE);
    }
    private static TacticalTarget.Assessment assessTarget(ServerPlayerEntity p,BlockPos start,Set<BlockPos> targets,BlockPos nativeTarget){
        return TacticalTarget.assess(start,p.getBlockPos(),targets,nativeTarget,p.getX(),p.getY(),p.getZ(),
            p.isOnGround(),ordinaryDry(p),!p.isOnGround()&&normalAirShape(p),p.getVelocity().y,p.fallDistance);
    }
    private static Capture.TargetAssessment targetAssessment(TacticalTarget.State state){
        return switch(state){
            case GROUNDED->Capture.TargetAssessment.GROUNDED;
            case LOW_AIRBORNE->Capture.TargetAssessment.LOW_AIRBORNE;
            case PARTIAL_Y->Capture.TargetAssessment.REJECT_PARTIAL_Y;
            case AIRBORNE->Capture.TargetAssessment.REJECT_AIRBORNE;
            case MEDIUM_OR_POSE->Capture.TargetAssessment.REJECT_MEDIUM_OR_POSE;
            case ENDPOINT->Capture.TargetAssessment.REJECT_ENDPOINT;
        };
    }
    private static boolean reserveTargetProof(State s,TacticalTarget.Assessment state){
        int reads=TacticalTarget.proofReadBudget(state);
        if(reads>BLOCK_READS_PER_TICK-s.reads)return false;
        s.reads+=reads;return true;
    }
    private static boolean validateTargetProof(ServerWorld world,TacticalTarget.Assessment state){
        // Every touched floor column must prove a full static support and two clear cells,
        // with its ordinary dry loaded halo. An airborne player can occupy one extra layer.
        return TacticalTarget.prove(state,cell->TerrainSnapshot.validateRoute(world,List.of(cell)),cell->{
            BlockPos upper=TerrainSnapshot.position(cell).up(2);
            WorldChunk chunk=world.getChunkManager().getWorldChunk(upper.getX()>>4,upper.getZ()>>4);
            if(chunk==null||chunk.getLevelType()!=ChunkLevelType.ENTITY_TICKING)return false;
            var block=chunk.getBlockState(upper);
            return block.isOf(Blocks.AIR)||block.isOf(Blocks.CAVE_AIR);
        });
    }
    static boolean retargetLineageOpen(long since,long now){
        // The lifetime of the initial pursuit is not itself a retarget chain. Start
        // the bounded clock only at the first successful retarget, and never extend it.
        return since==NO_RETARGET_LINEAGE||(since<=now&&now-since<RESERVATION_TTL);
    }
    private static boolean validIdentity(ServerPlayerEntity p,ServerWorld world){
        return p.getServerWorld()==world&&world.getServer().getPlayerManager().getPlayer(p.getUuid())==p&&
            p.isAlive()&&!p.isRemoved()&&!p.isCreative()&&!p.isSpectator();
    }
    private static int sight(MobEntity mob,ServerPlayerEntity target){
        // Read only positive/negative outcomes already observed by Vanilla; never raycast.
        if(!((Object)mob.getVisibilityCache() instanceof MobVisibilityCacheAccessor seen))return 0;
        int id=target.getId();
        if(seen.tacticalflow$getVisibleEntities().contains(id))return 1;
        if(seen.tacticalflow$getInvisibleEntities().contains(id))return -1;
        return 0;
    }
    private static Path reject(Scope scope,Capture.TacticalFallback why){scope.reason=why;scope.detail=null;return null;}
    private static Path unsupported(Scope scope,Capture.TacticalUnsupported detail){scope.reason=Capture.TacticalFallback.UNSUPPORTED;scope.detail=detail;return null;}

    private static Path choose(State s,Scope scope,Path original,ChunkCache cache,ZombieEntity mob,
                               Set<BlockPos> targets,float range,int tolerance,float multiplier,int navigatorRange,
                               long attemptStart,DirectOrigin origin){
        boolean cached=origin.cached();
        ServerPlayerEntity target=scope.target;
        if(!(mob.getWorld() instanceof ServerWorld world)||!validIdentity(target,world)||mob.getTarget()!=target)
            return unsupported(scope,Capture.TacticalUnsupported.IDENTITY);
        double directDistance=Math.hypot(mob.getX()-target.getX(),mob.getZ()-target.getZ());
        double attackDistanceSq=mob.getSquaredDistanceToAttackPosOf(target);
        if(!Double.isFinite(scope.attackReachSq)||scope.attackReachSq<=0||!Double.isFinite(attackDistanceSq))
            return unsupported(scope,Capture.TacticalUnsupported.MOB_SHAPE);
        if(attackDistanceSq<=scope.attackReachSq)
            return closeDirect(scope,Capture.CloseSkip.IN_MELEE);
        int actorHash=mob.getUuid().hashCode();
        boolean pressure=TacticalDecision.keepsDirectPressure(actorHash);
        boolean nearCrowd=directDistance<=CrowdPolicy.MAX_CLOSE_DISTANCE;
        Key key=new Key(world,target);
        var prior=s.reservations.get(mob.getUuid());
        boolean maybeRetarget=!cached&&scope.kind==Capture.Kind.REPATH&&prior!=null&&prior.key.equals(key)&&
            prior.token!=null&&prior.token.installed&&!prior.token.passed&&
            prior.token.lastProgressTick>prior.token.createdTick&&s.tick-prior.token.lastProgressTick<=8&&
            retargetLineageOpen(prior.token.lineageStart,s.tick)&&prior.token.path.get()!=null&&
            prior.token.path.get()==mob.getNavigation().getCurrentPath()&&!prior.token.path.get().isFinished();
        if(pressure&&!nearCrowd&&!maybeRetarget){
            scope.pressure=true;return reject(scope,Capture.TacticalFallback.CLOSE_OR_DIRECT);
        }
        if(s.attempts>=MAX_ATTEMPTS_PER_TICK||s.nanos>=SOFT_NS||!s.admission.allow(mob.getUuid()))
            return reject(scope,Capture.TacticalFallback.BUDGET);
        s.attempts++;
        if(!grounded(mob)||mob.canBreakDoors()||mob.isConvertingInWater())return unsupported(scope,Capture.TacticalUnsupported.MOB_STATE);
        if(Float.compare(mob.getWidth(),0.6F)!=0||Float.compare(mob.getHeight(),1.95F)!=0||
            Float.compare(mob.getStepHeight(),0.6F)!=0)return unsupported(scope,Capture.TacticalUnsupported.MOB_SHAPE);

        if(!Float.isFinite(range)||range<4||range>MAX_FOLLOW_RANGE||multiplier!=1F||
            (!cached&&(navigatorRange<1||navigatorRange>MAX_NAVIGATOR_RANGE))||
            (scope.kind==Capture.Kind.START?tolerance!=0:tolerance!=1))
            return unsupported(scope,Capture.TacticalUnsupported.RANGE_OR_TOLERANCE);
        if(directDistance>range)return reject(scope,Capture.TacticalFallback.CLOSE_OR_DIRECT);
        var maker=mob.getNavigation().getNodeMaker();
        if(maker.getClass()!=LandPathNodeMaker.class||!maker.canEnterOpenDoors()||maker.canOpenDoors()||
            maker.canSwim()||maker.canWalkOverFences()||mob.getPathfindingPenalty(PathNodeType.WALKABLE)!=PathNodeType.WALKABLE.getDefaultPenalty())
            return unsupported(scope,Capture.TacticalUnsupported.NAVIGATION_FLAGS);
        int visibility=sight(mob,target);
        if(visibility<=0)return unsupported(scope,visibility<0?Capture.TacticalUnsupported.VISIBILITY_NEGATIVE:Capture.TacticalUnsupported.VISIBILITY_UNKNOWN);
        if(original==null){
            scope.reason=Capture.TacticalFallback.NO_ROUTE;scope.detail=Capture.TacticalUnsupported.ORIGINAL_PATH;return null;
        }
        BlockPos actorStart=mob.getBlockPos().toImmutable();
        TacticalTarget.Assessment targetState=assessTarget(target,actorStart,targets,original.getTarget());
        if(!targetState.supported()){
            Diagnostics.tacticalTargetAssessment(targetAssessment(targetState.state()));
            return unsupported(scope,targetState.state()==TacticalTarget.State.ENDPOINT?
                (target.isOnGround()&&mob.getBlockY()!=target.getBlockY()?Capture.TacticalUnsupported.HEIGHT:Capture.TacticalUnsupported.ENDPOINT):
                Capture.TacticalUnsupported.TARGET_STATE);
        }
        BlockPos endpoint=targetState.endpoint();
        // A genuine adjacent one-node vanilla completion may still leave actual fractional
        // melee distance outside reach. The special close helper is only used after blockage.
        boolean normalDirect=TacticalPath.directSupported(original,endpoint,tolerance);
        boolean closeDirect=nearCrowd&&TacticalPath.closeDirectSupported(original,endpoint,tolerance);
        if(!normalDirect&&!closeDirect){
            scope.reason=Capture.TacticalFallback.NO_ROUTE;scope.detail=Capture.TacticalUnsupported.ORIGINAL_PATH;return null;
        }
        if(targetState.airborne()){
            if(!reserveTargetProof(s,targetState))return reject(scope,Capture.TacticalFallback.BUDGET);
            if(!validateTargetProof(world,targetState)){
                Diagnostics.tacticalTargetAssessment(Capture.TargetAssessment.REJECT_FLOOR);
                return unsupported(scope,Capture.TacticalUnsupported.TARGET_STATE);
            }
        }
        Diagnostics.tacticalTargetAssessment(targetAssessment(targetState.state()));
        scope.lowAirborne=targetState.airborne();
        // Exact camera yaw/pitch, only following a positive Vanilla sight observation.
        double yaw=Math.toRadians(target.getYaw()),pitch=Math.toRadians(target.getPitch());
        double facingX=-Math.sin(yaw),facingZ=Math.cos(yaw);
        boolean facingKnown=Double.isFinite(yaw)&&Double.isFinite(pitch)&&Math.abs(Math.cos(pitch))>0.1;
        double refX=facingKnown?facingX:mob.getX()-endpoint.getX()-0.5;
        double refZ=facingKnown?facingZ:mob.getZ()-endpoint.getZ()-0.5;
        if(prior!=null&&!prior.key.equals(key)){
            reportRetired(prior,Capture.RouteRetireReason.TARGET_CHANGED);s.reservations.remove(mob.getUuid());prior=null;
        }
        boolean validationStarted=false;
        if(maybeRetarget&&normalDirect&&prior!=null){
            scope.entry=prior;
            RouteToken token=prior.token;
            Path old=token.path.get();
            if(old!=null&&TacticalRetention.targetMovedSlightly(old,endpoint)&&
                token.waypointIndex>=old.getCurrentNodeIndex()&&token.waypointIndex<old.getLength()){
                BlockPos waypoint=old.getNode(token.waypointIndex).getBlockPos();
                int sector=prior.preferredSector;
                if(sector>=0){
                    boolean xFirst=preferXFirst(waypoint,endpoint,sector,refX,refZ,actorHash);
                    for(var plan:TacticalRetention.plans(original,old,token.waypointIndex,actorStart,endpoint,
                        mob.getX(),mob.getZ(),target.getX(),target.getZ(),range,tolerance,xFirst)){
                        if(validationStarted&&overTime(s,attemptStart))return reject(scope,Capture.TacticalFallback.BUDGET);
                        if(!reserveReads(s,plan.liveRemaining()))return reject(scope,Capture.TacticalFallback.BUDGET);
                        validationStarted=true;
                        if(!loadedPrefix(world,plan.path(),0,plan.waypointIndex())||
                            !TerrainSnapshot.validateRoute(world,plan.liveRemaining()))continue;
                        var side=firstEdgeSideClearance(plan.liveRemaining(),mob.getX(),mob.getZ());
                        if(!side.isEmpty()){
                            if(!reserveReads(s,side))return reject(scope,Capture.TacticalFallback.BUDGET);
                            if(!TerrainSnapshot.validateRoute(world,side))continue;
                        }
                        if(!stillSame(world,mob,target,actorStart,targetState,scope.attackReachSq))return reject(scope,Capture.TacticalFallback.VALIDATION);
                        scope.chosenSector=sector;scope.waypoint=waypoint;scope.waypointIndex=plan.waypointIndex();
                        scope.splice=true;scope.retargeted=true;scope.closeBypass=token.closeBypass;
                        return plan.path();
                    }
                }
            }
        }
        CrowdPolicy.Assessment crowd=null;
        CrowdMemory.View<UUID> view;
        boolean blocked=false;
        long crowdStart;
        if(scope.preCrowd!=null){
            // Same current actor/target positions, no intervening world tick; reuse the
            // exact assessed previous-frame observation from this cached request.
            crowdStart=scope.preCrowdStart;crowd=scope.preCrowd;view=scope.preCrowdView;blocked=true;
        }else{
            if(s.crowdAssessments>=MAX_ATTEMPTS_PER_TICK)return reject(scope,Capture.TacticalFallback.BUDGET);
            s.crowdAssessments++;crowdStart=System.nanoTime();
            view=s.crowd.view(key,mob.getUuid(),mob.getX(),mob.getY(),mob.getZ(),target.getX(),mob.getBlockY(),target.getZ());
            if(nearCrowd){
                crowd=CrowdPolicy.assess(mob.getX(),mob.getZ(),target.getX(),target.getZ(),attackDistanceSq,scope.attackReachSq,
                    Math.abs(target.getY()-mob.getY()),view.points());
                blocked=!view.truncated()&&crowd.eligible()&&view.stalled();
            }
            Diagnostics.tacticalCrowdObserved(Capture.CrowdSource.NATURAL_REQUEST,view.inspected(),view.points().size(),
                blocked,view.truncated(),System.nanoTime()-crowdStart);
            if(nearCrowd&&!blocked&&directDistance<=TacticalDecision.DIRECT_RADIUS){
                return closeDirect(scope,view.inspected()==0||view.truncated()?Capture.CloseSkip.NO_SNAPSHOT:
                    !crowd.eligible()?Capture.CloseSkip.NO_BLOCKER:Capture.CloseSkip.MOTION_UNPROVEN);
            }
        }
        if(blocked){
            scope.closeRequired=true;scope.closeStart=crowdStart;
            Diagnostics.tacticalCloseRerouteRequired(scope.kind);
            if(pressure)Diagnostics.tacticalPressureOverride(scope.kind);
        }
        if(!blocked&&pressure){
            scope.pressure=true;return reject(scope,Capture.TacticalFallback.CLOSE_OR_DIRECT);
        }
        if(!blocked&&!normalDirect){
            scope.reason=Capture.TacticalFallback.NO_ROUTE;scope.detail=Capture.TacticalUnsupported.ORIGINAL_PATH;return null;
        }
        var entry=s.reservations.observe(key,mob.getUuid(),s.tick);
        if(entry==null)return reject(scope,Capture.TacticalFallback.BUDGET);
        scope.entry=entry;
        if(s.tick<entry.cooldownUntil)return reject(scope,Capture.TacticalFallback.COOLDOWN_OR_STABLE);
        var occupancy=s.reservations.occupancy(entry);
        boolean measuredOccupancy=false;
        if(view.occupancyComplete()){
            // Observed physical bodies replace their own predicted reservation, rather
            // than double-counting them. Crowded policy already adds actual sector loads.
            var loads=s.reservations.loads(entry,view.occupancyPoints(),target.getX(),target.getZ());
            occupancy=blocked?loads.predictedOnly():loads.combined();
            for(int count:loads.actual())if(count>0){measuredOccupancy=true;break;}
        }
        int allowed=entry.allowedMask(s.tick);
        var candidates=new ArrayList<Candidate>(MAX_CANDIDATES);
        boolean attemptedLocalValidation=validationStarted,blockedLocal=false;
        for(int i=0;i<MAX_CANDIDATES&&allowed!=0;i++){
            // Allow one admitted hard-bounded local validation to finish across the soft
            // deadline (including cold setup); never start another after consuming it.
            if(i>0&&overTime(s,attemptStart))break;
            if(i==0&&measuredOccupancy)Diagnostics.tacticalMeasuredOccupancyUsed();
            int sector=blocked ? TacticalDecision.chooseCrowded(actorHash,mob.getX(),mob.getZ(),
                endpoint.getX()+0.5,endpoint.getZ()+0.5,facingX,facingZ,facingKnown,occupancy,allowed,
                entry.preferredSector,entry.commitUntil,s.tick,crowd):
                TacticalDecision.choose(actorHash,mob.getX(),mob.getZ(),endpoint.getX()+0.5,endpoint.getZ()+0.5,
                facingX,facingZ,facingKnown,occupancy,allowed,entry.preferredSector,entry.commitUntil,s.tick);
            if(sector==TacticalDecision.DIRECT)break;
            allowed&=~(1<<sector);
            BlockPos waypoint=endpoint.add(blocked?CrowdPolicy.offsetX(sector):TacticalDecision.offsetX(sector),0,
                blocked?CrowdPolicy.offsetZ(sector):TacticalDecision.offsetZ(sector));
            if(waypoint.equals(actorStart))continue;
            if(!blocked&&facingKnown&&TacticalDecision.sideRelativeTo(refX,refZ,sector)==0&&
                facingX*TacticalDecision.offsetX(sector)+facingZ*TacticalDecision.offsetZ(sector)>0)continue;
            List<List<Cell>> tails=tailOrders(waypoint,endpoint,sector,refX,refZ,actorHash);
            if(tails.isEmpty())continue;
            candidates.add(new Candidate(sector,waypoint,tails));
            for(List<Cell> tail:tails){
                if(attemptedLocalValidation&&overTime(s,attemptStart))break;
                var plans=blocked?TacticalPath.crowdedPlans(original,actorStart,waypoint,endpoint,tail,
                    mob.getX(),mob.getZ(),target.getX(),target.getZ(),range,tolerance,crowd):
                    TacticalPath.splicePlans(original,waypoint,endpoint,tail,
                    mob.getX(),mob.getZ(),target.getX(),target.getZ(),range,tolerance);
                for(var plan:plans){
                    if(attemptedLocalValidation&&overTime(s,attemptStart))return reject(scope,Capture.TacticalFallback.BUDGET);
                    if(plan.path().equalsPath(original)||plan.path().equalsPath(mob.getNavigation().getCurrentPath()))continue;
                    if(!reserveReads(s,plan.customLeg()))return reject(scope,Capture.TacticalFallback.BUDGET);
                    attemptedLocalValidation=true;
                    if((plan.retainedThrough()>=0&&!loadedPrefix(world,plan.path(),0,plan.retainedThrough()))||
                        !TerrainSnapshot.validateRoute(world,plan.customLeg())){blockedLocal=true;continue;}
                    if(blocked){
                        var side=firstEdgeSideClearance(plan.customLeg(),mob.getX(),mob.getZ());
                        if(!side.isEmpty()){
                            if(!reserveReads(s,side))return reject(scope,Capture.TacticalFallback.BUDGET);
                            if(!TerrainSnapshot.validateRoute(world,side)){blockedLocal=true;continue;}
                        }
                    }
                    if(!stillSame(world,mob,target,actorStart,targetState,scope.attackReachSq))return reject(scope,Capture.TacticalFallback.VALIDATION);
                    scope.chosenSector=sector;scope.waypoint=waypoint;scope.waypointIndex=plan.waypointIndex();
                    scope.splice=true;scope.closeBypass=blocked;return plan.path();
                }
            }
        }
        // Crowd bypass and cached/field inputs are local only. A successful
        // field hit has already avoided A*: retain it on Tactical failure rather
        // than adding a speculative search. Only a fresh native miss may spend
        // the existing bounded native speculation allowance below.
        if(blocked||!origin.allowsSpeculation())return reject(scope,overTime(s,attemptStart)?Capture.TacticalFallback.BUDGET:
            candidates.isEmpty()?Capture.TacticalFallback.CLOSE_OR_DIRECT:
            blockedLocal?Capture.TacticalFallback.VALIDATION:Capture.TacticalFallback.NO_ROUTE);
        if(candidates.isEmpty())return reject(scope,Capture.TacticalFallback.CLOSE_OR_DIRECT);
        if(s.speculative>=MAX_SPECULATIVE_PER_TICK||overTime(s,attemptStart))return reject(scope,Capture.TacticalFallback.BUDGET);

        // Only fresh searches may use an additional, separately owned native A*.
        Candidate chosen=null;List<Cell> tail=List.of();
        search:
        for(Candidate candidate:candidates)for(List<Cell> possible:candidate.tails){
            if(overTime(s,attemptStart)||!reserveReads(s,possible))return reject(scope,Capture.TacticalFallback.BUDGET);
            if(TerrainSnapshot.validateRoute(world,possible)){chosen=candidate;tail=possible;break search;}
        }
        if(chosen==null){fail(scope,candidates.get(0).sector);return reject(scope,Capture.TacticalFallback.VALIDATION);}
        if(overTime(s,attemptStart))return reject(scope,Capture.TacticalFallback.BUDGET);
        int sector=chosen.sector;BlockPos waypoint=chosen.waypoint;
        scope.chosenSector=sector;s.speculative++;
        LandPathNodeMaker flankMaker=new LandPathNodeMaker();flankMaker.setCanEnterOpenDoors(true);
        var solver=new PathNodeNavigator(flankMaker,navigatorRange);
        Path prefix;scope.speculative=true;
        try{prefix=solver.findPathToAny(cache,mob,Set.of(waypoint),range,0,multiplier);}
        finally{scope.speculative=false;}
        if(!TacticalPath.directSupported(prefix,waypoint,0)){
            fail(scope,sector);return reject(scope,Capture.TacticalFallback.NO_ROUTE);
        }
        if(!stillSame(world,mob,target,actorStart,targetState,scope.attackReachSq)||!loadedPrefix(world,prefix,0,prefix.getLength()-1)){
            fail(scope,sector);return reject(scope,Capture.TacticalFallback.VALIDATION);
        }
        // The nested Vanilla search is a potential external callback boundary. Re-prove
        // a low-airborne stance after it; ordinary grounded behavior is unchanged.
        if(targetState.airborne()){
            if(!reserveTargetProof(s,targetState))return reject(scope,Capture.TacticalFallback.BUDGET);
            if(!validateTargetProof(world,targetState))return reject(scope,Capture.TacticalFallback.VALIDATION);
        }
        if(!reserveReads(s,tail))return reject(scope,Capture.TacticalFallback.BUDGET);
        if(!TerrainSnapshot.validateRoute(world,tail)){
            fail(scope,sector);return reject(scope,Capture.TacticalFallback.VALIDATION);
        }
        Path assembled=TacticalPath.assemble(original,prefix,waypoint,endpoint,tail,
            mob.getX(),mob.getZ(),target.getX(),target.getZ(),range,tolerance);
        if(assembled==null){
            fail(scope,sector);return reject(scope,Capture.TacticalFallback.NO_ROUTE);
        }
        scope.waypoint=waypoint;scope.waypointIndex=prefix.getLength()-1;return assembled;
    }
    private static Path closeDirect(Scope scope,Capture.CloseSkip reason) {
        Diagnostics.tacticalCloseSkip(scope.kind,reason);
        return reject(scope,Capture.TacticalFallback.CLOSE_OR_DIRECT);
    }
    private static boolean stillSame(ServerWorld world,ZombieEntity mob,ServerPlayerEntity target,BlockPos start,TacticalTarget.Assessment before,double reachSq){
        if(!validIdentity(target,world)||mob.getWorld()!=world||mob.getTarget()!=target||!grounded(mob)||!mob.getBlockPos().equals(start)||
            !(mob.getSquaredDistanceToAttackPosOf(target)>reachSq))return false;
        var after=assessTarget(target,start,Set.of(before.endpoint()),before.endpoint());
        return before.equals(after);
    }
    /** Final cardinal direction prefers intended side, then less frontal, then a stable tie. */
    static List<List<Cell>> tailOrders(BlockPos waypoint,BlockPos endpoint,int sector,double refX,double refZ,int actorHash){
        List<Cell> x=TacticalPath.leg(waypoint,endpoint,true),z=TacticalPath.leg(waypoint,endpoint,false);
        if(x.isEmpty())return List.of();
        if(x.equals(z))return List.of(x);
        return preferXFirst(waypoint,endpoint,sector,refX,refZ,actorHash)?List.of(x,z):List.of(z,x);
    }
    private static boolean preferXFirst(BlockPos waypoint,BlockPos endpoint,int sector,double refX,double refZ,int actorHash){
        int desired=TacticalDecision.sideRelativeTo(refX,refZ,sector);
        int finalZ=waypoint.getZ()>endpoint.getZ()?2:6,finalX=waypoint.getX()>endpoint.getX()?0:4;
        int sx=TacticalDecision.sideRelativeTo(refX,refZ,finalZ),sz=TacticalDecision.sideRelativeTo(refX,refZ,finalX);
        int xRank=sx==desired&&desired!=0?2:sx!=0?1:0,zRank=sz==desired&&desired!=0?2:sz!=0?1:0;
        double xDot=refZ*Integer.signum(waypoint.getZ()-endpoint.getZ()),zDot=refX*Integer.signum(waypoint.getX()-endpoint.getX());
        boolean xFirst=xRank>zRank||(xRank==zRank&&(xDot<zDot-1e-9||(Math.abs(xDot-zDot)<=1e-9&&(actorHash&1)==0)));
        return xFirst;
    }
    /** Actual fractional start of a 0.6-wide actor may sweep across a side column.
     * If outside the central +/-0.2 strip, require that parallel two-cell cardinal
     * strip live loaded/standable too. Empty means the ordinary center corridor suffices. */
    static List<Cell> firstEdgeSideClearance(List<Cell> route,double x,double z) {
        if(route.size()<2)return List.of();
        Cell start=route.get(0),end=route.get(1);
        int dx=end.x()-start.x(),dz=end.z()-start.z();
        if(Math.abs(dx)+Math.abs(dz)!=1||end.y()!=start.y())return List.of();
        double offset=dx!=0?z-(start.z()+0.5):x-(start.x()+0.5);
        if(Math.abs(offset)<=0.2)return List.of();
        int side=offset>0?1:-1;
        int sx=dx!=0?0:side,sz=dx!=0?side:0;
        return List.of(new Cell(start.x()+sx,start.y(),start.z()+sz),new Cell(end.x()+sx,end.y(),end.z()+sz));
    }
    private static boolean overTime(State s,long attemptStart){return s.nanos+System.nanoTime()-attemptStart>=SOFT_NS;}
    private static boolean reserveReads(State s,List<Cell> route){
        if(route.isEmpty())return false;
        int units=36+12*(route.size()-1);
        if(units>BLOCK_READS_PER_TICK-s.reads)return false;
        s.reads+=units;return true;
    }
    private static boolean loadedPrefix(ServerWorld world,Path path,int from,int through){
        if(from<0||through<from||through>=path.getLength())return false;
        int cx=0,cz=0;boolean first=true;
        for(int i=from;i<=through;i++){
            int nextX=path.getNode(i).x>>4,nextZ=path.getNode(i).z>>4;
            if(first||nextX!=cx||nextZ!=cz){
                first=false;cx=nextX;cz=nextZ;
                WorldChunk chunk=world.getChunkManager().getWorldChunk(cx,cz);
                if(chunk==null||chunk.getLevelType()!=ChunkLevelType.ENTITY_TICKING)return false;
            }
        }
        return true;
    }
    private static void warn(State s,RuntimeException e){
        if(!s.warned){s.warned=true;TacticalFlow.LOG.warn("Tactical alternative unavailable; retained exact Vanilla path. First failure this activation:",e);}
    }
}
