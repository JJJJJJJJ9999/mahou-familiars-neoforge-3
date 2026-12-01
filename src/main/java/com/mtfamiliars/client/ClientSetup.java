package com.mtfamiliars.client;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;

public final class ClientSetup {
    private ClientSetup() {}

    public static void init(IEventBus modBus) {
        modBus.addListener(ClientSetup::registerKeys);
        ClientEvents.register(NeoForge.EVENT_BUS);
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(Keybinds.OPEN_INVENTORY);
        event.register(Keybinds.SIGNAL_ATTACK);
        event.register(Keybinds.EXIT_EXPERIENCE);
    }
}
