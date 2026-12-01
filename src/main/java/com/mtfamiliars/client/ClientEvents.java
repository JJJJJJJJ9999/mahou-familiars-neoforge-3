package com.mtfamiliars.client;

import com.mtfamiliars.client.screen.FamiliarInventoryScreen;
import com.mtfamiliars.familiar.FamiliarAction;
import com.mtfamiliars.network.Network;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

public final class ClientEvents {
    private ClientEvents() {}

    public static void register(IEventBus bus) {
        bus.addListener(EventPriority.NORMAL, false, ClientTickEvent.Post.class, ClientEvents::onClientTick);
        bus.addListener(EventPriority.LOWEST, false, MovementInputUpdateEvent.class, ClientEvents::onMovementInput);
        bus.addListener(EventPriority.NORMAL, false, ViewportEvent.ComputeCameraAngles.class, ClientEvents::onCameraAngles);
        bus.addListener(EventPriority.HIGHEST, false, InputEvent.InteractionKeyMappingTriggered.class, ClientEvents::onInteraction);
        bus.addListener(EventPriority.NORMAL, false, RenderHandEvent.class, ClientEvents::onRenderHand);
        bus.addListener(EventPriority.HIGH, false, RenderLivingEvent.Pre.class, GhostRenderer::onRenderLivingPre);
        bus.addListener(EventPriority.NORMAL, false, ScreenEvent.Opening.class, e -> CompendiumPatch.onScreenOpening(e.getNewScreen()));
        bus.addListener(EventPriority.NORMAL, false, ClientPlayerNetworkEvent.LoggingOut.class, e -> {
            ClientPossession.stopLocal();
            ClientFamiliarData.reset();
            ClientGhosts.clear();
        });
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

        while (Keybinds.OPEN_INVENTORY.consumeClick()) {
            if (mc.screen == null && !ClientPossession.active()) {
                Network.requestSync();
                mc.setScreen(new FamiliarInventoryScreen());
            }
        }
        while (Keybinds.SIGNAL_ATTACK.consumeClick()) {
            if (mc.screen == null && !ClientPossession.active()) {
                Entity target = ClientPossession.pick(mc.player, mc.player.getEyePosition(), mc.player.getViewVector(1.0f), 64.0, e -> true);
                if (target != null) Network.sendSignal(target.getId());
                else mc.gui.setOverlayMessage(Component.translatable("msg.mahou_familiars.signal_nothing"), false);
            }
        }
        while (Keybinds.EXIT_EXPERIENCE.consumeClick()) {
            if (ClientPossession.active()) {
                Network.sendAction(FamiliarAction.STOP_EXPERIENCE, null);
                ClientPossession.stopLocal();
            }
        }
        ClientPossession.tick(mc);
    }

    private static void onMovementInput(MovementInputUpdateEvent event) {
        if (ClientPossession.active()) ClientPossession.captureInput(event.getInput());
    }

    private static void onCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (!ClientPossession.active()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        float pt = (float) event.getPartialTick();
        event.setYaw(mc.player.getViewYRot(pt));
        event.setPitch(mc.player.getViewXRot(pt));
    }

    private static void onInteraction(InputEvent.InteractionKeyMappingTriggered event) {
        if (!ClientPossession.active()) return;
        event.setCanceled(true);
        event.setSwingHand(false);
        if (event.isAttack()) ClientPossession.attack();
    }

    private static void onRenderHand(RenderHandEvent event) {
        if (ClientPossession.active()) event.setCanceled(true);
    }
}
