package com.mtfamiliars.familiar;

import com.mtfamiliars.Config;
import com.mtfamiliars.compat.MahouCompat;
import com.mtfamiliars.familiar.ai.FamiliarAI;
import com.mtfamiliars.familiar.ai.FamiliarCombat;
import com.mtfamiliars.network.Network;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.FlyingMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.FlyingPathNavigation;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.Tags;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * All server-side familiar logic: binding with the scroll, turning deaths into parchments, summoning,
 * control-panel actions, attack orders and "experience" (remote control).
 */
public final class FamiliarManager {
    /** On a wild mob hit by the Familiarise scroll: uuid of the player who bound it. */
    public static final String TAG_BIND = "mtf_bind";
    /** On a summoned familiar: uuid of its owner. */
    public static final String TAG_OWNER = "mtf_owner";
    /** On a summoned familiar: id of its parchment (FamiliarRecord). */
    public static final String TAG_RECORD = "mtf_record";
    /** On the ghost of a fallen familiar (no AI, invulnerable, shown translucent to clients). */
    public static final String TAG_GHOST = "mtf_ghost";

    private static final long ATTACKER_MEMORY_TICKS = 20 * 60;

    /** entity uuid -> input, for familiars currently being experienced. */
    private static final Map<UUID, PossessionInput> POSSESSED = new HashMap<>();
    /** player uuid -> entity uuid being experienced. */
    private static final Map<UUID, UUID> POSSESSING = new HashMap<>();
    /** owner uuid -> entity uuid signalled with the attack keybind (used by NEUTRAL familiars). */
    private static final Map<UUID, UUID> ORDERS = new HashMap<>();
    /** owner uuid -> (attacker uuid -> game time of last hit), used by DEFENSIVE / AGGRESSIVE familiars. */
    private static final Map<UUID, Map<UUID, Long>> ATTACKERS = new HashMap<>();

    private FamiliarManager() {}

    public static void clearRuntime() {
        POSSESSED.clear();
        POSSESSING.clear();
        ORDERS.clear();
        ATTACKERS.clear();
    }

    public static FamiliarSavedData data(MinecraftServer server) {
        return FamiliarSavedData.get(server);
    }

    // ------------------------------------------------------------------ tags

    @Nullable
    private static UUID uuidTag(Entity e, String key) {
        CompoundTag t = e.getPersistentData();
        return t.hasUUID(key) ? t.getUUID(key) : null;
    }

    @Nullable public static UUID getOwner(Entity e) { return uuidTag(e, TAG_OWNER); }
    @Nullable public static UUID getRecordId(Entity e) { return uuidTag(e, TAG_RECORD); }
    @Nullable public static UUID getBinder(Entity e) { return uuidTag(e, TAG_BIND); }

    public static boolean isSummonedFamiliar(Entity e) {
        return getOwner(e) != null;
    }

    public static boolean isGhost(Entity e) {
        return e.getPersistentData().getBoolean(TAG_GHOST);
    }

    public static boolean isFamiliarOf(Entity e, UUID owner) {
        return owner.equals(getOwner(e));
    }

    public static boolean isBoss(Entity e) {
        return e instanceof EnderDragon || e instanceof WitherBoss || e.getType().is(Tags.EntityTypes.BOSSES);
    }

    // ------------------------------------------------------------------ capacity

    /** 6 slots + 1 per 3000 max mahou, capped at 15 (all configurable). */
    public static int capacity(ServerPlayer p) {
        int base = Config.BASE_SLOTS.get();
        int max = Config.MAX_SLOTS.get();
        int per = Config.MAHOU_PER_SLOT.get();
        long mahou = Math.max(0, MahouCompat.getMaxMahou(p));
        long cap = base + mahou / Math.max(1, per);
        return (int) Mth.clamp(cap, 1, max);
    }

    public static int usedSlots(FamiliarSavedData d, UUID player) {
        return d.records(player).size() + d.pendingCount(player);
    }

    // ------------------------------------------------------------------ binding

