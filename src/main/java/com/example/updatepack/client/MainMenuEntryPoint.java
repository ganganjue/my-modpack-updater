package com.example.updatepack.client;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.client.ui.UpdateStatus;
import com.example.updatepack.client.ui.UpdatepackScreen;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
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
@EventBusSubscriber(modid = Updatepack.MODID, value = Dist.CLIENT)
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
    /** Distance between our button and the "3 updates available" line below it. */
    private static final int HINT_GAP = 4;

    private static final int COLOR_READY = 0xFF7CE38B;
    private static final int COLOR_UPDATES = 0xFFFFC85C;
    private static final int COLOR_OK = 0xFF9AA0A6;
    private static final int COLOR_ERROR = 0xFFFF6B6B;

    /** Title screen the hint belongs to, and the y coordinate to draw it at. */
    @Nullable
    private static Screen hintScreen;
    private static int hintY;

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

        int rowY = findFreeRowY(screen);
        Button updateButton = Button.builder(
                Component.translatable("gui.updatepack.update_button"),
                button -> Minecraft.getInstance().setScreen(new UpdatepackScreen()))
                .bounds(screen.width / 2 - BUTTON_WIDTH / 2, rowY, BUTTON_WIDTH, BUTTON_HEIGHT)
                .build();

        // Remember where to draw the update hint, then start the once-per-launch check.
        hintScreen = screen;
        hintY = rowY + BUTTON_HEIGHT + HINT_GAP;
        UpdateCheck.ensure();

        // ScreenEvent.Init.Post#addListener wires the widget into children, renderables and
        // narratables, so the button is both drawn and clickable.
        event.addListener(updateButton);
    }

    /**
     * Draws one line under our button telling the player whether anything needs updating.
     *
     * <p>Runs on the title screen only, and only once the start-up check produced a result.</p>
     */
    @SubscribeEvent
    public static void onScreenRender(ScreenEvent.Render.Post event) {
        if (event.getScreen() != hintScreen || FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        UpdateCheck.Result result = UpdateCheck.latest();

        // Rows only exist after the update screen has been opened at least once; once they do they
        // are the most accurate source, because a finished download changes the answer without a
        // new check.
        int staged = UpdateSession.count(UpdateStatus.PENDING_RESTART);
        int downloading = UpdateSession.count(UpdateStatus.DOWNLOADING);
        int updatable = UpdateSession.hasItems()
                ? UpdateSession.count(UpdateStatus.UPDATABLE)
                : (result == null ? 0 : UpdateCheck.countUpdatable(result.items()));

        Component line;
        int color;
        if (staged > 0) {
            line = Component.translatable("gui.updatepack.main_menu.restart", String.valueOf(staged));
            color = COLOR_READY;
        } else if (downloading > 0) {
            line = Component.translatable("gui.updatepack.main_menu.downloading");
            color = COLOR_UPDATES;
        } else if (result == null) {
            return;
        } else if (result.failed()) {
            line = Component.translatable("gui.updatepack.main_menu.failed");
            color = COLOR_ERROR;
        } else if (updatable > 0) {
            line = Component.translatable("gui.updatepack.main_menu.updates", String.valueOf(updatable));
            color = COLOR_UPDATES;
        } else {
            line = Component.translatable("gui.updatepack.main_menu.up_to_date");
            color = COLOR_OK;
        }

        GuiGraphics graphics = event.getGuiGraphics();
        graphics.drawCenteredString(Minecraft.getInstance().font, line,
                event.getScreen().width / 2, hintY, color);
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
