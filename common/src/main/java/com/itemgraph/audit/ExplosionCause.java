package com.itemgraph.audit;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Explosion;

/** Who set off an explosion, as the game itself names them; never a guess from who stands nearby. */
public final class ExplosionCause {
    private static final ThreadLocal<Player> CURRENT_PLAYER = new ThreadLocal<>();

    private ExplosionCause() { }

    /** The igniter or projectile owner; end crystals and TNT minecarts name whoever set them off only in the damage source. */
    static Entity of(Explosion explosion, DamageSource damageSource) {
        Entity indirectSource = explosion.getIndirectSourceEntity();
        return indirectSource != null || damageSource == null ? indirectSource : damageSource.getEntity();
    }

    /**
     * Marks that this explosion now breaks its blocks on the current thread. Block loot is rolled
     * inside that step, and its loot context holds only the TNT, not the player who lit it.
     *
     * @return the value to hand back to {@link #leave}, since explosions can nest
     */
    public static Player enter(Explosion explosion, DamageSource damageSource) {
        Player outer = CURRENT_PLAYER.get();
        CURRENT_PLAYER.set(of(explosion, damageSource) instanceof Player player ? player : null);
        return outer;
    }

    public static void leave(Player outer) {
        if (outer == null) {
            CURRENT_PLAYER.remove();
        } else {
            CURRENT_PLAYER.set(outer);
        }
    }

    /** The player whose explosion is breaking blocks on this thread, or null. */
    public static Player currentPlayer() {
        return CURRENT_PLAYER.get();
    }
}
