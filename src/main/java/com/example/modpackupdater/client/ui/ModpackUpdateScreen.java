package com.example.modpackupdater.client.ui;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.example.modpackupdater.ModpackUpdater;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Modpack update screen.
 *
 * <p>Stage 3 is a static shell: the list is filled with mocked {@link ModUpdateItem}s and no
 * network or download code runs. Clicking a row button only logs.</p>
 */
public class ModpackUpdateScreen extends Screen {
    private static final Component TITLE = Component.translatable("gui.modpackupdater.update_screen.title");
    private static final Component CHECKING = Component.translatable("gui.modpackupdater.checking");
    private static final Component PENDING_HINT = Component.translatable("gui.modpackupdater.hint.pending");

    private static final int TITLE_Y = 18;
    private static final int SUMMARY_Y = 34;
    private static final int LIST_TOP = 52;
    private static final int FOOTER_HEIGHT = 40;

    private static final int ENTRY_HEIGHT = 36;
    private static final int ROW_MAX_WIDTH = 420;
    private static final int ROW_BUTTON_WIDTH = 90;
    private static final int BUTTON_HEIGHT = 20;

    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int SUBTLE_TEXT_COLOR = 0xFFA0A0A0;
    private static final int ERROR_TEXT_COLOR = 0xFFFF6B6B;

    private static final String MOCK_SHA256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String MOCK_URL_BASE = "https://github.com/OWNER/REPO/releases/download/v1.0.1/";

    private final List<ModUpdateItem> items = new ArrayList<>();
    private Component stateSummary = CHECKING;
    @Nullable
    private ModList modList;

    public ModpackUpdateScreen() {
        super(TITLE);
    }

