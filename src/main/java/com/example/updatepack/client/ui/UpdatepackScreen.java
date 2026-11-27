package com.example.updatepack.client.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.download.DownloadProgress;
import com.example.updatepack.download.DownloadQueue;
import com.example.updatepack.download.StagingManager;
import com.example.updatepack.network.GitHubClient;
import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.network.Manifest;
import com.example.updatepack.network.ManifestMod;
import com.example.updatepack.network.MirrorProbe;
import com.example.updatepack.plan.UpdatePlanStore;
import com.example.updatepack.util.LocalModsScanner;
import com.example.updatepack.util.ManifestCache;
import com.example.updatepack.util.VersionUtil;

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
 * <p>Checks the latest GitHub release, compares it against the jars installed in {@code mods/} and
 * stages the selected downloads. {@code mods/} is never written here: the staged jars plus
 * {@code update-plan.json} are applied by the early service on the next launch.</p>
 */
public class UpdatepackScreen extends Screen {
    // ---------------------------------------------------------------------------------------
    // Configure the modpack repository here before distributing the mod. Until these are set the
    // check fails with the regular "check failed" message.
    // ---------------------------------------------------------------------------------------
    private static final String OWNER = "ganganjue";
    private static final String REPO = "Updatepack";

    private static final Component TITLE = Component.translatable("gui.updatepack.update_screen.title");
    private static final Component CHECKING = Component.translatable("gui.updatepack.checking");
    private static final Component SUMMARY_UP_TO_DATE = Component.translatable("gui.updatepack.summary.up_to_date");
    private static final Component SOURCE_LIVE = Component.translatable("gui.updatepack.source.live");
    private static final Component SOURCE_CACHED_LONG = Component.translatable("gui.updatepack.source.cached_long");
    private static final Component BUTTON_REFRESH = Component.translatable("gui.updatepack.button.refresh");
    private static final Component FETCH_FAILED = Component.translatable("gui.updatepack.error.fetch");
    private static final Component PENDING_HINT = Component.translatable("gui.updatepack.hint.pending");
    private static final Component SUMMARY_DOWNLOADING = Component.translatable("gui.updatepack.summary.downloading");
    private static final Component SUMMARY_ALL_PENDING = Component.translatable("gui.updatepack.summary.all_pending");
    private static final Component SUMMARY_PARTIAL_FAILED = Component.translatable("gui.updatepack.summary.partial_failed");
    private static final Component BUTTON_UPDATE_ALL = Component.translatable("gui.updatepack.button.update_all");
    private static final Component BUTTON_RECHECK = Component.translatable("gui.updatepack.button.recheck");
    private static final Component BUTTON_PROBE = Component.translatable("gui.updatepack.button.probe");
    private static final Component MIRROR_PROBING = Component.translatable("gui.updatepack.mirror.probing");

    private static final int TITLE_Y = 18;
    private static final int SUMMARY_Y = 34;
    private static final int LIST_TOP = 52;
    private static final int FOOTER_HEIGHT = 40;

    private static final int ENTRY_HEIGHT = 36;
    private static final int ROW_MAX_WIDTH = 420;
    private static final int ROW_BUTTON_WIDTH = 90;
    private static final int BUTTON_HEIGHT = 20;

    /** How long a cached manifest is considered fresh enough to skip the automatic check. */
    private static final long CACHE_TTL_MILLIS = Duration.ofMinutes(30).toMillis();

    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int SUBTLE_TEXT_COLOR = 0xFFA0A0A0;
    private static final int ERROR_TEXT_COLOR = 0xFFFF6B6B;

    private final StagingManager stagingManager = new StagingManager();
    private final UpdatePlanStore planStore = new UpdatePlanStore();
    private final DownloadQueue downloadQueue = new DownloadQueue(Minecraft.getInstance());
    private final ManifestCache manifestCache = new ManifestCache();

    /** Keyed by file name, so a row keeps its state across window resizes. */
    private final Map<String, ModUpdateItem> items = new LinkedHashMap<>();
    /** Live transfer progress per file name, cleared as soon as a row leaves DOWNLOADING. */
    private final Map<String, DownloadProgress> progressByFile = new ConcurrentHashMap<>();
    private Component stateSummary = CHECKING;
    /** Guards the cache/fetch kick-off in {@link #init()}, which also runs on window resize. */
    private boolean started;
    private boolean fetchFailed;
    /** True while a manifest request is in flight; the refresh button is disabled meanwhile. */
    private boolean refreshing;
    /** Epoch millis of the fetch the currently displayed rows came from; null when unknown. */
    @Nullable
    private Long fetchedAt;
    /** First release asset URL, used as the speed probe target. */
    @Nullable
    private String probeTargetUrl;
    private GitHubMirror selectedMirror = GitHubMirror.DIRECT;
    @Nullable
    private MirrorProbe.Result selectedResult;
    private boolean probing;
    @Nullable
    private ModList modList;
    @Nullable
    private Button primaryButton;
    @Nullable
    private Button probeButton;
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
        this.probeButton = this.addRenderableWidget(Button.builder(BUTTON_PROBE, button -> this.probeMirrors())
                .bounds(8, footerY, 56, BUTTON_HEIGHT)
                .build());
        this.refreshButton = this.addRenderableWidget(Button.builder(BUTTON_REFRESH, button -> this.refreshManifest())
                .bounds(this.width - 64, footerY, 56, BUTTON_HEIGHT)
                .build());
        this.refreshButton.active = !this.refreshing;

