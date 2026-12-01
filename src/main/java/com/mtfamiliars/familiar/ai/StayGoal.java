package com.mtfamiliars.familiar.ai;

import com.mtfamiliars.familiar.MovementMode;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;

import java.util.EnumSet;

/** "Stay": hold position. Still attacks targets that come within reach (or range, for ranged mobs). */
public class StayGoal extends Goal implements FamiliarGoal {
    private final Mob mob;
    private int cooldown;

    public StayGoal(Mob mob) {
        this.mob = mob;
        setFlags(EnumSet.of(Flag.MOVE, Flag.JUMP, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        FamiliarContext ctx = FamiliarContext.of(mob);
        return ctx != null && !ctx.possessed() && ctx.record().movement == MovementMode.STAY;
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
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        mob.getNavigation().stop();
        if (cooldown > 0) cooldown--;
        FamiliarContext ctx = FamiliarContext.of(mob);
        if (ctx == null) return;
        LivingEntity t = mob.getTarget();
        if (!FamiliarCombat.isValidTarget(mob, t, ctx.ownerId())) return;
        mob.getLookControl().setLookAt(t, 30f, 30f);
        if (cooldown > 0) return;
        double d = mob.distanceToSqr(t);
        if (FamiliarCombat.isRanged(mob)) {
            if (d <= 16 * 16 && mob.getSensing().hasLineOfSight(t)) {
                FamiliarCombat.attack(mob, t);
                cooldown = 40;
            }
        } else if (d <= FamiliarCombat.meleeReachSqr(mob, t)) {
            FamiliarCombat.attack(mob, t);
            cooldown = 20;
        }
    }
}
