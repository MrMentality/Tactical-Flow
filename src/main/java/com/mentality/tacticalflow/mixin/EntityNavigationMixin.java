package com.mentality.tacticalflow.mixin;

import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.minecraft.entity.ai.pathing.EntityNavigation;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Set;

@Mixin(EntityNavigation.class)
abstract class EntityNavigationMixin {
    @Shadow private float rangeMultiplier;

    // Exact fourth ARETURN in Minecraft 1.20.1: existing non-finished Path for currentTarget.
    // The later native search still has its original independent PathNodeNavigator hook.
    @Inject(method="findPathToAny(Ljava/util/Set;IZIF)Lnet/minecraft/entity/ai/pathing/Path;",
        at=@At(value="RETURN",ordinal=3),cancellable=true,require=1,allow=1)
    private void tacticalflow$cachedAlternative(Set<BlockPos> targets,int margin,boolean head,int distance,
        float range,CallbackInfoReturnable<Path> ci) {
        Path replacement=TacticalRouter.tryCachedAlternative((EntityNavigation)(Object)this,
            ci.getReturnValue(),targets,range,distance,rangeMultiplier);
        if(replacement!=null) ci.setReturnValue(replacement);
    }
}