        this.downloadQueue.setProgressSink(this.progressByFile::put);
        this.rebuild();
        this.refreshPrimaryButton();
        this.loadCachedOrRefresh();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TEXT_COLOR);
        graphics.drawCenteredString(this.font, this.stateSummary, this.width / 2, SUMMARY_Y, SUBTLE_TEXT_COLOR);
        this.renderSourceLine(graphics);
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

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        this.downloadQueue.shutdown();
        super.onClose();
    }

    @Override
    public void removed() {
        super.removed();
        // Covers screens replaced programmatically, which never go through onClose(). shutdown()
        // is idempotent, so calling it from both places is safe.
        this.downloadQueue.shutdown();
    }

    /**
     * Shows the cached manifest immediately, then refreshes only when the cache is missing or old.
     *
     * <p>Opening the screen therefore costs no network request in the common case; the refresh
     * button (or a stale cache) is what triggers a real check.</p>
     */
    private void loadCachedOrRefresh() {
        if (this.started) {
            return;
        }
        this.started = true;

        ManifestCache.Snapshot snapshot = this.manifestCache.load(OWNER, REPO);
        if (snapshot == null) {
            this.refreshManifest();
            return;
        }

        this.fetchedAt = snapshot.fetchedAt();
        this.applyManifest(snapshot.manifest());
        if (ManifestCache.ageMillis(snapshot) >= CACHE_TTL_MILLIS) {
            this.refreshManifest();
        }
    }

    /** Fetches the manifest from GitHub, updates the cache and re-renders. */
    private void refreshManifest() {
        if (this.refreshing) {
            return;
        }
        this.refreshing = true;
        this.fetchFailed = false;
        this.stateSummary = CHECKING;
        if (this.refreshButton != null) {
            this.refreshButton.active = false;
        }
        this.refreshPrimaryButton();

        GitHubClient.fetchLatestManifest(OWNER, REPO)
                .thenAcceptAsync(manifest -> {
                    this.refreshing = false;
                    if (this.refreshButton != null) {
                        this.refreshButton.active = true;
                    }
                    if (manifest == null) {
                        // Offline, HTTP error, or unparsable manifest: keep whatever rows we already
                        // show (they may come from the cache) and offer the retry affordance.
                        this.fetchFailed = true;
                        this.stateSummary = FETCH_FAILED;
                        if (this.items.isEmpty()) {
                            this.rebuild();
                        }
                        this.refreshPrimaryButton();
                        return;
                    }
                    this.manifestCache.save(OWNER, REPO, manifest);
                    this.fetchedAt = System.currentTimeMillis();
                    this.applyManifest(manifest);
                }, Minecraft.getInstance());
    }

    /** Scans {@code mods/} off the client thread, then fills the list on it. */
    private void applyManifest(Manifest manifest) {
        CompletableFuture.supplyAsync(() -> {
            try {
                return LocalModsScanner.scan();
            } catch (RuntimeException e) {
                Updatepack.LOGGER.warn("Could not scan the mods folder; every version is unknown", e);
                return LocalModsScanner.Index.EMPTY;
            }
        }).thenAcceptAsync(localMods -> {
            this.probeTargetUrl = firstDownloadUrl(manifest);
            this.items.clear();
            for (ModUpdateItem item : this.toItems(manifest, localMods)) {
                this.items.put(item.fileName(), item);
            }
            this.fetchFailed = false;
            this.rebuild();
            this.updateSummary();
            this.refreshPrimaryButton();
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

    /** Replaces the list content from {@link #items}; safe to call repeatedly. */
    private void rebuild() {
        if (this.modList != null) {
            this.modList.setItems(List.copyOf(this.items.values()));
        }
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
            UpdateStatus status = !LocalModsScanner.UNKNOWN_VERSION.equals(localVersion)
                    && VersionUtil.isAtLeast(localVersion, mod.remoteVersion())
                    ? UpdateStatus.UP_TO_DATE
                    : UpdateStatus.UPDATABLE;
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

    private void onPrimaryPressed() {
        if (this.fetchFailed) {
            this.refreshManifest();
        } else {
            this.startBatch();
        }
    }

    /** Single row button: stages exactly one jar through the same queue. */
    private void startDownload(ModUpdateItem item) {
        if (!item.status().actionable()) {
            return;
        }
        ModUpdateItem downloading = item.withStatus(UpdateStatus.DOWNLOADING, null);
        this.progressByFile.remove(item.fileName());
        this.putItem(downloading);
        this.downloadQueue.submitOne(downloading, this.stagingManager, this.planStore, this::putItem);
    }

    /**
     * "Update all": every {@link UpdateStatus#UPDATABLE} row goes to the queue at once, while the
     * queue keeps at most {@link DownloadQueue#MAX_CONCURRENT_DOWNLOADS} transfers in flight. Rows
     * that are up to date or already pending a restart are skipped by the status filter.
     */
    private void startBatch() {
        List<ModUpdateItem> candidates = this.items.values().stream()
                .filter(item -> item.status() == UpdateStatus.UPDATABLE)
                .toList();
        if (candidates.isEmpty() || this.downloadQueue.isBatchRunning()) {
            this.refreshPrimaryButton();
            return;
        }

        this.stateSummary = SUMMARY_DOWNLOADING;
        // Mark everything first so the button cannot be clicked again while the batch runs.
        for (ModUpdateItem candidate : candidates) {
            this.progressByFile.remove(candidate.fileName());
            this.putItem(candidate.withStatus(UpdateStatus.DOWNLOADING, null));
        }

        this.downloadQueue.submitAll(candidates, this.stagingManager, this.planStore, this::putItem)
                .thenAcceptAsync(ignored -> this.refreshPrimaryButton(), Minecraft.getInstance());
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
            this.downloadQueue.setMirror(this.selectedMirror);
        }, Minecraft.getInstance());
    }

    /** Stores the new state, refreshes the visible row, the summary and the footer button. */
    private void putItem(ModUpdateItem item) {
        if (item.status() != UpdateStatus.DOWNLOADING) {
            this.progressByFile.remove(item.fileName());
        }
        this.items.put(item.fileName(), item);
        if (this.modList != null) {
            this.modList.updateItem(item);
        }
        this.updateSummary();
        this.refreshPrimaryButton();
    }

    /** @return the live transfer progress of a row, or {@code null} when it is not downloading. */
    @Nullable
    DownloadProgress progressOf(String fileName) {
        return this.progressByFile.get(fileName);
    }

    private void updateSummary() {
        int updatable = 0;
        boolean downloading = false;
        boolean failed = false;
        boolean pendingRestart = false;
        for (ModUpdateItem item : this.items.values()) {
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
            this.stateSummary = SUMMARY_DOWNLOADING;
        } else if (failed) {
            this.stateSummary = SUMMARY_PARTIAL_FAILED;
        } else if (pendingRestart && updatable == 0) {
            this.stateSummary = SUMMARY_ALL_PENDING;
        } else if (updatable > 0) {
            this.stateSummary = Component.translatable("gui.updatepack.summary.updates_found", String.valueOf(updatable));
        } else {
            this.stateSummary = SUMMARY_UP_TO_DATE;
        }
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

    private void refreshPrimaryButton() {
        if (this.primaryButton == null) {
            return;
        }
        if (this.fetchFailed) {
            this.primaryButton.setMessage(BUTTON_RECHECK);
            this.primaryButton.active = true;
            return;
        }
        this.primaryButton.setMessage(BUTTON_UPDATE_ALL);
        boolean anyUpdatable = this.items.values().stream()
                .anyMatch(item -> item.status() == UpdateStatus.UPDATABLE);
        this.primaryButton.active = anyUpdatable && !this.downloadQueue.isBatchRunning();
    }

    /**
     * Scrolling list of mod rows. Entries own their button instance; the button is created once
     * and only repositioned while rendering, never rebuilt per frame.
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
            private final UpdatepackScreen owner;
            private final Button actionButton;
            private ModUpdateItem item;

            Entry(UpdatepackScreen owner, ModUpdateItem item) {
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

                DownloadProgress progress = this.item.status() == UpdateStatus.DOWNLOADING
                        ? this.owner.progressOf(this.item.fileName())
                        : null;
                if (progress != null) {
                    this.renderProgress(graphics, font, progress, left, top, width);
                } else {
                    Component secondLine = this.secondLine();
                    if (secondLine != null) {
                        // Truncated to the row: error messages can be arbitrarily long.
                        graphics.drawString(font, font.plainSubstrByWidth(secondLine.getString(), width - 8),
                                left + 4, top + 18, this.secondLineColor(), false);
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
