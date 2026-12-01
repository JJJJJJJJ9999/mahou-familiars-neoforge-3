package com.mtfamiliars.familiar.ai;

import com.mtfamiliars.familiar.MovementMode;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

/** Chases and attacks the familiar's current target (melee or ranged). */
public class FamiliarAttackGoal extends Goal implements FamiliarGoal {
    private final Mob mob;
    private int cooldown;
    private int repath;

    public FamiliarAttackGoal(Mob mob) {
        this.mob = mob;
        setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        FamiliarContext ctx = FamiliarContext.of(mob);
        if (ctx == null || ctx.possessed() || ctx.record().movement == MovementMode.STAY) return false;
        return FamiliarCombat.isValidTarget(mob, mob.getTarget(), ctx.ownerId());
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        repath = 0;
    }

    @Override
    public void stop() {
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        LivingEntity t = mob.getTarget();
        if (t == null) return;
        if (cooldown > 0) cooldown--;
        mob.getLookControl().setLookAt(t, 30f, 30f);
        double d = mob.distanceToSqr(t);
        boolean see = mob.getSensing().hasLineOfSight(t);

        if (FamiliarCombat.isRanged(mob)) {
            if (d > 12 * 12 || !see) {
                if (--repath <= 0) {
                    repath = 10;
                    mob.getNavigation().moveTo(t, 1.15);
                }
            } else {
                mob.getNavigation().stop();
                if (cooldown <= 0) {
                    FamiliarCombat.attack(mob, t);
                    cooldown = 40;
                }
            }
        } else {
            if (--repath <= 0) {
                repath = 10;
                mob.getNavigation().moveTo(t, 1.25);
            }
            if (cooldown <= 0 && see && d <= FamiliarCombat.meleeReachSqr(mob, t)) {
                FamiliarCombat.attack(mob, t);
                cooldown = 20;
            }
        }
    }
}
