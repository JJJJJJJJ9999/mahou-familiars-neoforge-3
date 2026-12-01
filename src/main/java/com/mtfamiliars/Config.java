package com.mtfamiliars;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class Config {
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.IntValue BASE_SLOTS;
    public static final ModConfigSpec.IntValue MAX_SLOTS;
    public static final ModConfigSpec.IntValue MAHOU_PER_SLOT;
    public static final ModConfigSpec.IntValue EXPERIENCE_RANGE;
    public static final ModConfigSpec.IntValue FOLLOW_TELEPORT_DISTANCE;
    public static final ModConfigSpec.BooleanValue SUMMONS_DROP_LOOT;
    public static final ModConfigSpec.IntValue REVIVE_COST;
    public static final ModConfigSpec.DoubleValue PASSIVE_HEAL_AMOUNT;
    public static final ModConfigSpec.IntValue PASSIVE_HEAL_INTERVAL;
    public static final ModConfigSpec.BooleanValue PASSIVE_HEAL_OVERWORLD_ONLY;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        b.push("familiars");
        BASE_SLOTS = b.comment("Familiar inventory slots every player starts with.")
                .defineInRange("baseSlots", 6, 1, 15);
        MAX_SLOTS = b.comment("Maximum familiar inventory slots (the GUI shows at most 15).")
                .defineInRange("maxSlots", 15, 1, 15);
        MAHOU_PER_SLOT = b.comment("One extra familiar slot is unlocked for every this much maximum mahou (Mahou Tsukai mana).")
                .defineInRange("mahouPerSlot", 3000, 1, Integer.MAX_VALUE);
        EXPERIENCE_RANGE = b.comment("Maximum distance (blocks) at which a player can start 'Experience' (remote control) on a familiar.")
                .defineInRange("experienceRange", 64, 8, 256);
        FOLLOW_TELEPORT_DISTANCE = b.comment("A following familiar further than this many blocks from its owner teleports to a safe spot next to them.")
                .defineInRange("followTeleportDistance", 32, 8, 256);
        SUMMONS_DROP_LOOT = b.comment("If true, summoned familiars drop loot and experience when they die (exploitable).")
                .define("summonsDropLoot", false);
        REVIVE_COST = b.comment("Mahou it costs to revive one fallen familiar (shift + right-click its ghost, or Revive All).")
                .defineInRange("reviveMahouCost", 50, 0, Integer.MAX_VALUE);
        PASSIVE_HEAL_AMOUNT = b.comment("HP a summoned familiar regains each heal tick while out of combat (0 disables passive healing).")
                .defineInRange("passiveHealAmount", 1.0, 0.0, 1000.0);
        PASSIVE_HEAL_INTERVAL = b.comment("Ticks between passive heals (20 ticks = 1 second).")
                .defineInRange("passiveHealIntervalTicks", 40, 1, 72000);
        PASSIVE_HEAL_OVERWORLD_ONLY = b.comment("If true, familiars only heal passively in the Overworld.")
                .define("passiveHealOverworldOnly", true);
        b.pop();
        SPEC = b.build();
    }

    private Config() {}
}
