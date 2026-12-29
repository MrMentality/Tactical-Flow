package com.mentality.tacticalflow.mixin;

import com.mentality.tacticalflow.diagnostics.Capture;
import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.ai.goal.ZombieAttackGoal;
import net.minecraft.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.mob.PathAwareEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MeleeAttackGoal.class)
abstract class MeleeAttackGoalMixin {
    @Shadow @Final protected PathAwareEntity mob;
    @Shadow protected abstract double getSquaredMaxAttackDistance(LivingEntity target);
    // At only these vanilla call sites: wandering never enters the shared-path scope.
    @Unique private static final String START =
        "Lnet/minecraft/entity/ai/pathing/EntityNavigation;findPathTo(Lnet/minecraft/entity/Entity;I)Lnet/minecraft/entity/ai/pathing/Path;";
    @Unique private static final String REPATH =
        "Lnet/minecraft/entity/ai/pathing/EntityNavigation;startMovingTo(Lnet/minecraft/entity/Entity;D)Z";

    @Unique private boolean tacticalflow$tacticalGoal() {
        return TacticalRouter.observing() && ((Object)this).getClass()==ZombieAttackGoal.class;
    }
    @Unique private TacticalRouter.Scope tacticalflow$enterTactical(EntityNavigation nav,Entity target,Capture.Kind kind) {
        return tacticalflow$tacticalGoal() && target instanceof LivingEntity living
            ? TacticalRouter.enter(mob,nav,target,kind,getSquaredMaxAttackDistance(living)) : null;
    }
    @Redirect(method="canStart", at=@At(value="INVOKE", target=START), require=1, allow=1)
    private Path tacticalflow$start(EntityNavigation nav, Entity target, int distance) {
        Diagnostics.requestStart(mob, Capture.Kind.START);
        var scope = PerformanceRouter.enter(mob, nav, target);
        var tactical = tacticalflow$enterTactical(nav,target,Capture.Kind.START);
        Path path=null;
        try {
            // Call Vanilla even on a hit: preserve target resolution and navigation bookkeeping.
            path=nav.findPathTo(target, distance);
            return path;
        } finally {
            TacticalRouter.exit(tactical,path!=null);
            PerformanceRouter.exit(scope);
            Diagnostics.requestEnd(mob, Capture.Kind.START);
        }
    }

    @Inject(method="tick", at=@At("HEAD"))
    private void tacticalflow$tick(CallbackInfo ci) {
        Diagnostics.goalTick(mob);
        if(tacticalflow$tacticalGoal()) {
            LivingEntity target=mob.getTarget();
            TacticalRouter.observeGoalTick(mob,target==null?Double.NaN:getSquaredMaxAttackDistance(target));
        }
    }

    @Redirect(method="tick", at=@At(value="INVOKE", target=REPATH), require=1, allow=1)
    private boolean tacticalflow$repath(EntityNavigation nav, Entity target, double speed) {
        Diagnostics.requestStart(mob, Capture.Kind.REPATH);
        var scope = PerformanceRouter.enter(mob, nav, target);
        var tactical = tacticalflow$enterTactical(nav,target,Capture.Kind.REPATH);
        boolean accepted=false;
        try {
            accepted=nav.startMovingTo(target, speed);
            return accepted;
        } finally {
            TacticalRouter.exit(tactical,accepted);
            PerformanceRouter.exit(scope);
            Diagnostics.requestEnd(mob, Capture.Kind.REPATH);
        }
    }
    // Passive observer of the exact Vanilla melee strike, including returned success boolean.
    @Redirect(method="attack(Lnet/minecraft/entity/LivingEntity;D)V", at=@At(value="INVOKE",
        target="Lnet/minecraft/entity/mob/PathAwareEntity;tryAttack(Lnet/minecraft/entity/Entity;)Z"), require=1, allow=1)
    private boolean tacticalflow$observeAttack(PathAwareEntity attacker,Entity target) {
        Capture.Sector sector=Diagnostics.beforeAttack(attacker,target);
        boolean success=attacker.tryAttack(target);
        Diagnostics.attackResult(attacker,target,sector,success);
        return success;
    }
}
