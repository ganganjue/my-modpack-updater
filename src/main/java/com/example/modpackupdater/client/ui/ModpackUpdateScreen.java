package com.example.modpackupdater.client.ui;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.example.modpackupdater.ModpackUpdater;
import com.example.modpackupdater.network.GitHubClient;
import com.example.modpackupdater.network.Manifest;
import com.example.modpackupdater.network.ManifestMod;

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
 * <p>Stage 4 loads the manifest from the latest GitHub Release asynchronously and shows one row
 * per manifest entry. Local version detection and downloading arrive later; nothing here touches
 * the file system yet.</p>
 */
public class ModpackUpdateScreen extends Screen {
    // ---------------------------------------------------------------------------------------
    // TODO(stage 5): replace both placeholders with the real modpack repository before shipping.
    // ---------------------------------------------------------------------------------------
    private static final String OWNER = "YOUR_GITHUB_OWNER";
    private static final String REPO = "YOUR_REPO";

    /** Local version is unknown until the mods directory is scanned in stage 5. */
    private static final String UNKNOWN_LOCAL_VERSION = "unknown";

    private static final Component TITLE = Component.translatable("gui.modpackupdater.update_screen.title");
    private static final Component CHECKING = Component.translatable("gui.modpackupdater.checking");
    private static final Component CHECKED = Component.translatable("gui.modpackupdater.checked");
    private static final Component FETCH_FAILED = Component.translatable("gui.modpackupdater.error.fetch");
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

    private List<ModUpdateItem> items = List.of();
    private Component stateSummary = CHECKING;
    private boolean manifestRequested;
    @Nullable
    private ModList modList;

    public ModpackUpdateScreen() {
        super(TITLE);
    }

    @Override
    protected void init() {
        super.init();

        int listHeight = Math.max(ENTRY_HEIGHT * 2, this.height - LIST_TOP - FOOTER_HEIGHT);
        this.modList = this.addRenderableWidget(
                new ModList(this.minecraft, this.width, listHeight, LIST_TOP, ENTRY_HEIGHT));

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

        this.rebuild();
        this.loadManifestAsync();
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

    /** Lets later stages replace the header line without rebuilding the screen. */
    public void setStateSummary(Component summary) {
        this.stateSummary = summary;
    }

    /**
     * Fires the manifest request once per screen instance.
     *
     * <p>{@code init()} also runs on window resize (through {@code rebuildWidgets()}), so without
     * this guard every resize would start another HTTP request.</p>
     */
    private void loadManifestAsync() {
        if (this.manifestRequested) {
            return;
        }
        this.manifestRequested = true;
        this.stateSummary = CHECKING;

        GitHubClient.fetchLatestManifest(OWNER, REPO)
                .thenAcceptAsync(manifest -> {
                    if (manifest == null) {
                        this.items = List.of();
                        this.stateSummary = FETCH_FAILED;
                    } else {
                        this.items = this.toItems(manifest);
                        this.stateSummary = CHECKED;
                    }
                    this.rebuild();
                }, Minecraft.getInstance());
    }

    /** Replaces the list content from {@link #items}; safe to call repeatedly. */
    private void rebuild() {
        if (this.modList != null) {
            this.modList.setItems(this.items);
        }
    }

    /**
     * Maps manifest entries to rows. The local version is not known yet, so every entry that
     * declares a different remote version counts as updatable.
     */
    private List<ModUpdateItem> toItems(Manifest manifest) {
        List<ModUpdateItem> result = new ArrayList<>(manifest.mods().size());
        for (ManifestMod mod : manifest.mods()) {
            boolean updatable = !UNKNOWN_LOCAL_VERSION.equals(mod.remoteVersion());
            result.add(new ModUpdateItem(
                    mod.fileName(),
                    UNKNOWN_LOCAL_VERSION,
                    mod.remoteVersion(),
                    mod.downloadUrl(),
                    mod.sha256(),
                    updatable ? UpdateStatus.UPDATABLE : UpdateStatus.UP_TO_DATE,
                    null));
        }
        return List.copyOf(result);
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

        /** Clears and refills the list; calling it twice yields the same visible rows. */
        void setItems(List<ModUpdateItem> items) {
            // clearEntries/addEntry are protected in AbstractSelectionList, hence this wrapper.
            this.clearEntries();
            for (ModUpdateItem item : items) {
                this.addEntry(new Entry(item));
            }
            this.setScrollAmount(0.0);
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