    @Override
    protected void init() {
        super.init();
        this.loadMockItems();

        int listHeight = Math.max(ENTRY_HEIGHT * 2, this.height - LIST_TOP - FOOTER_HEIGHT);
        this.modList = this.addRenderableWidget(
                new ModList(this.minecraft, this.width, listHeight, LIST_TOP, ENTRY_HEIGHT));
        for (ModUpdateItem item : this.items) {
            this.modList.addItem(item);
        }

        int footerY = this.height - 28;
        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.modpackupdater.button.update_all"),
                        button -> ModpackUpdater.LOGGER.info("clicked update all"))
                .bounds(this.width / 2 - 124, footerY, 120, BUTTON_HEIGHT)
                .build());
        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.modpackupdater.button.close"),
                        button -> this.onClose())
                .bounds(this.width / 2 + 4, footerY, 120, BUTTON_HEIGHT)
                .build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TEXT_COLOR);
        graphics.drawCenteredString(this.font, this.stateSummary, this.width / 2, SUMMARY_Y, SUBTLE_TEXT_COLOR);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /** Called by later stages once the manifest has been read. */
    public void setStateSummary(Component summary) {
        this.stateSummary = summary;
    }

    /**
     * Hardcoded demo data for stage 3: two updatable mods, one already staged, one up to date
     * and one failure. Replaced by real manifest data in stage 4.
     */
    private void loadMockItems() {
        this.items.clear();
        this.items.add(new ModUpdateItem("create-1.21.1-6.0.4.jar", "6.0.4", "6.0.6",
                MOCK_URL_BASE + "create-1.21.1-6.0.6.jar", MOCK_SHA256, UpdateStatus.UPDATABLE, null));
        this.items.add(new ModUpdateItem("jei-1.21.1-19.21.0.247.jar", "19.21.0.247", "19.21.0.248",
                MOCK_URL_BASE + "jei-1.21.1-19.21.0.248.jar", MOCK_SHA256, UpdateStatus.UPDATABLE, null));
        this.items.add(new ModUpdateItem("appleskin-neoforge-1.21.1-3.0.6.jar", "3.0.6", "3.0.7",
                MOCK_URL_BASE + "appleskin-neoforge-1.21.1-3.0.7.jar", MOCK_SHA256, UpdateStatus.PENDING_RESTART, null));
        this.items.add(new ModUpdateItem("curios-neoforge-9.0.1+1.21.1.jar", "9.0.1+1.21.1", "9.0.1+1.21.1",
                MOCK_URL_BASE + "curios-neoforge-9.0.1+1.21.1.jar", MOCK_SHA256, UpdateStatus.UP_TO_DATE, null));
        this.items.add(new ModUpdateItem("farmers-delight-1.21.1-1.2.6.jar", "1.2.6", "1.2.7",
                MOCK_URL_BASE + "farmers-delight-1.21.1-1.2.7.jar", MOCK_SHA256, UpdateStatus.FAILED, "download timed out (mock)"));
    }

    /**
     * Scrolling list of mod rows. Entries own their button instance; the button is created once
     * and only repositioned while rendering, never rebuilt per frame.
     */
    private static class ModList extends ContainerObjectSelectionList<ModList.Entry> {
        ModList(Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
        }

        @Override
        public int getRowWidth() {
            return Math.min(this.width - 40, ROW_MAX_WIDTH);
        }

        void addItem(ModUpdateItem item) {
            // addEntry is protected in AbstractSelectionList, so adding goes through the subclass.
            this.addEntry(new Entry(item));
        }

        static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
            private final ModUpdateItem item;
            private final Button actionButton;
            private UpdateStatus status;
            @Nullable
            private String errorMsg;

            Entry(ModUpdateItem item) {
                this.item = item;
                this.status = item.status();
                this.errorMsg = item.errorMsg();
                this.actionButton = Button.builder(this.status.label(), button -> ModpackUpdater.LOGGER.info("clicked {}", item.fileName()))
                        .size(ROW_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
                this.applyStatusToButton();
            }

            /** Single entry point for state changes, so the button never lags behind the model. */
            void setStatus(UpdateStatus newStatus, @Nullable String newErrorMsg) {
                this.status = newStatus;
                this.errorMsg = newErrorMsg;
                this.applyStatusToButton();
            }

            private void applyStatusToButton() {
                this.actionButton.setMessage(this.status.label());
                this.actionButton.active = this.status.actionable();
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                               int mouseX, int mouseY, boolean hovering, float partialTick) {
                Font font = Minecraft.getInstance().font;

                int buttonX = left + width - ROW_BUTTON_WIDTH - 4;
                Component versions = Component.literal(this.item.localVersion() + " \u2192 " + this.item.remoteVersion());
                int versionsX = Math.max(left + 4, buttonX - 8 - font.width(versions));
                int fileNameMaxWidth = Math.max(20, versionsX - (left + 4) - 8);

                graphics.drawString(font, font.plainSubstrByWidth(this.item.fileName(), fileNameMaxWidth),
                        left + 4, top + 4, TEXT_COLOR, false);
                graphics.drawString(font, versions, versionsX, top + 4, SUBTLE_TEXT_COLOR, false);

                Component secondLine = this.secondLine();
                if (secondLine != null) {
                    graphics.drawString(font, font.plainSubstrByWidth(secondLine.getString(), width - 8),
                            left + 4, top + 18, this.secondLineColor(), false);
                }

                this.actionButton.setX(buttonX);
                this.actionButton.setY(top + (height - BUTTON_HEIGHT) / 2);
                this.actionButton.render(graphics, mouseX, mouseY, partialTick);
            }

            @Nullable
            private Component secondLine() {
                if (this.status == UpdateStatus.PENDING_RESTART) {
                    return PENDING_HINT;
                }
                if (this.status == UpdateStatus.FAILED && this.errorMsg != null && !this.errorMsg.isEmpty()) {
                    return Component.literal(this.errorMsg);
                }
                return null;
            }

            private int secondLineColor() {
                return this.status == UpdateStatus.FAILED ? ERROR_TEXT_COLOR : SUBTLE_TEXT_COLOR;
            }

            @Override
            public List<? extends GuiEventListener> children() {
                return List.of(this.actionButton);
            }

            @Override
            public List<? extends NarratableEntry> narratables() {
                return List.of(this.actionButton);
            }
        }
    }
}
