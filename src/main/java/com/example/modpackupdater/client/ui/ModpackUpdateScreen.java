package com.example.modpackupdater.client.ui;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import javax.annotation.Nullable;

import com.example.modpackupdater.ModpackUpdater;
import com.example.modpackupdater.download.StagingManager;
import com.example.modpackupdater.network.GitHubClient;
import com.example.modpackupdater.network.Manifest;
import com.example.modpackupdater.network.ManifestMod;
import com.example.modpackupdater.plan.PlanEntry;
import com.example.modpackupdater.plan.UpdatePlanStore;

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
 * <p>Stage 5 downloads a single jar into the staging directory and records it in
 * {@code update-plan.json}. The {@code mods/} directory is never touched here: the early service
 * applies the plan on the next launch.</p>
 */
public class ModpackUpdateScreen extends Screen {
    // ---------------------------------------------------------------------------------------
    // TODO(stage 6): replace both placeholders with the real modpack repository before shipping.
    // ---------------------------------------------------------------------------------------
    private static final String OWNER = "YOUR_GITHUB_OWNER";
    private static final String REPO = "YOUR_REPO";

    /** Local version is unknown until the mods directory is scanned; see stage 6. */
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

    private final StagingManager stagingManager = new StagingManager();
    private final UpdatePlanStore planStore = new UpdatePlanStore();

    /** Keyed by file name, so a row keeps its state across window resizes. */
    private final Map<String, ModUpdateItem> items = new LinkedHashMap<>();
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
                new ModList(this, this.minecraft, this.width, listHeight, LIST_TOP, ENTRY_HEIGHT));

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
                    this.items.clear();
                    if (manifest == null) {
                        this.stateSummary = FETCH_FAILED;
                    } else {
                        for (ModUpdateItem item : this.toItems(manifest)) {
                            this.items.put(item.fileName(), item);
                        }
                        this.stateSummary = CHECKED;
                    }
                    this.rebuild();
                }, Minecraft.getInstance());
    }

    /** Replaces the list content from {@link #items}; safe to call repeatedly. */
    private void rebuild() {
        if (this.modList != null) {
            this.modList.setItems(List.copyOf(this.items.values()));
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
     * Stages one jar: download + SHA-256 verification on a worker thread, then append to the
     * update plan. Nothing is copied into {@code mods/} - that happens on the next launch.
     */
    private void startDownload(ModUpdateItem item) {
        if (!item.status().actionable()) {
            return;
        }

        ModUpdateItem downloading = item.withStatus(UpdateStatus.DOWNLOADING, null);
        this.putItem(downloading);

        ManifestMod mod = new ManifestMod(item.fileName(), item.remoteVersion(), item.downloadUrl(), item.sha256());
        CompletableFuture.runAsync(() -> this.stage(mod))
                .handleAsync((ignored, throwable) -> {
                    ModUpdateItem finished;
                    if (throwable != null) {
                        Throwable cause = unwrap(throwable);
                        ModpackUpdater.LOGGER.warn("Failed to stage {}", mod.fileName(), cause);
                        finished = downloading.withStatus(UpdateStatus.FAILED, messageOf(cause));
                    } else {
                        ModpackUpdater.LOGGER.info("Staged {} into {}", mod.fileName(), StagingManager.STAGING_DIR_NAME);
                        finished = downloading.withStatus(UpdateStatus.PENDING_RESTART, null);
                    }
                    this.putItem(finished);
                    return null;
                }, Minecraft.getInstance());
    }

    /** Blocking part of {@link #startDownload}; runs on a worker thread. */
    private void stage(ManifestMod mod) {
        try {
            this.stagingManager.downloadToStaging(mod);
            this.planStore.appendEntry(new PlanEntry(mod.fileName(), mod.fileName()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Stores the new state and pushes it to the visible row, if that row still exists. */
    private void putItem(ModUpdateItem item) {
        this.items.put(item.fileName(), item);
        if (this.modList != null) {
            this.modList.updateItem(item);
        }
    }

    private static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while ((current instanceof CompletionException || current instanceof UncheckedIOException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String messageOf(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.toString() : message;
    }

    /**
     * Scrolling list of mod rows. Entries own their button instance; the button is created once
     * and only repositioned while rendering, never rebuilt per frame.
     */
    private static class ModList extends ContainerObjectSelectionList<ModList.Entry> {
        private final ModpackUpdateScreen owner;

        ModList(ModpackUpdateScreen owner, Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
            this.owner = owner;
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
                this.addEntry(new Entry(this.owner, item));
            }
            this.setScrollAmount(0.0);
        }

        /** Refreshes the row of {@code item} without rebuilding the list. */
        void updateItem(ModUpdateItem item) {
            for (int i = 0; i < this.getItemCount(); i++) {
                Entry entry = this.getEntry(i);
                if (entry.fileName().equals(item.fileName())) {
                    entry.setItem(item);
                    return;
                }
            }
        }

        static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
            private final ModpackUpdateScreen owner;
            private final Button actionButton;
            private ModUpdateItem item;

            Entry(ModpackUpdateScreen owner, ModUpdateItem item) {
                this.owner = owner;
                this.item = item;
                // Created once; only the message/active flag change afterwards.
                this.actionButton = Button.builder(item.status().label(), button -> owner.startDownload(this.item))
                        .size(ROW_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
                this.applyStatusToButton();
            }

            String fileName() {
                return this.item.fileName();
            }

            /** Single entry point for state changes, so the button never lags behind the model. */
            void setItem(ModUpdateItem newItem) {
                this.item = newItem;
                this.applyStatusToButton();
            }

            private void applyStatusToButton() {
                this.actionButton.setMessage(this.item.status().label());
                this.actionButton.active = this.item.status().actionable();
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
                if (this.item.status() == UpdateStatus.PENDING_RESTART) {
                    return PENDING_HINT;
                }
                if (this.item.status() == UpdateStatus.FAILED && this.item.errorMsg() != null
                        && !this.item.errorMsg().isEmpty()) {
                    return Component.literal(this.item.errorMsg());
                }
                return null;
            }

            private int secondLineColor() {
                return this.item.status() == UpdateStatus.FAILED ? ERROR_TEXT_COLOR : SUBTLE_TEXT_COLOR;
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
