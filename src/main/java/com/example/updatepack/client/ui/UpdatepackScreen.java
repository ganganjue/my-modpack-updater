package com.example.updatepack.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.client.UpdateCheck;
import com.example.updatepack.client.UpdateSession;
import com.example.updatepack.download.DownloadProgress;
import com.example.updatepack.download.StagingManager;
import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.network.Manifest;
import com.example.updatepack.network.ManifestMod;
import com.example.updatepack.network.MirrorProbe;
import com.example.updatepack.plan.UpdatePlanStore;
import com.example.updatepack.util.LocalModsScanner;
import com.example.updatepack.util.ManifestCache;
import com.example.updatepack.util.ManifestStatus;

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
 * <p>All state lives in {@link UpdateSession}, so closing this screen neither interrupts downloads
 * nor loses their progress; reopening it simply renders what is already happening. {@code mods/} is
 * never written here: the staged jars plus {@code update-plan.json} are applied by the early
 * service on the next launch.</p>
 */
public class UpdatepackScreen extends Screen {
    private static final Component TITLE = Component.translatable("gui.updatepack.update_screen.title");
    private static final Component CHECKING = Component.translatable("gui.updatepack.checking");
    private static final Component FETCH_FAILED = Component.translatable("gui.updatepack.error.fetch");
    private static final Component PENDING_HINT = Component.translatable("gui.updatepack.hint.pending");
    private static final Component SUMMARY_DOWNLOADING = Component.translatable("gui.updatepack.summary.downloading");
    private static final Component SUMMARY_ALL_PENDING = Component.translatable("gui.updatepack.summary.all_pending");
    private static final Component SUMMARY_PARTIAL_FAILED = Component.translatable("gui.updatepack.summary.partial_failed");
    private static final Component SUMMARY_UP_TO_DATE = Component.translatable("gui.updatepack.summary.up_to_date");
    private static final Component BUTTON_UPDATE_ALL = Component.translatable("gui.updatepack.button.update_all");
    private static final Component BUTTON_RECHECK = Component.translatable("gui.updatepack.button.recheck");
    private static final Component BUTTON_PROBE = Component.translatable("gui.updatepack.button.probe");
    private static final Component BUTTON_REFRESH = Component.translatable("gui.updatepack.button.refresh");
    private static final Component MIRROR_PROBING = Component.translatable("gui.updatepack.mirror.probing");
    private static final Component SOURCE_LIVE = Component.translatable("gui.updatepack.source.live");
    private static final Component SOURCE_CACHED_LONG = Component.translatable("gui.updatepack.source.cached_long");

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
    private final ManifestCache manifestCache = new ManifestCache();

    /** Guards the cache/fetch kick-off in {@link #init()}, which also runs on window resize. */
    private boolean started;
    private boolean refreshing;
    private boolean fetchFailed;
    private boolean probing;
    /** Epoch millis of the fetch the currently displayed rows came from; null when unknown. */
    @Nullable
    private Long fetchedAt;
    /** First release asset URL, used as the speed probe target. */
    @Nullable
    private String probeTargetUrl;
    private GitHubMirror selectedMirror = GitHubMirror.DIRECT;
    @Nullable
    private MirrorProbe.Result selectedResult;
    /** File names the list widget currently shows, so it is only rebuilt when the set changes. */
    @Nullable
    private List<String> renderedFiles;
    @Nullable
    private ModList modList;
    @Nullable
    private Button primaryButton;
    @Nullable
    private Button refreshButton;

    public UpdatepackScreen() {
        super(TITLE);
    }

