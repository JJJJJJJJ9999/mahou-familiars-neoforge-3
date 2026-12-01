package com.mtfamiliars.familiar.ai;

import com.mtfamiliars.familiar.FamiliarManager;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** Shared attack helpers so any mob (even a cow) can fight as a familiar. */
public final class FamiliarCombat {
    private FamiliarCombat() {}

    public static boolean isValidTarget(Mob mob, @Nullable LivingEntity t, UUID owner) {
        if (t == null || !t.isAlive() || t == mob || t.level() != mob.level()) return false;
        if (t.getUUID().equals(owner)) return false;
        if (FamiliarManager.isFamiliarOf(t, owner) || FamiliarManager.isGhost(t)) return false;
        if (t instanceof Player pl && (pl.isCreative() || pl.isSpectator())) return false;
        return mob.distanceToSqr(t) < 48 * 48;
    }

    public static boolean isRanged(Mob mob) {
        return mob instanceof RangedAttackMob;
    }

    public static double meleeReachSqr(Mob mob, LivingEntity t) {
        double w = mob.getBbWidth() * 2.0;
        return w * w + t.getBbWidth();
    }

    /** Performs one attack; caller checks range and cooldown. */
    public static boolean attack(Mob mob, LivingEntity target) {
        if (mob instanceof RangedAttackMob ranged) {
            ranged.performRangedAttack(target, 1.0f);
            return true;
        }
        mob.swing(InteractionHand.MAIN_HAND);
        if (mob.getAttribute(Attributes.ATTACK_DAMAGE) != null) {
            return mob.doHurtTarget(target);
        }
        // Mobs without an attack attribute (passive animals) still deal a little damage.
        return target.hurt(mob.damageSources().mobAttack(mob), 2.0f);
    }
}
