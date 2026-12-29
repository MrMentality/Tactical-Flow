package com.mentality.tacticalflow.mixin;

import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.entity.mob.MobVisibilityCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read an observation Vanilla already made this AI tick; do not trigger another raycast. */
@Mixin(MobVisibilityCache.class)
public interface MobVisibilityCacheAccessor {
    @Accessor("visibleEntities")
    IntSet tacticalflow$getVisibleEntities();
    @Accessor("invisibleEntities")
    IntSet tacticalflow$getInvisibleEntities();
}
