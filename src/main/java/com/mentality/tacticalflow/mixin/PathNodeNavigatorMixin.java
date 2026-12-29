package com.mentality.tacticalflow.mixin;

import com.mentality.tacticalflow.diagnostics.Capture;
import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import java.util.Set;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.ai.pathing.PathNodeNavigator;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.ChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import net.minecraft.util.profiler.Profiler;
import net.minecraft.util.profiler.DummyProfiler;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PathNodeNavigator.class)
abstract class PathNodeNavigatorMixin {
    @Shadow @Final private int range;
    @Unique private static final String WRAPPER = "findPathToAny(Lnet/minecraft/world/chunk/ChunkCache;Lnet/minecraft/entity/mob/MobEntity;Ljava/util/Set;FIF)Lnet/minecraft/entity/ai/pathing/Path;";
    @Unique private static final String INNER = "Lnet/minecraft/entity/ai/pathing/PathNodeNavigator;findPathToAny(Lnet/minecraft/util/profiler/Profiler;Lnet/minecraft/entity/ai/pathing/PathNode;Ljava/util/Map;FIF)Lnet/minecraft/entity/ai/pathing/Path;";
    // A hit bypasses only the internal path calculation; all caller navigation lifecycle
    // remains vanilla. The paired diagnostics hooks below count only actual vanilla searches.
    @Inject(method=WRAPPER, at=@At("HEAD"), cancellable=true, require=1)
    private void tacticalflow$sharedPath(ChunkCache world, MobEntity mob, Set<BlockPos> targets,
        float followRange, int distance, float rangeMultiplier, CallbackInfoReturnable<Path> ci) {
        // A Tactical nested waypoint solver must never enter Performance,
        // including a scope that has not previously tried its shared field.
        if(TacticalRouter.speculative()){
            Diagnostics.combined(Capture.CombinedEvent.NESTED_FLOW_BYPASSED);
            return;
        }
        Path shared = PerformanceRouter.tryPath(mob, targets, followRange, distance, rangeMultiplier);
        if(shared==null)return; // actual Vanilla wrapper/search remains authoritative on miss
        if(!TacticalRouter.combinedFor(mob)){ci.setReturnValue(shared);return;}
        Diagnostics.combined(Capture.CombinedEvent.SHARED_SUPPLIED);
        Path alternate=null;
        // A cancellable HEAD emits an early return; original RETURN injectors
        // are not a handoff for this synthetic path. Compose here explicitly.
        if(((Object)this).getClass()==PathNodeNavigator.class&&TacticalRouter.canFieldHandoff(mob))
            alternate=TacticalRouter.tryFieldAlternative(shared,mob,targets,followRange,distance,rangeMultiplier,range);
        else Diagnostics.combined(Capture.CombinedEvent.SHARED_NOT_HANDED);
        if(alternate==null)Diagnostics.combined(Capture.CombinedEvent.SHARED_ORIGINAL_RETURNED);
        ci.setReturnValue(TacticalRouter.finishFieldHandoff(shared,alternate));
    }

    @Inject(method=WRAPPER, at=@At(value="INVOKE", target=INNER), require=1, allow=1)
    private void tacticalflow$beginSearch(ChunkCache world, MobEntity mob, Set<BlockPos> targets,
        float followRange, int distance, float rangeMultiplier, CallbackInfoReturnable<Path> ci) {
        Diagnostics.searchStart(mob);
    }
    @Inject(method=WRAPPER, at=@At(value="INVOKE", target=INNER, shift=At.Shift.AFTER), require=1, allow=1)
    private void tacticalflow$endSearch(ChunkCache world, MobEntity mob, Set<BlockPos> targets,
        float followRange, int distance, float rangeMultiplier, CallbackInfoReturnable<Path> ci) {
        Diagnostics.searchEnd(mob);
    }
    // Direct result exists before Tactical's optional native search. Always retain it on
    // incomplete/unsupported/failed alternatives; preserve caller navigation state.
    @Inject(method=WRAPPER, at=@At("RETURN"), cancellable=true, require=2, allow=2)
    private void tacticalflow$tacticalAlternative(ChunkCache world, MobEntity mob, Set<BlockPos> targets,
        float followRange,int distance,float rangeMultiplier,CallbackInfoReturnable<Path> ci) {
        if(((Object)this).getClass()!=PathNodeNavigator.class||TacticalRouter.speculative()) return;
        Path alternate=TacticalRouter.tryAlternative(ci.getReturnValue(),world,mob,targets,
            followRange,distance,rangeMultiplier,range);
        if(alternate!=null) ci.setReturnValue(alternate);
    }

    // Only the separate optional search gets an isolated profiler, so an unexpected exception
    // cannot leave the original server profiler stack unbalanced. Search telemetry still sees
    // both actual solver calls, and elapsed tick work still includes the whole attempt.
    @ModifyArg(method=WRAPPER, at=@At(value="INVOKE",target=INNER),index=0,require=1,allow=1)
    private Profiler tacticalflow$isolatedSpeculationProfiler(Profiler original) {
        return TacticalRouter.speculative() ? DummyProfiler.INSTANCE : original;
    }
}