    @Override
    protected void init() {
        super.init();

        int listHeight = Math.max(ENTRY_HEIGHT * 2, this.height - LIST_TOP - FOOTER_HEIGHT);
        this.modList = this.addRenderableWidget(
                new ModList(this, this.minecraft, this.width, listHeight, LIST_TOP, ENTRY_HEIGHT));

        int footerY = this.height - 28;
        this.primaryButton = this.addRenderableWidget(Button.builder(BUTTON_UPDATE_ALL, button -> this.onPrimaryPressed())
                .bounds(this.width / 2 - 124, footerY, 120, BUTTON_HEIGHT)
                .build());
        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.updatepack.button.close"),
                        button -> this.onClose())
                .bounds(this.width / 2 + 4, footerY, 120, BUTTON_HEIGHT)
                .build());
        this.addRenderableWidget(Button.builder(BUTTON_PROBE, button -> this.probeMirrors())
                .bounds(8, footerY, 56, BUTTON_HEIGHT)
                .build());
        this.refreshButton = this.addRenderableWidget(Button.builder(BUTTON_REFRESH, button -> this.refreshManifest())
                .bounds(this.width - 64, footerY, 56, BUTTON_HEIGHT)
                .build());

        // The queue is a session singleton; wiring the sink here is idempotent.
        UpdateSession.queue().setProgressSink(UpdateSession::putProgress);
        this.syncWidgetState();
        this.startLoading();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Everything is derived from the session, so one sync before drawing keeps the widgets in
        // step with downloads that progressed while this screen was closed.
        this.syncWidgetState();
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TEXT_COLOR);
        graphics.drawCenteredString(this.font, this.summaryComponent(), this.width / 2, SUMMARY_Y, SUBTLE_TEXT_COLOR);
        this.renderSourceLine(graphics);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /* ------------------------------------------------------------------ loading */

    /**
     * Paints whatever the disk cache holds, then adopts the result of the start-up check.
     *
     * <p>The check runs once per game launch from the main menu, so opening this screen does not
     * cost a request; the refresh button is the only thing that forces a new one.</p>
     */
    private void startLoading() {
        if (this.started) {
            return;
        }
        this.started = true;

        ManifestCache.Snapshot snapshot = this.manifestCache.load(UpdateCheck.OWNER, UpdateCheck.REPO);
        if (snapshot != null) {
            this.fetchedAt = snapshot.fetchedAt();
            this.applyManifest(snapshot.manifest());
        }
        UpdateCheck.ensure().thenAcceptAsync(this::acceptCheckResult, Minecraft.getInstance());
    }

    /** Fetches a fresh manifest; only the refresh button and the retry affordance call this. */
    private void refreshManifest() {
        if (this.refreshing) {
            return;
        }
        this.refreshing = true;
        this.fetchFailed = false;
        UpdateCheck.refresh().thenAcceptAsync(result -> {
            this.refreshing = false;
            this.acceptCheckResult(result);
        }, Minecraft.getInstance());
    }

    private void acceptCheckResult(@Nullable UpdateCheck.Result result) {
        if (result == null) {
            return;
        }
        if (result.failed() || result.manifest() == null) {
            // Keep whatever rows we already show (usually from the cache) so they stay readable.
            this.fetchFailed = true;
            return;
        }
        this.fetchedAt = result.checkedAt();
        this.fetchFailed = false;
        this.applyManifest(result.manifest());
    }

    /** Scans {@code mods/} off the client thread, then hands the rows to the session. */
    private void applyManifest(Manifest manifest) {
        CompletableFuture.supplyAsync(() -> {
            try {
                return LocalModsScanner.scan();
            } catch (RuntimeException e) {
                Updatepack.LOGGER.warn("Could not scan the mods folder; every version is unknown", e);
                return LocalModsScanner.Index.EMPTY;
            }
        }).thenAcceptAsync(localMods -> {
            UpdateSession.merge(this.toItems(manifest, localMods));
            this.probeTargetUrl = firstDownloadUrl(manifest);
            this.fetchFailed = false;
            this.probeMirrors();
        }, Minecraft.getInstance());
    }

    /** First usable asset URL, used as the mirror speed probe target. */
    @Nullable
    private static String firstDownloadUrl(Manifest manifest) {
        for (ManifestMod mod : manifest.mods()) {
            if (mod.downloadUrl() != null && !mod.downloadUrl().isBlank()) {
                return mod.downloadUrl();
            }
        }
        return null;
    }

    /**
     * Joins manifest entries with the installed versions.
     *
     * <p>An unreadable local version stays {@code unknown} and therefore counts as updatable: a
     * missing version must never hide an update.</p>
     */
    private List<ModUpdateItem> toItems(Manifest manifest, LocalModsScanner.Index localMods) {
        List<ModUpdateItem> result = new ArrayList<>(manifest.mods().size());
        for (ManifestMod mod : manifest.mods()) {
            String localVersion = localMods.versionOf(mod.modId(), mod.fileName());
            UpdateStatus status = ManifestStatus.needsUpdate(localVersion, mod.remoteVersion())
                    ? UpdateStatus.UPDATABLE
                    : UpdateStatus.UP_TO_DATE;
            result.add(new ModUpdateItem(
                    mod.fileName(),
                    mod.modId(),
                    localVersion,
                    mod.remoteVersion(),
                    mod.downloadUrl(),
                    mod.sha256(),
                    status,
                    null));
        }
        return List.copyOf(result);
    }

    /* ------------------------------------------------------------------ actions */

    private void onPrimaryPressed() {
        if (this.fetchFailed) {
            this.refreshManifest();
        } else {
            this.startBatch();
        }
    }

    /** Single row button: stages exactly one jar through the session queue. */
    private void startDownload(String fileName) {
        ModUpdateItem item = UpdateSession.item(fileName);
        if (item == null || !item.status().actionable()) {
            return;
        }
        ModUpdateItem downloading = item.withStatus(UpdateStatus.DOWNLOADING, null);
        UpdateSession.putItem(downloading);
        UpdateSession.queue().submitOne(downloading, this.stagingManager, this.planStore, UpdateSession::putItem);
    }

    /** "Update all": every updatable row goes to the queue, which keeps three transfers in flight. */
    private void startBatch() {
        List<ModUpdateItem> candidates = UpdateSession.items().stream()
                .filter(item -> item.status() == UpdateStatus.UPDATABLE)
                .toList();
        if (candidates.isEmpty() || UpdateSession.queue().isBatchRunning()) {
            return;
        }
        // Mark everything first so the button cannot be clicked again while the batch runs.
        for (ModUpdateItem candidate : candidates) {
            UpdateSession.putItem(candidate.withStatus(UpdateStatus.DOWNLOADING, null));
        }
        UpdateSession.queue().submitAll(candidates, this.stagingManager, this.planStore, UpdateSession::putItem);
    }

    /**
     * Measures every GitHub source (direct + mirrors) and keeps the fastest for downloads.
     *
     * <p>Runs entirely off the client thread; the result is applied back on it. When nothing
     * answers, downloads stay on the direct connection.</p>
     */
    private void probeMirrors() {
        String target = this.probeTargetUrl;
        if (target == null || target.isBlank() || this.probing) {
            return;
        }
        this.probing = true;
        MirrorProbe.probeAll(GitHubMirror.DEFAULTS, target).thenAcceptAsync(results -> {
            this.probing = false;
            MirrorProbe.Result best = MirrorProbe.fastest(results);
            if (best == null) {
                this.selectedMirror = GitHubMirror.DIRECT;
                this.selectedResult = null;
                Updatepack.LOGGER.warn("No GitHub source answered the speed probe; staying on the direct connection");
            } else {
                this.selectedMirror = best.mirror();
                this.selectedResult = best;
                Updatepack.LOGGER.info("Fastest GitHub source: {} ({} ms)", best.mirror().label(), best.millis());
            }
            UpdateSession.queue().setMirror(this.selectedMirror);
        }, Minecraft.getInstance());
    }

    /* ------------------------------------------------------------------ view state */

    /** Keeps the list and the footer buttons in step with the session. */
    private void syncWidgetState() {
        List<String> fileNames = UpdateSession.fileNames();
        if (this.renderedFiles == null || !this.renderedFiles.equals(fileNames)) {
            this.renderedFiles = fileNames;
            if (this.modList != null) {
                this.modList.setItems(fileNames);
            }
        }

        if (this.primaryButton != null) {
            if (this.fetchFailed) {
                this.primaryButton.setMessage(BUTTON_RECHECK);
                this.primaryButton.active = true;
            } else {
                boolean anyUpdatable = UpdateSession.items().stream()
                        .anyMatch(item -> item.status() == UpdateStatus.UPDATABLE);
                this.primaryButton.setMessage(BUTTON_UPDATE_ALL);
                this.primaryButton.active = anyUpdatable && !UpdateSession.queue().isBatchRunning();
            }
        }
        if (this.refreshButton != null) {
            this.refreshButton.active = !this.refreshing;
        }
    }

    private Component summaryComponent() {
        if (this.fetchFailed) {
            return FETCH_FAILED;
        }

        List<ModUpdateItem> items = UpdateSession.items();
        if (this.refreshing && items.isEmpty()) {
            return CHECKING;
        }

        int updatable = 0;
        boolean downloading = false;
        boolean failed = false;
        boolean pendingRestart = false;
        for (ModUpdateItem item : items) {
            switch (item.status()) {
                case DOWNLOADING -> downloading = true;
                case FAILED -> failed = true;
                case UPDATABLE -> updatable++;
                case PENDING_RESTART -> pendingRestart = true;
                default -> {
                }
            }
        }

        if (downloading) {
            return SUMMARY_DOWNLOADING;
        }
        if (failed) {
            return SUMMARY_PARTIAL_FAILED;
        }
        if (pendingRestart && updatable == 0) {
            return SUMMARY_ALL_PENDING;
        }
        if (updatable > 0) {
            return Component.translatable("gui.updatepack.summary.updates_found", String.valueOf(updatable));
        }
        return SUMMARY_UP_TO_DATE;
    }

    /** Shows how old the data is and which GitHub source the next download will use. */
    private void renderSourceLine(GuiGraphics graphics) {
        Component line;
        if (this.probing) {
            line = MIRROR_PROBING;
        } else {
            String millis = this.selectedResult == null ? "-" : String.valueOf(this.selectedResult.millis());
            Component freshness = this.freshnessText();
            line = freshness == null
                    ? Component.translatable("gui.updatepack.source.line_plain", this.selectedMirror.label(), millis)
                    : Component.translatable("gui.updatepack.source.line", freshness, this.selectedMirror.label(), millis);
        }
        int left = 72;
        int right = this.refreshButton == null ? this.width - 8 : this.refreshButton.getX() - 12;
        int maxWidth = Math.max(20, right - left);
        graphics.drawString(this.font, this.font.plainSubstrByWidth(line.getString(), maxWidth),
                left, this.height - 22, SUBTLE_TEXT_COLOR, false);
    }

    /** @return "刚刚更新" / "缓存 12 分钟前", or {@code null} before any manifest is known. */
    @Nullable
    private Component freshnessText() {
        Long fetched = this.fetchedAt;
        if (fetched == null) {
            return null;
        }
        long minutes = Math.max(0L, (System.currentTimeMillis() - fetched) / 60_000L);
        if (minutes < 1) {
            return SOURCE_LIVE;
        }
        if (minutes < 60) {
            return Component.translatable("gui.updatepack.source.cached", String.valueOf(minutes));
        }
        return SOURCE_CACHED_LONG;
    }

    private static String formatSpeed(double bytesPerSecond) {
        if (bytesPerSecond <= 0.0) {
            return "-";
        }
        double kilobytes = bytesPerSecond / 1024.0;
        if (kilobytes >= 1024.0) {
            return String.format(Locale.ROOT, "%.1f MB/s", kilobytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.0f KB/s", kilobytes);
    }

    /**
     * Scrolling list of mod rows. Rows render straight from the session, so downloads that finished
     * or progressed while the screen was closed show up correctly on the first frame.
     */
    private static class ModList extends ContainerObjectSelectionList<ModList.Entry> {
        private final UpdatepackScreen owner;

        ModList(UpdatepackScreen owner, Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
            this.owner = owner;
        }

        @Override
        public int getRowWidth() {
            return Math.min(this.width - 40, ROW_MAX_WIDTH);
        }

        /** Rebuilds the rows for the given file names, in the order of the session map. */
        void setItems(List<String> fileNames) {
            // clearEntries/addEntry are protected in AbstractSelectionList, hence this wrapper.
            this.clearEntries();
            for (String fileName : fileNames) {
                this.addEntry(new Entry(this.owner, fileName));
            }
            this.setScrollAmount(0.0);
        }

        static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
            private final UpdatepackScreen owner;
            private final String fileName;
            private final Button actionButton;

            Entry(UpdatepackScreen owner, String fileName) {
                this.owner = owner;
                this.fileName = fileName;
                this.actionButton = Button.builder(
                                Component.empty(),
                                button -> owner.startDownload(this.fileName))
                        .size(ROW_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                               int mouseX, int mouseY, boolean hovering, float partialTick) {
                ModUpdateItem item = UpdateSession.item(this.fileName);
                if (item == null) {
                    return;
                }
                Font font = Minecraft.getInstance().font;

                this.actionButton.setMessage(item.status().label());
                this.actionButton.active = item.status().actionable();

                int buttonX = left + width - ROW_BUTTON_WIDTH - 4;
                Component versions = Component.literal(item.localVersion() + " \u2192 " + item.remoteVersion());
                int versionsX = Math.max(left + 4, buttonX - 8 - font.width(versions));
                int fileNameMaxWidth = Math.max(20, versionsX - (left + 4) - 8);

                graphics.drawString(font, font.plainSubstrByWidth(item.fileName(), fileNameMaxWidth),
                        left + 4, top + 4, TEXT_COLOR, false);
                graphics.drawString(font, versions, versionsX, top + 4, SUBTLE_TEXT_COLOR, false);

                DownloadProgress progress = item.status() == UpdateStatus.DOWNLOADING
                        ? UpdateSession.progress(this.fileName)
                        : null;
                if (progress != null) {
                    this.renderProgress(graphics, font, progress, left, top, width);
                } else {
                    Component secondLine = this.secondLine(item);
                    if (secondLine != null) {
                        // Truncated to the row: error messages can be arbitrarily long.
                        graphics.drawString(font, font.plainSubstrByWidth(secondLine.getString(), width - 8),
                                left + 4, top + 18, this.secondLineColor(item), false);
                    }
                }

                this.actionButton.setX(buttonX);
                this.actionButton.setY(top + (height - BUTTON_HEIGHT) / 2);
                this.actionButton.render(graphics, mouseX, mouseY, partialTick);
            }

            /** Thin bar on the left, "下载中 42% · 1.2 MB/s" on the right. */
            private void renderProgress(GuiGraphics graphics, Font font, DownloadProgress progress,
                                        int left, int top, int width) {
                int percent = Math.min(100, (int) Math.floor(progress.fraction() * 100.0F));
                Component text = Component.translatable("gui.updatepack.progress",
                        String.valueOf(percent), formatSpeed(progress.bytesPerSecond()));
                int textWidth = font.width(text);
                int barX = left + 4;
                int barY = top + 21;
                int barWidth = Math.max(40, width - 8 - textWidth - 10);

                graphics.fill(barX, barY, barX + barWidth, barY + 4, 0x40FFFFFF);
                int filled = (int) (barWidth * progress.fraction());
                if (filled > 0) {
                    graphics.fill(barX, barY, barX + filled, barY + 4, 0xFF5AA9FF);
                }
                graphics.drawString(font, text, barX + barWidth + 6, top + 17, SUBTLE_TEXT_COLOR, false);
            }

            @Nullable
            private Component secondLine(ModUpdateItem item) {
                if (item.status() == UpdateStatus.PENDING_RESTART) {
                    return PENDING_HINT;
                }
                if (item.status() == UpdateStatus.FAILED && item.errorMsg() != null && !item.errorMsg().isEmpty()) {
                    return Component.literal(item.errorMsg());
                }
                return null;
            }

            private int secondLineColor(ModUpdateItem item) {
                return item.status() == UpdateStatus.FAILED ? ERROR_TEXT_COLOR : SUBTLE_TEXT_COLOR;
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
