package com.example.modpackupdater.client.ui;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Update screen shell. Stage 2 only draws the title; the mod list, download buttons and
 * progress reporting are added in later stages.
 */
public class ModpackUpdateScreen extends Screen {
    private static final Component TITLE = Component.translatable("gui.modpackupdater.update_screen.title");
    private static final int TITLE_COLOR = 0xFFFFFF;
    private static final int TITLE_Y = 20;

    public ModpackUpdateScreen() {
        super(TITLE);
    }

    @Override
    protected void init() {
        super.init();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TITLE_COLOR);
    }

    /** The title screen stays behind us, so this screen must not pause the game. */
    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
