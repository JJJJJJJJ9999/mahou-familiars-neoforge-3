package com.mtfamiliars.familiar.ai;

import com.mtfamiliars.familiar.FamiliarManager;
import com.mtfamiliars.familiar.MovementMode;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/**
 * Picks the familiar's target according to its attack logic:
 * NEUTRAL - only the entity the owner signalled; DEFENSIVE - only entities that attacked the owner;
 * AGGRESSIVE - every hostile mob nearby (and anything attacking the owner).
 */
public class FamiliarTargetGoal extends net.minecraft.world.entity.ai.goal.Goal implements FamiliarGoal {
    private static final double SCAN_RANGE = 16.0;
    private static final double LEASH = 32.0;

    private final Mob mob;
    private int timer;

    public FamiliarTargetGoal(Mob mob) {
        this.mob = mob;
        setFlags(EnumSet.of(Flag.TARGET));
    }

    @Override
    public boolean canUse() {
        return FamiliarContext.of(mob) != null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public void tick() {
        if (--timer > 0) return;
        timer = 5;
        FamiliarContext ctx = FamiliarContext.of(mob);
        if (ctx == null) return;
        if (ctx.possessed()) {
            if (mob.getTarget() != null) mob.setTarget(null);
            return;
        }
        ServerLevel level = (ServerLevel) mob.level();
        UUID owner = ctx.ownerId();
        long now = level.getGameTime();
        LivingEntity current = mob.getTarget();
        boolean currentOk = valid(ctx, current);

        LivingEntity next = switch (ctx.record().attack) {
            case NEUTRAL -> {
                LivingEntity ordered = FamiliarManager.orderedTarget(level, owner);
                yield valid(ctx, ordered) ? ordered : null;
            }
            case DEFENSIVE -> {
                if (currentOk && FamiliarManager.hasAttacked(owner, current, now)) yield current;
                yield nearest(ctx, FamiliarManager.recentAttackers(level, owner));
            }
            case AGGRESSIVE -> {
                if (currentOk && (isHostile(current) || FamiliarManager.hasAttacked(owner, current, now))) yield current;
                LivingEntity attacker = nearest(ctx, FamiliarManager.recentAttackers(level, owner));
                if (attacker != null) yield attacker;
                List<LivingEntity> hostiles = level.getEntitiesOfClass(LivingEntity.class,
                        mob.getBoundingBox().inflate(SCAN_RANGE), e -> isHostile(e) && !FamiliarManager.isSummonedFamiliar(e));
                yield nearest(ctx, hostiles);
            }
        };
        if (next != current) mob.setTarget(next);
    }

    private static boolean isHostile(LivingEntity e) {
        return e instanceof Enemy && !(e instanceof Player);
    }

    private boolean valid(FamiliarContext ctx, @Nullable LivingEntity t) {
        if (!FamiliarCombat.isValidTarget(mob, t, ctx.ownerId())) return false;
        // Following familiars do not chase targets too far away from their owner.
        if (ctx.record().movement == MovementMode.FOLLOW && ctx.ownerNearby() && t.distanceToSqr(ctx.owner()) > LEASH * LEASH) return false;
        // Staying familiars only consider what they could reach without moving much.
        return ctx.record().movement != MovementMode.STAY || mob.distanceToSqr(t) <= 20 * 20;
    }

    @Nullable
    private LivingEntity nearest(FamiliarContext ctx, List<LivingEntity> candidates) {
        LivingEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (LivingEntity e : candidates) {
            if (!valid(ctx, e)) continue;
            double d = mob.distanceToSqr(e);
            if (d < bestD) {
                bestD = d;
                best = e;
            }
        }
        return best;
    }
}
