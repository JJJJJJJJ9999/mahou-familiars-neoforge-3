package com.mtfamiliars.familiar.ai;

import net.minecraft.world.entity.Mob;

/** Installs familiar behaviour on a summoned mob (called every time it joins a level). */
public final class FamiliarAI {
    private FamiliarAI() {}

    public static void apply(Mob mob) {
        boolean already = mob.goalSelector.getAvailableGoals().stream().anyMatch(w -> w.getGoal() instanceof FamiliarGoal);
        if (already) return;

        // Forget the mob's own targeting (so hostile mobs stop hunting players) and use ours.
        mob.targetSelector.removeAllGoals(g -> true);
        mob.setTarget(null);

        mob.goalSelector.addGoal(-2, new PossessedGoal(mob));
        mob.goalSelector.addGoal(-1, new StayGoal(mob));
        mob.goalSelector.addGoal(1, new FamiliarAttackGoal(mob));
        mob.goalSelector.addGoal(2, new FollowOwnerFamiliarGoal(mob));
        mob.goalSelector.addGoal(0, new FamiliarRegenGoal(mob));
        mob.targetSelector.addGoal(1, new FamiliarTargetGoal(mob));
    }
}