    /** Called when a player right-clicks a mob with the Familiarise scroll (server side). */
    public static void tryFamiliarise(ServerPlayer p, Mob target, ItemStack stack) {
        if (!target.isAlive()) return;
        if (getOwner(target) != null || getBinder(target) != null) {
            msg(p, "already_bound", target.getDisplayName());
            return;
        }
        if (isBoss(target)) {
            msg(p, "cannot_bind", target.getDisplayName());
            return;
        }
        FamiliarSavedData d = data(p.server);
        int cap = capacity(p);
        if (usedSlots(d, p.getUUID()) >= cap) {
            // Inventory full: the scroll does nothing and is NOT consumed.
            msg(p, "inventory_full", cap);
            return;
        }

        target.getPersistentData().putUUID(TAG_BIND, p.getUUID());
        target.setPersistenceRequired();
        d.addPending(target.getUUID(), p.getUUID());
        if (!p.getAbilities().instabuild) stack.shrink(1);

        ServerLevel level = p.serverLevel();
        level.sendParticles(ParticleTypes.ENCHANT, target.getX(), target.getY() + target.getBbHeight() * 0.6, target.getZ(),
                60, target.getBbWidth() * 0.6, target.getBbHeight() * 0.5, target.getBbWidth() * 0.6, 0.6);
        level.playSound(null, target.getX(), target.getY(), target.getZ(), SoundEvents.ENCHANTMENT_TABLE_USE, SoundSource.PLAYERS, 1.0f, 0.8f);
        msg(p, "bound", target.getDisplayName());
        sync(p);
    }

    // ------------------------------------------------------------------ lifecycle events

