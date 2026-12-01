package com.mtfamiliars.familiar.ai;

import com.mtfamiliars.Config;
import com.mtfamiliars.familiar.FamiliarManager;
import com.mtfamiliars.familiar.MovementMode;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * "Follow": walks to the owner with normal pathfinding (which avoids lava, drops, fire, etc).
 * If it falls too far behind it teleports to a safe spot next to the owner, like a tamed wolf.
 */
public class FollowOwnerFamiliarGoal extends Goal implements FamiliarGoal {
    private static final double START_DIST = 6.0;
    private static final double STOP_DIST = 2.5;

    private final Mob mob;
    private ServerPlayer owner;
    private int timer;

    public FollowOwnerFamiliarGoal(Mob mob) {
        this.mob = mob;
        setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    private boolean check(double minDist) {
        FamiliarContext ctx = FamiliarContext.of(mob);
        if (ctx == null || ctx.possessed() || ctx.record().movement != MovementMode.FOLLOW || !ctx.ownerNearby()) return false;
        if (FamiliarCombat.isValidTarget(mob, mob.getTarget(), ctx.ownerId())) return false; // busy fighting
        owner = ctx.owner();
        return mob.distanceToSqr(owner) > minDist * minDist;
    }

    @Override
    public boolean canUse() {
        return check(START_DIST);
    }

    @Override
    public boolean canContinueToUse() {
        return check(STOP_DIST);
    }

    @Override
    public void start() {
        timer = 0;
    }

    @Override
    public void stop() {
        owner = null;
        mob.getNavigation().stop();
    }

    @Override
    public void tick() {
        if (owner == null) return;
        mob.getLookControl().setLookAt(owner, 10f, mob.getMaxHeadXRot());
        if (--timer > 0) return;
        timer = adjustedTickDelay(10);
        double tp = Config.FOLLOW_TELEPORT_DISTANCE.get();
        if (mob.distanceToSqr(owner) > tp * tp) {
            Vec3 spot = FamiliarManager.safeSpot((ServerLevel) mob.level(), mob, owner.position());
            if (spot != null) {
                mob.getNavigation().stop();
                mob.teleportTo(spot.x, spot.y, spot.z);
                mob.resetFallDistance();
                return;
            }
        }
        mob.getNavigation().moveTo(owner, 1.25);
    }
}
