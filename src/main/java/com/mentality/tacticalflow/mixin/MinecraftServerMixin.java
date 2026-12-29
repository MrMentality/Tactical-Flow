package com.mentality.tacticalflow.mixin;

import com.mentality.tacticalflow.diagnostics.Diagnostics;
import com.mentality.tacticalflow.performance.PerformanceRouter;
import com.mentality.tacticalflow.tactical.TacticalRouter;
import net.minecraft.server.MinecraftServer;
import java.util.function.BooleanSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void tacticalflow$beginTick(BooleanSupplier keepTicking, CallbackInfo ci) {
        Diagnostics.beginTick((MinecraftServer)(Object)this);
        PerformanceRouter.tick((MinecraftServer)(Object)this);
        TacticalRouter.tick((MinecraftServer)(Object)this);
    }
    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"))
    private void tacticalflow$endTick(BooleanSupplier keepTicking, CallbackInfo ci) {
        Diagnostics.endTick((MinecraftServer)(Object)this);
    }
}