    public static void onDeath(LivingEntity entity) {
        MinecraftServer server = entity.getServer();
        if (server == null || entity.level().isClientSide) return;
        FamiliarSavedData d = data(server);

        UUID binder = getBinder(entity);
        if (binder != null) {
            // A familiarised mob died (to anyone / anything): its parchment goes to the binder.
            entity.getPersistentData().remove(TAG_BIND);
            d.removePending(entity.getUUID());
            FamiliarRecord r = FamiliarRecord.fromDeath(entity);
            d.records(binder).add(r);
            d.setDirty();
            ServerPlayer owner = server.getPlayerList().getPlayer(binder);
            if (owner != null) {
                owner.level().playSound(null, owner.getX(), owner.getY(), owner.getZ(), SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, 1.0f, 1.0f);
                msg(owner, "parchment_gained", r.name);
                sync(owner);
            }
            return;
        }

        UUID ownerId = getOwner(entity);
        UUID recordId = getRecordId(entity);
        if (ownerId != null && recordId != null) {
            stopPossessionOfEntity(server, entity.getUUID());
            boolean wasGhost = isGhost(entity);
            FamiliarRecord r = d.find(ownerId, recordId);
            if (r != null && entity.getUUID().equals(r.activeEntity)) {
                r.onField = false;
                r.activeEntity = null;
                r.stash = null;
                r.dead = true;
                r.health = 0f;
                d.setDirty();
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(ownerId);
            if (owner != null) {
                if (!wasGhost) msg(owner, "familiar_fallen", entity.getDisplayName());
                sync(owner);
            }
        }
    }

    /** @return false if the entity is a stale copy of a familiar and must not be added to the world. */
    public static boolean onJoin(Entity entity) {
        UUID ownerId = getOwner(entity);
        UUID recordId = getRecordId(entity);
        if (ownerId == null || recordId == null || !(entity instanceof Mob mob)) return true;
        MinecraftServer server = entity.getServer();
        if (server == null) return true;
        FamiliarSavedData d = data(server);
        FamiliarRecord r = d.find(ownerId, recordId);
        if (r == null || !r.onField || !entity.getUUID().equals(r.activeEntity)) {
            return false; // dismissed, released or re-summoned elsewhere
        }
        if (r.stash != null) {
            r.stash = null;
            d.setDirty();
        }
        if (isGhost(mob)) makeGhost(mob);
        else FamiliarAI.apply(mob);
        return true;
    }

    public static void onLeave(Entity entity) {
        Entity.RemovalReason reason = entity.getRemovalReason();
        MinecraftServer server = entity.getServer();
        if (reason == null || server == null) return;
        FamiliarSavedData d = data(server);

        if (reason == Entity.RemovalReason.DISCARDED && getBinder(entity) != null) {
            UUID binder = d.removePending(entity.getUUID());
            ServerPlayer p = binder == null ? null : server.getPlayerList().getPlayer(binder);
            if (p != null) sync(p);
        }

        UUID ownerId = getOwner(entity);
        UUID recordId = getRecordId(entity);
        if (ownerId == null || recordId == null) return;
        FamiliarRecord r = d.find(ownerId, recordId);
        if (r == null || !entity.getUUID().equals(r.activeEntity)) return;

        switch (reason) {
            case UNLOADED_TO_CHUNK, UNLOADED_WITH_PLAYER -> {
                r.stash = FamiliarRecord.snapshot(entity);
                d.setDirty();
                stopPossessionOfEntity(server, entity.getUUID());
            }
            case DISCARDED -> {
                // e.g. despawned by peaceful difficulty or removed by a command
                rememberHealth(r, entity);
                r.onField = false;
                r.activeEntity = null;
                r.stash = null;
                d.setDirty();
                stopPossessionOfEntity(server, entity.getUUID());
                ServerPlayer p = server.getPlayerList().getPlayer(ownerId);
                if (p != null) sync(p);
            }
            default -> {
                // KILLED is handled by onDeath; CHANGED_DIMENSION keeps the same uuid in the new level.
            }
        }
    }

    // ------------------------------------------------------------------ sync

    public static void sync(ServerPlayer p) {
        FamiliarSavedData d = data(p.server);
        List<FamiliarEntry> list = new ArrayList<>();
        for (FamiliarRecord r : d.records(p.getUUID())) {
            FamiliarEntry e = r.toEntry();
            if (r.onField && !r.dead) {
                Mob mob = findActive(p.server, r);
                if (mob != null) {
                    e = new FamiliarEntry(e.id(), e.entityType(), e.name(), e.onField(), e.movement(), e.attack(), false,
                            mob.getHealth(), mob.getMaxHealth());
                }
            }
            list.add(e);
        }
        Network.sendSync(p, capacity(p), d.pendingCount(p.getUUID()), Config.REVIVE_COST.get(),
                MahouCompat.getStoredMahou(p), list);
    }

    // ------------------------------------------------------------------ actions

    public static void handleAction(ServerPlayer p, FamiliarAction action, @Nullable UUID recordId) {
        if (action == FamiliarAction.STOP_EXPERIENCE) {
            stopExperience(p, true);
            return;
        }
        FamiliarSavedData d = data(p.server);
        if (action.global()) {
            switch (action) {
                case SUMMON_ALL -> summonAll(p, d);
                case DISMISS_ALL -> dismissAll(p, d);
                case REVIVE_ALL -> reviveAll(p, d);
                default -> {}
            }
        } else if (recordId == null) {
            if (!action.bulk) return;
            List<FamiliarRecord> onField = new ArrayList<>();
            for (FamiliarRecord r : d.records(p.getUUID())) if (r.onField) onField.add(r);
            if (onField.isEmpty()) {
                msg(p, "none_on_field");
                return;
            }
            for (FamiliarRecord r : onField) apply(p, d, r, action, true);
            msg(p, "bulk." + action.name().toLowerCase(Locale.ROOT), onField.size());
        } else {
            FamiliarRecord r = d.find(p.getUUID(), recordId);
            if (r == null) return;
            apply(p, d, r, action, false);
        }
        d.setDirty();
        sync(p);
    }

    private static void apply(ServerPlayer p, FamiliarSavedData d, FamiliarRecord r, FamiliarAction a, boolean quiet) {
        switch (a) {
            case SUMMON -> summon(p, r);
            case DISMISS -> dismiss(p, r, true);
            case CALL_BACK -> callBack(p, r, quiet);
            case FOLLOW -> setMovement(p, r, MovementMode.FOLLOW, quiet);
            case STAY -> setMovement(p, r, MovementMode.STAY, quiet);
            case NEUTRAL -> setAttack(p, r, AttackMode.NEUTRAL, quiet);
            case DEFENSIVE -> setAttack(p, r, AttackMode.DEFENSIVE, quiet);
            case AGGRESSIVE -> setAttack(p, r, AttackMode.AGGRESSIVE, quiet);
            case EXCHANGE -> exchange(p, r);
            case EXPERIENCE -> startExperience(p, r);
            case RELEASE -> release(p, d, r);
            default -> {}
        }
    }

    private static void summon(ServerPlayer p, FamiliarRecord r) {
        if (r.onField) {
            // Already out somewhere: bring it here instead of duplicating it.
            callBack(p, r, false);
            return;
        }
        ServerLevel level = p.serverLevel();
        Mob mob = spawnFromTag(level, r.entityData, p.position(), p.getYRot());
        if (mob == null) {
            msg(p, "summon_failed", r.name);
            return;
        }
        mob.clearFire();
        mob.removeAllEffects();
        prepareSummon(mob, p.getUUID(), r);
        if (r.dead) makeGhost(mob);
        else applyStoredHealth(mob, r);
        Vec3 spot = safeSpotOr(level, mob, p.position());
        mob.moveTo(spot.x, spot.y, spot.z, p.getYRot(), 0f);
        if (!addToWorld(level, mob, r)) {
            msg(p, "summon_failed", r.name);
            return;
        }
        if (r.dead) {
            ghostEffects(level, spot);
            msg(p, "ghost_appears", r.name, Config.REVIVE_COST.get());
        } else {
            effects(level, spot);
            msg(p, "summoned", r.name);
        }
    }

    private static void dismiss(ServerPlayer p, FamiliarRecord r, boolean message) {
        Mob mob = findActive(p.server, r);
        r.onField = false;
        r.activeEntity = null;
        r.stash = null;
        if (mob != null) {
            rememberHealth(r, mob);
            stopPossessionOfEntity(p.server, mob.getUUID());
            effects((ServerLevel) mob.level(), mob.position());
            mob.discard();
        }
        if (message) msg(p, "dismissed", r.name);
    }

    private static void release(ServerPlayer p, FamiliarSavedData d, FamiliarRecord r) {
        if (r.onField) dismiss(p, r, false);
        d.records(p.getUUID()).remove(r);
        msg(p, "released", r.name);
    }

    /** "Call back": teleport the familiar to the owner right now (works across dimensions / unloaded chunks). */
    private static void callBack(ServerPlayer p, FamiliarRecord r, boolean quiet) {
        if (!r.onField) {
            if (!quiet) msg(p, "not_on_field", r.name);
            return;
        }
        ServerLevel level = p.serverLevel();
        Mob mob = findActive(p.server, r);
        if (mob != null && mob.level() == level) {
            effects(level, mob.position());
            Vec3 spot = safeSpotOr(level, mob, p.position());
            mob.getNavigation().stop();
            mob.setTarget(null);
            mob.teleportTo(spot.x, spot.y, spot.z);
            mob.setDeltaMovement(Vec3.ZERO);
            mob.resetFallDistance();
            effects(level, spot);
        } else {
            CompoundTag snap;
            boolean fresh = false;
            if (mob != null) {
                snap = FamiliarRecord.snapshot(mob);
                stopPossessionOfEntity(p.server, mob.getUUID());
                r.activeEntity = null; // so the discard below is not treated as a dismissal
                mob.discard();
            } else if (r.stash != null) {
                snap = r.stash;
            } else {
                snap = r.entityData;
                fresh = true;
            }
            Mob copy = spawnFromTag(level, snap, p.position(), p.getYRot());
            if (copy == null) {
                r.onField = false;
                r.activeEntity = null;
                msg(p, "summon_failed", r.name);
                return;
            }
            prepareSummon(copy, p.getUUID(), r);
            if (fresh) {
                if (r.dead) makeGhost(copy);
                else applyStoredHealth(copy, r);
            }
            Vec3 spot = safeSpotOr(level, copy, p.position());
            copy.moveTo(spot.x, spot.y, spot.z, p.getYRot(), 0f);
            if (!addToWorld(level, copy, r)) {
                msg(p, "summon_failed", r.name);
                return;
            }
            effects(level, spot);
        }
        if (!quiet) msg(p, "called_back", r.name);
    }

    private static void setMovement(ServerPlayer p, FamiliarRecord r, MovementMode mode, boolean quiet) {
        r.movement = mode;
        Mob mob = findActive(p.server, r);
        if (mob != null) mob.getNavigation().stop();
        if (!quiet) msg(p, "movement_set", r.name, Component.translatable(mode.translationKey()));
    }

    private static void setAttack(ServerPlayer p, FamiliarRecord r, AttackMode mode, boolean quiet) {
        r.attack = mode;
        Mob mob = findActive(p.server, r);
        if (mob != null) mob.setTarget(null);
        if (!quiet) msg(p, "attack_set", r.name, Component.translatable(mode.translationKey()));
    }

    /** Familiar magic: swap places with the familiar. */
    private static void exchange(ServerPlayer p, FamiliarRecord r) {
        Mob mob = findActive(p.server, r);
        if (mob == null) {
            msg(p, r.onField ? "not_reachable" : "not_on_field", r.name);
            return;
        }
        if (r.dead) {
            msg(p, "is_ghost", r.name);
            return;
        }
        if (mob.level() != p.level()) {
            msg(p, "other_dimension", r.name);
            return;
        }
        if (POSSESSING.containsKey(p.getUUID())) stopExperience(p, false);
        ServerLevel level = p.serverLevel();
        Vec3 a = p.position();
        Vec3 b = mob.position();
        effects(level, a);
        effects(level, b);
        mob.getNavigation().stop();
        p.teleportTo(level, b.x, b.y, b.z, p.getYRot(), p.getXRot());
        mob.teleportTo(a.x, a.y, a.z);
        p.resetFallDistance();
        mob.resetFallDistance();
        msg(p, "exchanged", r.name);
    }

    // ------------------------------------------------------------------ experience (remote control)

    private static void startExperience(ServerPlayer p, FamiliarRecord r) {
        Mob mob = findActive(p.server, r);
        if (mob == null) {
            msg(p, r.onField ? "not_reachable" : "not_on_field", r.name);
            return;
        }
        if (r.dead) {
            msg(p, "is_ghost", r.name);
            return;
        }
        if (mob.level() != p.level()) {
            msg(p, "other_dimension", r.name);
            return;
        }
        int range = Config.EXPERIENCE_RANGE.get();
        if (mob.distanceToSqr(p) > (double) range * range) {
            msg(p, "too_far", r.name, range);
            return;
        }
        UUID previous = POSSESSING.remove(p.getUUID());
        if (previous != null) POSSESSED.remove(previous);

        PossessionInput input = new PossessionInput(p.getUUID(), p.getYRot(), p.getXRot());
        input.lastUpdate = p.serverLevel().getGameTime();
        POSSESSING.put(p.getUUID(), mob.getUUID());
        POSSESSED.put(mob.getUUID(), input);
        mob.setTarget(null);
        mob.getNavigation().stop();
        Network.sendPossess(p, mob.getId());
        msg(p, "experience_start", r.name);
    }

    public static void stopExperience(ServerPlayer p, boolean message) {
        UUID entity = POSSESSING.remove(p.getUUID());
        if (entity != null) POSSESSED.remove(entity);
        Network.sendPossess(p, -1);
        if (message && entity != null) msg(p, "experience_end");
    }

    /** Player disconnecting: drop runtime state without sending packets. */
    public static void forgetPlayer(ServerPlayer p) {
        UUID entity = POSSESSING.remove(p.getUUID());
        if (entity != null) POSSESSED.remove(entity);
    }

    public static void stopPossessionOfEntity(MinecraftServer server, UUID entity) {
        PossessionInput in = POSSESSED.remove(entity);
        if (in == null) return;
        POSSESSING.remove(in.player);
        ServerPlayer p = server.getPlayerList().getPlayer(in.player);
        if (p != null) {
            Network.sendPossess(p, -1);
            msg(p, "experience_end");
        }
    }

    @Nullable
    public static PossessionInput getPossession(UUID entity) {
        return POSSESSED.get(entity);
    }

    public static boolean isPossessing(UUID player) {
        return POSSESSING.containsKey(player);
    }

    public static void updateInput(ServerPlayer p, float forward, float strafe, boolean jump, boolean sneak, float yaw, float pitch) {
        UUID entity = POSSESSING.get(p.getUUID());
        if (entity == null) return;
        PossessionInput in = POSSESSED.get(entity);
        if (in == null) return;
        if (!Float.isFinite(forward) || !Float.isFinite(strafe) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
        in.forward = Mth.clamp(forward, -1f, 1f);
        in.strafe = Mth.clamp(strafe, -1f, 1f);
        in.jump = jump;
        in.sneak = sneak;
        in.yaw = Mth.wrapDegrees(yaw);
        in.pitch = Mth.clamp(pitch, -90f, 90f);
        in.lastUpdate = p.serverLevel().getGameTime();
    }

    public static void possessAttack(ServerPlayer p, int targetId) {
        UUID entity = POSSESSING.get(p.getUUID());
        if (entity == null) return;
        ServerLevel level = p.serverLevel();
        if (!(level.getEntity(entity) instanceof Mob mob)) return;
        PossessionInput in = POSSESSED.get(entity);
        if (in == null || in.attackCooldown > 0) return;
        if (!(level.getEntity(targetId) instanceof LivingEntity target)) return;
        if (!FamiliarCombat.isValidTarget(mob, target, p.getUUID())) return;
        boolean ranged = FamiliarCombat.isRanged(mob);
        double max = ranged ? 24.0 : Math.sqrt(FamiliarCombat.meleeReachSqr(mob, target)) + 2.0;
        if (mob.distanceTo(target) > max) return;
        mob.getLookControl().setLookAt(target, 30f, 30f);
        FamiliarCombat.attack(mob, target);
        in.attackCooldown = ranged ? 20 : 10;
    }

    /** Called every server tick for each player. */
    public static void tickPlayer(ServerPlayer p) {
        UUID entity = POSSESSING.get(p.getUUID());
        if (entity != null) {
            Entity e = p.serverLevel().getEntity(entity);
            int range = Config.EXPERIENCE_RANGE.get() + 16;
            if (!(e instanceof Mob) || !e.isAlive() || !p.isAlive() || e.distanceToSqr(p) > (double) range * range) {
                stopExperience(p, true);
            }
        }
        // Ghosts shimmer so they are visible even for mobs whose renderer we cannot make translucent.
        if (p.tickCount % 10 == 0) {
            for (FamiliarRecord r : data(p.server).records(p.getUUID())) {
                if (!r.onField || !r.dead) continue;
                Mob ghost = findActive(p.server, r);
                if (ghost != null && ghost.level() instanceof ServerLevel gl) {
                    gl.sendParticles(ParticleTypes.SOUL, ghost.getX(), ghost.getY() + ghost.getBbHeight() * 0.5, ghost.getZ(),
                            1, ghost.getBbWidth() * 0.4, ghost.getBbHeight() * 0.4, ghost.getBbWidth() * 0.4, 0.01);
                }
            }
        }
        // Following familiars that were left behind in unloaded chunks / other dimensions catch up.
        if (p.tickCount % 40 == 0) {
            FamiliarSavedData d = data(p.server);
            boolean changed = false;
            for (FamiliarRecord r : d.records(p.getUUID())) {
                if (!r.onField || r.dead || r.movement != MovementMode.FOLLOW) continue;
                Mob mob = findActive(p.server, r);
                if ((mob == null && r.stash != null) || (mob != null && mob.level() != p.level())) {
                    callBack(p, r, true);
                    changed = true;
                }
            }
            if (changed) {
                d.setDirty();
                sync(p);
            }
        }
    }

    // ------------------------------------------------------------------ attack orders

    /** Attack signal keybind: NEUTRAL familiars attack the entity the player looked at. */
    public static void signal(ServerPlayer p, int entityId) {
        ServerLevel level = p.serverLevel();
        Entity e = level.getEntity(entityId);
        if (!(e instanceof LivingEntity target) || !target.isAlive() || target == p
                || isFamiliarOf(target, p.getUUID()) || isGhost(target) || target.distanceToSqr(p) > 96 * 96) {
            msg(p, "signal_invalid");
            return;
        }
        ORDERS.put(p.getUUID(), target.getUUID());
        long count = data(p.server).records(p.getUUID()).stream()
                .filter(r -> r.onField && r.attack == AttackMode.NEUTRAL).count();
        level.sendParticles(ParticleTypes.ANGRY_VILLAGER, target.getX(), target.getY() + target.getBbHeight() + 0.3, target.getZ(),
                4, 0.3, 0.2, 0.3, 0.0);
        if (count == 0) msg(p, "signal_no_neutral", target.getDisplayName());
        else msg(p, "signal_sent", count, target.getDisplayName());
    }

    @Nullable
    public static LivingEntity orderedTarget(ServerLevel level, UUID owner) {
        UUID id = ORDERS.get(owner);
        if (id == null) return null;
        Entity e = level.getEntity(id);
        if (e instanceof LivingEntity le) {
            if (le.isAlive()) return le;
            ORDERS.remove(owner);
        }
        return null;
    }

    public static void recordAttacker(Player victim, @Nullable Entity attacker) {
        if (!(attacker instanceof LivingEntity) || attacker == victim || isFamiliarOf(attacker, victim.getUUID())) return;
        ATTACKERS.computeIfAbsent(victim.getUUID(), k -> new HashMap<>()).put(attacker.getUUID(), victim.level().getGameTime());
    }

    public static boolean hasAttacked(UUID owner, Entity entity, long now) {
        Map<UUID, Long> m = ATTACKERS.get(owner);
        if (m == null) return false;
        Long t = m.get(entity.getUUID());
        return t != null && now - t <= ATTACKER_MEMORY_TICKS;
    }

    public static List<LivingEntity> recentAttackers(ServerLevel level, UUID owner) {
        Map<UUID, Long> m = ATTACKERS.get(owner);
        if (m == null || m.isEmpty()) return List.of();
        long now = level.getGameTime();
        List<LivingEntity> out = new ArrayList<>();
        Iterator<Map.Entry<UUID, Long>> it = m.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> en = it.next();
            if (now - en.getValue() > ATTACKER_MEMORY_TICKS) {
                it.remove();
                continue;
            }
            Entity e = level.getEntity(en.getKey());
            if (e instanceof LivingEntity le && le.isAlive()) out.add(le);
        }
        return out;
    }

    // ------------------------------------------------------------------ follow across dimensions

    public static void onOwnerChangedDimension(ServerPlayer p) {
        stopExperience(p, false);
        FamiliarSavedData d = data(p.server);
        for (FamiliarRecord r : d.records(p.getUUID())) {
            if (r.onField && !r.dead && r.movement == MovementMode.FOLLOW) callBack(p, r, true);
        }
        d.setDirty();
        sync(p);
    }

    // ------------------------------------------------------------------ ghosts & revival

    /** Turns a freshly created familiar entity into its ghost: frozen, untouchable, translucent. */
    private static void makeGhost(Mob mob) {
        mob.getPersistentData().putBoolean(TAG_GHOST, true);
        mob.setNoAi(true);
        mob.setInvulnerable(true);
        mob.setInvisible(true); // the client draws it translucent instead (GhostRenderer)
        mob.setSilent(true);
        mob.setNoGravity(true);
        mob.setTarget(null);
        mob.setDeltaMovement(Vec3.ZERO);
        mob.setHealth(mob.getMaxHealth());
    }

    private static void applyStoredHealth(Mob mob, FamiliarRecord r) {
        float max = mob.getMaxHealth();
        mob.setHealth(r.health > 0 ? Math.min(r.health, max) : max);
        r.maxHealth = max;
    }

    private static void rememberHealth(FamiliarRecord r, Entity entity) {
        if (r.dead || isGhost(entity) || !(entity instanceof LivingEntity le) || !le.isAlive()) return;
        r.health = le.getHealth();
        r.maxHealth = le.getMaxHealth();
    }

    /** Owner shift + right-clicks a ghost. */
    public static void onGhostInteract(ServerPlayer p, Mob ghost) {
        UUID owner = getOwner(ghost);
        UUID recordId = getRecordId(ghost);
        if (owner == null || recordId == null) return;
        if (!owner.equals(p.getUUID())) {
            msg(p, "ghost_not_yours");
            return;
        }
        int cost = Config.REVIVE_COST.get();
        if (!p.isShiftKeyDown()) {
            msg(p, "ghost_hint", cost);
            return;
        }
        FamiliarSavedData d = data(p.server);
        FamiliarRecord r = d.find(owner, recordId);
        if (r == null || !r.dead) return;
        if (!MahouCompat.trySpend(p, cost)) {
            msg(p, "not_enough_mahou", cost);
            return;
        }
        revive(p, r);
        msg(p, "revived", r.name, cost);
        d.setDirty();
        sync(p);
    }

    /** Brings a fallen familiar back. If its ghost is on the field it is replaced by the living familiar. */
    private static void revive(ServerPlayer p, FamiliarRecord r) {
        r.dead = false;
        r.health = -1f; // revived at full health
        Mob ghost = findActive(p.server, r);
        if (ghost == null || !isGhost(ghost)) {
            if (r.onField && ghost == null) {
                // Ghost is in an unloaded chunk: the stale copy will be dropped when it loads.
                r.onField = false;
                r.activeEntity = null;
                r.stash = null;
            }
            return;
        }
        ServerLevel level = (ServerLevel) ghost.level();
        Vec3 pos = ghost.position();
        float yaw = ghost.getYRot();
        r.activeEntity = null; // so discarding the ghost is not treated as a dismissal
        ghost.discard();
        Mob mob = spawnFromTag(level, r.entityData, pos, yaw);
        if (mob == null) {
            r.onField = false;
            return;
        }
        prepareSummon(mob, p.getUUID(), r);
        applyStoredHealth(mob, r);
        mob.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
        if (!addToWorld(level, mob, r)) {
            r.onField = false;
            return;
        }
        level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, pos.x, pos.y + mob.getBbHeight() * 0.5, pos.z, 40, 0.4, 0.6, 0.4, 0.3);
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.ZOMBIE_VILLAGER_CURE, SoundSource.NEUTRAL, 0.8f, 1.2f);
    }

    private static void summonAll(ServerPlayer p, FamiliarSavedData d) {
        int n = 0;
        for (FamiliarRecord r : new ArrayList<>(d.records(p.getUUID()))) {
            if (r.onField) continue;
            summon(p, r);
            if (r.onField) n++;
        }
        msg(p, n == 0 ? "none_resting" : "bulk.summon_all", n);
    }

    private static void dismissAll(ServerPlayer p, FamiliarSavedData d) {
        int n = 0;
        for (FamiliarRecord r : new ArrayList<>(d.records(p.getUUID()))) {
            if (!r.onField) continue;
            dismiss(p, r, false);
            n++;
        }
        msg(p, n == 0 ? "none_on_field" : "bulk.dismiss_all", n);
    }

    private static void reviveAll(ServerPlayer p, FamiliarSavedData d) {
        int cost = Config.REVIVE_COST.get();
        int fallen = 0;
        int revived = 0;
        for (FamiliarRecord r : new ArrayList<>(d.records(p.getUUID()))) {
            if (!r.dead) continue;
            fallen++;
            if (!MahouCompat.trySpend(p, cost)) continue;
            revive(p, r);
            revived++;
        }
        if (fallen == 0) msg(p, "none_fallen");
        else if (revived < fallen) msg(p, "revive_all_partial", revived, fallen, cost * revived);
        else msg(p, "bulk.revive_all", revived, cost * revived);
    }

    // ------------------------------------------------------------------ helpers

    @Nullable
    public static Mob findActive(MinecraftServer server, FamiliarRecord r) {
        if (!r.onField || r.activeEntity == null) return null;
        for (ServerLevel level : server.getAllLevels()) {
            Entity e = level.getEntity(r.activeEntity);
            if (e instanceof Mob m && m.isAlive()) return m;
        }
        return null;
    }

    @Nullable
    private static Mob spawnFromTag(ServerLevel level, CompoundTag tag, Vec3 pos, float yaw) {
        CompoundTag copy = tag.copy();
        copy.remove("UUID");
        Optional<Entity> opt = EntityType.create(copy, level);
        if (opt.isEmpty() || !(opt.get() instanceof Mob mob)) return null;
        mob.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
        mob.setYHeadRot(yaw);
        return mob;
    }

    private static void prepareSummon(Mob mob, UUID owner, FamiliarRecord r) {
        CompoundTag t = mob.getPersistentData();
        t.remove(TAG_BIND);
        t.putUUID(TAG_OWNER, owner);
        t.putUUID(TAG_RECORD, r.id);
        mob.setPersistenceRequired();
        mob.setDeltaMovement(Vec3.ZERO);
        mob.resetFallDistance();
        mob.setTarget(null);
    }

    private static boolean addToWorld(ServerLevel level, Mob mob, FamiliarRecord r) {
        r.onField = true;
        r.activeEntity = mob.getUUID();
        r.stash = null;
        if (!level.addFreshEntity(mob)) {
            r.onField = false;
            r.activeEntity = null;
            return false;
        }
        return true;
    }

    private static final int[] DY = {0, 1, -1, 2, -2};

    private static Vec3 safeSpotOr(ServerLevel level, Entity e, Vec3 around) {
        Vec3 v = safeSpot(level, e, around);
        return v != null ? v : around;
    }

    /** A nearby position where the entity fits, stands on solid ground and is not in fire/lava/water. */
    @Nullable
    public static Vec3 safeSpot(ServerLevel level, Entity e, Vec3 around) {
        RandomSource rand = level.getRandom();
        for (int i = 0; i < 24; i++) {
            int dx = rand.nextInt(7) - 3;
            int dz = rand.nextInt(7) - 3;
            if (Math.abs(dx) < 2 && Math.abs(dz) < 2) continue;
            BlockPos base = BlockPos.containing(around.x + dx, around.y, around.z + dz);
            for (int dy : DY) {
                BlockPos bp = base.above(dy);
                if (isSafe(level, e, bp)) return Vec3.atBottomCenterOf(bp);
            }
        }
        return null;
    }

    private static boolean isSafe(ServerLevel level, Entity e, BlockPos pos) {
        if (!level.isLoaded(pos)) return false;
        BlockPos below = pos.below();
        BlockState under = level.getBlockState(below);
        boolean flyer = e.isNoGravity() || e instanceof FlyingMob
                || (e instanceof Mob m && m.getNavigation() instanceof FlyingPathNavigation);
        if (!flyer && !under.isFaceSturdy(level, below, Direction.UP)) return false;
        if (isHazard(under) || isHazard(level.getBlockState(pos))) return false;
        AABB box = e.getBoundingBox().move(Vec3.atBottomCenterOf(pos).subtract(e.position()));
        return level.noCollision(e, box) && !level.containsAnyLiquid(box);
    }

    private static boolean isHazard(BlockState s) {
        return s.is(BlockTags.FIRE) || s.is(BlockTags.CAMPFIRES) || s.is(Blocks.MAGMA_BLOCK) || s.is(Blocks.CACTUS)
                || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.POWDER_SNOW) || s.is(Blocks.LAVA) || s.is(Blocks.WITHER_ROSE);
    }

    private static void effects(ServerLevel level, Vec3 pos) {
        level.sendParticles(ParticleTypes.WITCH, pos.x, pos.y + 0.6, pos.z, 25, 0.4, 0.6, 0.4, 0.05);
        level.sendParticles(ParticleTypes.PORTAL, pos.x, pos.y + 0.6, pos.z, 30, 0.4, 0.6, 0.4, 0.4);
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.ENDERMAN_TELEPORT, SoundSource.NEUTRAL, 0.6f, 1.3f);
    }

    private static void ghostEffects(ServerLevel level, Vec3 pos) {
        level.sendParticles(ParticleTypes.SOUL, pos.x, pos.y + 0.6, pos.z, 20, 0.4, 0.6, 0.4, 0.03);
        level.sendParticles(ParticleTypes.SCULK_SOUL, pos.x, pos.y + 0.4, pos.z, 8, 0.3, 0.3, 0.3, 0.02);
        level.playSound(null, pos.x, pos.y, pos.z, SoundEvents.PHANTOM_AMBIENT, SoundSource.NEUTRAL, 0.5f, 0.6f);
    }

    static void msg(ServerPlayer p, String key, Object... args) {
        p.displayClientMessage(Component.translatable("msg.mahou_familiars." + key, args), true);
    }
}
