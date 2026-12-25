package com.itemgraph.fabric.mixin;

import com.itemgraph.fabric.FabricNativeAuditEventListener;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mixin justification (#56): Fabric exposes no projectile-impact event.
 * Every projectile's impact passes through {@code Projectile.onHit}, which
 * receives the raytrace result before it applies effects, so a HEAD capture
 * observes every authoritative impact the game resolves without
 * re-implementing collision detection. Fishing hooks and llama spit also call
 * it when they hit nothing; those calls are not impacts.
 */
@Mixin(Projectile.class)
public abstract class ProjectileImpactMixin {
    @Inject(method = "onHit", at = @At("HEAD"), require = 1)
    private void itemgraph$recordImpact(HitResult hitResult, CallbackInfo callback) {
        if (hitResult.getType() != HitResult.Type.MISS) {
            FabricNativeAuditEventListener.onProjectileImpact((Projectile) (Object) this, hitResult);
        }
    }
}
