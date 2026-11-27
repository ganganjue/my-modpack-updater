package com.example.modpackupdater.client;

import com.example.modpackupdater.ModpackUpdater;
import com.example.modpackupdater.client.ui.ModpackUpdateScreen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * Adds the modpack update entry to the vanilla title screen.
 *
 * <p>Client only: the class is not even loaded on a dedicated server, and the
 * {@link FMLEnvironment#dist} check is kept as a second line of defence before any
 * client screen class is touched.</p>
 */
@EventBusSubscriber(modid = ModpackUpdater.MODID, value = Dist.CLIENT)
public final class MainMenuEntryPoint {
    /**
     * Matches the width of the vanilla button column (singleplayer / multiplayer / realms /
     * the "Mods" button NeoForge adds), so the new row reads as part of the main menu.
     */
    private static final int BUTTON_WIDTH = 200;
    private static final int BUTTON_HEIGHT = 20;
    /** Vertical gap between the vanilla button block and our row. */
    private static final int ROW_GAP = 12;
    /** Widgets whose bottom edge is this close to the screen bottom are pinned bars (e.g. the copyright line). */
    private static final int BOTTOM_PINNED_MARGIN = 20;

    private MainMenuEntryPoint() {}

    @SubscribeEvent
    public static void onScreenInit(ScreenEvent.Init.Post event) {
        // Only the title screen: PauseScreen, InventoryScreen etc. must never get this button.
        if (!(event.getScreen() instanceof TitleScreen screen)) {
            return;
        }
        // Defensive: never touch client GUI code outside the physical client.
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }

        Button updateButton = Button.builder(
                Component.translatable("gui.modpackupdater.update_button"),
                button -> Minecraft.getInstance().setScreen(new ModpackUpdateScreen()))
                .bounds(screen.width / 2 - BUTTON_WIDTH / 2, findFreeRowY(screen), BUTTON_WIDTH, BUTTON_HEIGHT)
                .build();

        // ScreenEvent.Init.Post#addListener wires the widget into children, renderables and
        // narratables, so the button is both drawn and clickable.
        event.addListener(updateButton);
    }

    /**
     * Places our row right below every button already on the screen.
     *
     * <p>The vanilla layout is not fixed: NeoForge itself inserts a full width "Mods" button
     * and shifts the options row down by 22px, and other mods may add their own rows. Rather
     * than hardcoding {@code height / 4 + ...}, we measure what is already there.</p>
     */
    private static int findFreeRowY(Screen screen) {
        int lowestBottom = 0;
        for (GuiEventListener child : screen.children()) {
            if (!(child instanceof AbstractWidget widget) || !widget.visible) {
                continue;
            }
            int bottom = widget.getY() + widget.getHeight();
            // Skip widgets pinned to the bottom edge (copyright line, debug bars).
            if (bottom > screen.height - BOTTOM_PINNED_MARGIN) {
                continue;
            }
            lowestBottom = Math.max(lowestBottom, bottom);
        }

        int y = lowestBottom + ROW_GAP;
        // Never let the button leave the screen on very small windows.
        return Math.min(y, screen.height - BUTTON_HEIGHT - 4);
    }
}
