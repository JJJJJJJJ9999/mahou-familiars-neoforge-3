package com.mtfamiliars.familiar;

import com.mtfamiliars.Config;
import com.mtfamiliars.registry.ModItems;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent;
import com.mtfamiliars.network.Network;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

import java.util.UUID;

public final class FamiliarEvents {
    private FamiliarEvents() {}

    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.EntityInteract.class, FamiliarEvents::onEntityInteract);
        bus.addListener(EventPriority.HIGH, false, PlayerInteractEvent.RightClickBlock.class, FamiliarEvents::onRightClickBlock);
        bus.addListener(EventPriority.LOWEST, false, LivingDeathEvent.class, FamiliarEvents::onDeath);
        bus.addListener(EventPriority.NORMAL, false, LivingDropsEvent.class, FamiliarEvents::onDrops);
        bus.addListener(EventPriority.NORMAL, false, LivingExperienceDropEvent.class, FamiliarEvents::onXp);
        bus.addListener(EventPriority.NORMAL, false, EntityJoinLevelEvent.class, FamiliarEvents::onJoin);
        bus.addListener(EventPriority.NORMAL, false, EntityLeaveLevelEvent.class, FamiliarEvents::onLeave);
        bus.addListener(EventPriority.NORMAL, false, LivingChangeTargetEvent.class, FamiliarEvents::onChangeTarget);
        bus.addListener(EventPriority.NORMAL, false, LivingChangeTargetEvent.class, FamiliarEvents::onTargetGhost);
        bus.addListener(EventPriority.NORMAL, false, LivingDamageEvent.Post.class, FamiliarEvents::onHurt);
        bus.addListener(EventPriority.NORMAL, false, PlayerTickEvent.Post.class, FamiliarEvents::onPlayerTick);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedInEvent.class, FamiliarEvents::onLogin);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, FamiliarEvents::onLogout);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerRespawnEvent.class, FamiliarEvents::onRespawn);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerChangedDimensionEvent.class, FamiliarEvents::onChangedDimension);
        bus.addListener(EventPriority.NORMAL, false, PlayerEvent.StartTracking.class, FamiliarEvents::onStartTracking);
        bus.addListener(EventPriority.NORMAL, false, ServerStoppedEvent.class, e -> FamiliarManager.clearRuntime());
    }

    private static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        // Ghosts of fallen familiars: shift + right-click to revive (server knows via tag, client via GhostMark packet).
        boolean ghost = event.getLevel().isClientSide
                ? com.mtfamiliars.client.ClientGhosts.isGhost(event.getTarget().getId())
                : FamiliarManager.isGhost(event.getTarget());
        if (ghost && event.getTarget() instanceof Mob ghostMob) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
            if (event.getHand() == net.minecraft.world.InteractionHand.MAIN_HAND && event.getEntity() instanceof ServerPlayer sp) {
                FamiliarManager.onGhostInteract(sp, ghostMob);
            }
            return;
        }
        ItemStack stack = event.getItemStack();
        if (!stack.is(ModItems.FAMILIARISE_SCROLL.get())) return;
        if (!(event.getTarget() instanceof Mob mob)) return;
        // Stop the mob's own interaction (trading, mounting...) on both sides.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.SUCCESS);
        if (event.getEntity() instanceof ServerPlayer sp) {
            FamiliarManager.tryFamiliarise(sp, mob, stack);
        }
    }

    /** Mahou Tsukai blood circle with Spell Cloth + 2 Powdered Gold + 1 Powdered Eye -> Familiarise scroll. */
    private static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (com.mtfamiliars.compat.ScrollRitual.onRightClickBlock(event.getEntity(), event.getLevel(), event.getPos(), event.getHand())) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.SUCCESS);
        }
    }

    private static void onDeath(LivingDeathEvent event) {
        if (!event.getEntity().level().isClientSide) FamiliarManager.onDeath(event.getEntity());
    }

    private static void onDrops(LivingDropsEvent event) {
        if (!Config.SUMMONS_DROP_LOOT.get() && FamiliarManager.isSummonedFamiliar(event.getEntity())) event.setCanceled(true);
    }

    private static void onXp(LivingExperienceDropEvent event) {
        if (!Config.SUMMONS_DROP_LOOT.get() && FamiliarManager.isSummonedFamiliar(event.getEntity())) event.setCanceled(true);
    }

    private static void onJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide) return;
        if (!FamiliarManager.onJoin(event.getEntity())) event.setCanceled(true);
    }

    private static void onLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide) return;
        FamiliarManager.onLeave(event.getEntity());
    }

    /** Familiars never turn on their owner or on the owner's other familiars. */
    private static void onChangeTarget(LivingChangeTargetEvent event) {
        LivingEntity target = event.getNewAboutToBeSetTarget();
        if (target == null) return;
        UUID owner = FamiliarManager.getOwner(event.getEntity());
        if (owner == null) return;
        if (target.getUUID().equals(owner) || FamiliarManager.isFamiliarOf(target, owner)) event.setCanceled(true);
    }

    /** Nobody targets a ghost. */
    private static void onTargetGhost(LivingChangeTargetEvent event) {
        LivingEntity target = event.getNewAboutToBeSetTarget();
        if (target != null && FamiliarManager.isGhost(target)) event.setCanceled(true);
    }

    private static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer sp && FamiliarManager.isGhost(event.getTarget())) {
            Network.sendGhost(sp, event.getTarget().getId());
        }
    }

    private static void onHurt(LivingDamageEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            FamiliarManager.recordAttacker(p, event.getSource().getEntity());
        }
    }

    private static void onPlayerTick(PlayerTickEvent.Post event) {
        if (event.getEntity() instanceof ServerPlayer sp) FamiliarManager.tickPlayer(sp);
    }

    private static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) FamiliarManager.sync(sp);
    }

    private static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) FamiliarManager.forgetPlayer(sp);
    }

    private static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) FamiliarManager.sync(sp);
    }

    private static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) FamiliarManager.onOwnerChangedDimension(sp);
    }
}
