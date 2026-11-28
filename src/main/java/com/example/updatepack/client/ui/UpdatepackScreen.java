package com.example.updatepack.client.ui;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nullable;

import com.example.updatepack.Updatepack;
import com.example.updatepack.client.UpdateCheck;
import com.example.updatepack.client.UpdateSession;
import com.example.updatepack.download.DownloadProgress;
import com.example.updatepack.download.DownloadTotals;
import com.example.updatepack.download.StagingManager;
import com.example.updatepack.network.GitHubMirror;
import com.example.updatepack.network.MirrorProbe;
import com.example.updatepack.network.PackCategory;
import com.example.updatepack.network.PackIndex;
import com.example.updatepack.plan.UpdatePlanStore;
import com.example.updatepack.util.PackIndexCache;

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
 * <p>Shows one category at a time - mods, resource packs, shaders or configs - and every tab holds
 * real data: the pack index is kept whole and grouped locally. All state lives in
 * {@link UpdateSession}, so closing this screen neither interrupts downloads nor loses their
 * progress. Nothing outside the staging directory is written here: the staged files plus
 * {@code update-plan.json} are applied by the early service on the next launch.</p>
 *
 * <p>Files coming from {@code overrides/} inside the pack are staged from the downloaded archive
 * instead of the network, and a loader version mismatch is shown as a warning that never blocks
 * updating.</p>
 */
public class UpdatepackScreen extends Screen {
    private static final Component TITLE = Component.translatable("gui.updatepack.update_screen.title");
    private static final Component CHECKING = Component.translatable("gui.updatepack.checking");
    private static final Component FETCH_FAILED = Component.translatable("gui.updatepack.error.fetch");
    private static final Component EMPTY_LIST = Component.translatable("gui.updatepack.empty");
    private static final Component PENDING_HINT = Component.translatable("gui.updatepack.hint.pending");
    private static final Component SUMMARY_DOWNLOADING = Component.translatable("gui.updatepack.summary.downloading");
    private static final String SUMMARY_TOTAL_KEY = "gui.updatepack.summary.total";
    private static final Component SUMMARY_ALL_PENDING = Component.translatable("gui.updatepack.summary.all_pending");
    private static final Component SUMMARY_PARTIAL_FAILED = Component.translatable("gui.updatepack.summary.partial_failed");
    private static final Component SUMMARY_UP_TO_DATE = Component.translatable("gui.updatepack.summary.up_to_date");
    private static final Component BUTTON_UPDATE_CATEGORY = Component.translatable("gui.updatepack.button.update_category");
    private static final Component BUTTON_RECHECK = Component.translatable("gui.updatepack.button.recheck");
    private static final Component BUTTON_REFRESH = Component.translatable("gui.updatepack.button.refresh");
    private static final Component MIRROR_PROBING = Component.translatable("gui.updatepack.mirror.probing");
    private static final Component SOURCE_LIVE = Component.translatable("gui.updatepack.source.live");
    private static final Component SOURCE_CACHED_LONG = Component.translatable("gui.updatepack.source.cached_long");
    private static final Component MARKER_NEW = Component.translatable("gui.updatepack.marker.new");
    private static final Component MARKER_REPLACE = Component.translatable("gui.updatepack.marker.replace");
    private static final Component CONFIG_WARNING = Component.translatable("gui.updatepack.tab.config_warning");
    private static final String LOADER_WARNING_KEY = "gui.updatepack.warn.loader";

    private static final Map<PackCategory, Component> TAB_LABELS = createTabLabels();

    private static final int TITLE_Y = 10;
    private static final int SUMMARY_Y = 21;
    /** Aggregate progress bar, drawn between the summary and the optional loader warning. */
    private static final int TOTAL_BAR_Y = 32;
    private static final int TOTAL_BAR_HEIGHT = 3;
    private static final int TOTAL_BAR_WIDTH = 240;
    /** Loader warning line, only drawn when the pack asks for a newer NeoForge. */
    private static final int WARNING_Y = 38;
    private static final int TABS_Y = 48;
    private static final int TAB_HEIGHT = 18;
    /** Upper bound for a tab button; the real width shrinks on narrow windows. */
    private static final int TAB_MAX_WIDTH = 90;
    private static final int TAB_MIN_WIDTH = 60;
    private static final int TAB_GAP = 4;
    private static final int LIST_TOP = 70;
    /** Room reserved above the list for the config warning line. */
    private static final int WARNING_HEIGHT = 14;
    private static final int FOOTER_HEIGHT = 40;

    private static final int ENTRY_HEIGHT = 36;
    private static final int ROW_MAX_WIDTH = 420;
    private static final int ROW_BUTTON_WIDTH = 90;
    private static final int BUTTON_HEIGHT = 20;

    private static final int TEXT_COLOR = 0xFFFFFFFF;
    private static final int SUBTLE_TEXT_COLOR = 0xFFA0A0A0;
    private static final int ERROR_TEXT_COLOR = 0xFFFF6B6B;
    private static final int WARNING_TEXT_COLOR = 0xFFFFC85C;
    /** Per row transfer speed; green reads as "work in progress" without competing with errors. */
    private static final int SPEED_TEXT_COLOR = 0xFF7CE38B;
    private static final int BAR_TRACK_COLOR = 0x40FFFFFF;
    private static final int BAR_FILL_COLOR = 0xFF5AA9FF;

    private final StagingManager stagingManager = new StagingManager();
    private final UpdatePlanStore planStore = new UpdatePlanStore();
    private final PackIndexCache packCache = new PackIndexCache();
    private final Map<PackCategory, Button> tabButtons = new EnumMap<>(PackCategory.class);
    /** Rows per tab, rebuilt from the session; the lists never share storage. */
    private final Map<PackCategory, List<String>> grouped = new EnumMap<>(PackCategory.class);

    private PackCategory currentCategory = PackCategory.MODS;
    /** Guards the cache/fetch kick-off in {@link #init()}, which also runs on window resize. */
    private boolean started;
    private boolean refreshing;
    private boolean fetchFailed;
    private boolean probing;
    /** Epoch millis of the fetch the currently displayed rows came from; null when unknown. */
    @Nullable
    private Long fetchedAt;
    /** Set when the pack needs a newer NeoForge than the running one; never blocks updating. */
    @Nullable
    private Component loaderWarning;
    /** First download URL of the pack, used as the speed probe target. */
    @Nullable
    private String probeTargetUrl;
    private GitHubMirror selectedMirror = GitHubMirror.DIRECT;
    @Nullable
    private MirrorProbe.Result selectedResult;
    /** Rows currently in the list widget, so it is only rebuilt when the visible set changes. */
    @Nullable
    private List<String> renderedPaths;
    @Nullable
    private ModList modList;
    @Nullable
    private Button primaryButton;
    @Nullable
    private Button refreshButton;
    /** Y the list was last laid out at, so the config warning can shift it without re-creating it. */
    private int appliedListTop = LIST_TOP;

    public UpdatepackScreen() {
        super(TITLE);
    }

    private static Map<PackCategory, Component> createTabLabels() {
        Map<PackCategory, Component> labels = new EnumMap<>(PackCategory.class);
        labels.put(PackCategory.MODS, Component.translatable("gui.updatepack.tab.mods"));
        labels.put(PackCategory.RESOURCE_PACKS, Component.translatable("gui.updatepack.tab.resourcepacks"));
        labels.put(PackCategory.SHADERS, Component.translatable("gui.updatepack.tab.shaders"));
        labels.put(PackCategory.CONFIGS, Component.translatable("gui.updatepack.tab.configs"));
        return labels;
    }

    @Override
    protected void init() {
        super.init();

        this.tabButtons.clear();
        this.grouped.clear();
        PackCategory[] categories = PackCategory.values();
        for (PackCategory category : categories) {
            this.grouped.put(category, List.of());
        }
        int tabWidth = tabWidth();
        int totalWidth = categories.length * tabWidth + (categories.length - 1) * TAB_GAP;
        int tabX = this.width / 2 - totalWidth / 2;
        for (PackCategory category : categories) {
            Button tab = this.addRenderableWidget(Button.builder(TAB_LABELS.get(category),
                            button -> this.switchCategory(category))
                    .bounds(tabX, TABS_Y, tabWidth, TAB_HEIGHT)
                    .build());
            this.tabButtons.put(category, tab);
            tabX += tabWidth + TAB_GAP;
        }

        this.appliedListTop = this.listTop();
        int listHeight = Math.max(ENTRY_HEIGHT * 2, this.height - this.appliedListTop - FOOTER_HEIGHT);
        this.modList = this.addRenderableWidget(
                new ModList(this, this.minecraft, this.width, listHeight, this.appliedListTop, ENTRY_HEIGHT));

        int footerY = this.height - 28;
        this.primaryButton = this.addRenderableWidget(Button.builder(BUTTON_UPDATE_CATEGORY, button -> this.onPrimaryPressed())
                .bounds(this.width / 2 - 124, footerY, 120, BUTTON_HEIGHT)
                .build());
        this.addRenderableWidget(Button.builder(
                        Component.translatable("gui.updatepack.button.close"),
                        button -> this.onClose())
                .bounds(this.width / 2 + 4, footerY, 120, BUTTON_HEIGHT)
                .build());
        this.refreshButton = this.addRenderableWidget(Button.builder(BUTTON_REFRESH, button -> this.refreshPack())
                .bounds(this.width - 64, footerY, 56, BUTTON_HEIGHT)
                .build());

        // The queue is a session singleton; wiring the sink here is idempotent.
        UpdateSession.queue().setProgressSink(UpdateSession::putProgress);
        this.renderedPaths = null;
        this.syncWidgetState();
        this.startLoading();
    }

    /**
     * Releases the temporary {@code .mrpack} unless the next launch still needs it.
     *
     * <p>Overrides are unzipped during the session, but a download may still be running when the
     * screen closes, and the archive is also what the early service records in the plan. So it is
     * kept whenever an override is staged or a transfer is in flight, and its path is written into
     * {@code update-plan.json} for the early service to delete after applying.</p>
     */
    @Override
    public void removed() {
        super.removed();
        UpdateCheck.Result result = UpdateCheck.latest();
        PackIndex index = result == null ? null : result.index();
        Path temp = index == null ? null : index.tempMrpack();
        if (temp == null) {
            return;
        }
        if (!this.tempPackStillNeeded()) {
            deleteQuietly(temp);
            return;
        }
        try {
            if (!this.planStore.read().isEmpty()) {
                this.planStore.setTempMrpack(temp);
            }
        } catch (IOException e) {
            Updatepack.LOGGER.warn("Could not record the temporary pack in the update plan", e);
        }
    }

    /** @return {@code true} when a staged override or a running transfer still needs the archive. */
    private boolean tempPackStillNeeded() {
        for (ModUpdateItem item : UpdateSession.items()) {
            if (item.status() == UpdateStatus.DOWNLOADING) {
                return true;
            }
            if (item.isOverride() && item.status() == UpdateStatus.PENDING_RESTART) {
                return true;
            }
        }
        return false;
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            Updatepack.LOGGER.warn("Could not delete the temporary pack {}", path, e);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // Everything is derived from the session, so one sync before drawing keeps the widgets in
        // step with downloads that progressed while this screen was closed.
        this.syncWidgetState();
        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TEXT_COLOR);
        graphics.drawCenteredString(this.font, this.summaryComponent(), this.width / 2, SUMMARY_Y, SUBTLE_TEXT_COLOR);
        this.renderTotalBar(graphics);
        if (this.loaderWarning != null) {
            this.drawCenteredClipped(graphics, this.loaderWarning, WARNING_Y, WARNING_TEXT_COLOR);
        }
        if (this.currentCategory == PackCategory.CONFIGS) {
            // Configs are the only files that overwrite something the player may have edited.
            this.drawCenteredClipped(graphics, CONFIG_WARNING, LIST_TOP, WARNING_TEXT_COLOR);
        }
        if (this.visiblePaths().isEmpty()) {
            graphics.drawCenteredString(this.font, EMPTY_LIST, this.width / 2,
                    this.listTop() + 20, SUBTLE_TEXT_COLOR);
        }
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

        PackIndexCache.Snapshot snapshot = this.packCache.load(UpdateCheck.OWNER, UpdateCheck.REPO);
        if (snapshot != null && snapshot.index() != null) {
            this.fetchedAt = snapshot.fetchedAt();
            this.adoptCached(snapshot.index());
        }
        UpdateCheck.ensure().thenAcceptAsync(this::acceptCheckResult, Minecraft.getInstance());
    }

    /** Builds rows from a cached index off the client thread, then merges them into the session. */
    private void adoptCached(PackIndex index) {
        CompletableFuture.supplyAsync(() -> UpdateCheck.buildItems(index))
                .thenAcceptAsync(UpdateSession::merge, Minecraft.getInstance());
    }

    /** Fetches a fresh pack index; only the refresh button and the retry affordance call this. */
    private void refreshPack() {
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
        if (result.failed() || result.index() == null) {
            // Keep whatever rows we already show (usually from the cache) so they stay readable.
            this.fetchFailed = true;
            return;
        }
        this.fetchedAt = result.checkedAt();
        this.fetchFailed = false;
        this.loaderWarning = result.hasLoaderWarning()
                ? Component.translatable(LOADER_WARNING_KEY, result.requiredLoader(), result.currentLoader())
                : null;
        // Overrides are read out of this archive, so the queue has to know where it is.
        UpdateSession.queue().setTempMrpack(result.index().tempMrpack());
        UpdateSession.merge(result.items());
        this.probeTargetUrl = firstDownloadUrl(result.index());
        this.probeMirrors();
    }

    @Nullable
    private static String firstDownloadUrl(PackIndex index) {
        return index.files().stream()
                .map(file -> file.firstDownload())
                .filter(url -> url != null && !url.isBlank())
                .findFirst()
                .orElse(null);
    }

    /* ------------------------------------------------------------------ actions */

    private void switchCategory(PackCategory category) {
        if (category == this.currentCategory) {
            return;
        }
        this.currentCategory = category;
        // Only the visible list changes; nothing is fetched again.
        this.renderedPaths = null;
        this.syncWidgetState();
    }

    private void onPrimaryPressed() {
        if (this.fetchFailed) {
            this.refreshPack();
        } else {
            this.startBatch();
        }
    }

    /** Single row button: stages exactly one pack file through the session queue. */
    private void startDownload(String path) {
        ModUpdateItem item = UpdateSession.item(path);
        if (item == null || !item.status().actionable()) {
            return;
        }
        ModUpdateItem downloading = item.withStatus(UpdateStatus.DOWNLOADING, null);
        UpdateSession.putItem(downloading);
        UpdateSession.queue().submitOne(downloading, this.stagingManager, this.planStore, UpdateSession::putItem);
    }

    /**
     * Starts every updatable row of the <em>current</em> tab.
     *
     * <p>Tab scoped on purpose: mixing mods and configs in one click would hide which of them will
     * be overwritten. The button label says so.</p>
     */
    private void startBatch() {
        List<ModUpdateItem> candidates = this.visiblePaths().stream()
                .map(UpdateSession::item)
                .filter(item -> item != null && item.status() == UpdateStatus.UPDATABLE)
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
     * Measures GitHub mirrors once per check and keeps the fastest for downloads.
     *
     * <p>Mirrors only rewrite {@code https://github.com/...} URLs, so probing is skipped when the
     * pack points somewhere else (e.g. the Modrinth CDN). There is no button for this: the result
     * only affects downloads, and the chosen source is shown in the footer.</p>
     */
    private void probeMirrors() {
        String target = this.probeTargetUrl;
        if (target == null || !target.startsWith("https://github.com/") || this.probing) {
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

    /** @return paths of the rows that belong to the current tab, in session order. */
    private List<String> visiblePaths() {
        return this.grouped.getOrDefault(this.currentCategory, List.of());
    }

    /**
     * Splits the session rows into one list per tab.
     *
     * <p>Rebuilt every frame instead of being stored per tab: the session stays the single source of
     * truth for status, so a download that finishes while another tab is open shows up correctly
     * when the player switches back.</p>
     */
    private void regroup() {
        for (PackCategory category : PackCategory.values()) {
            this.grouped.put(category, new ArrayList<>());
        }
        for (String path : UpdateSession.paths()) {
            this.grouped.get(PackCategory.of(path)).add(path);
        }
        for (PackCategory category : PackCategory.values()) {
            this.grouped.put(category, List.copyOf(this.grouped.get(category)));
        }
    }

    /** @return how many rows of {@code category} can still be downloaded. */
    private int updatableCount(PackCategory category) {
        int count = 0;
        for (String path : this.grouped.getOrDefault(category, List.of())) {
            ModUpdateItem item = UpdateSession.item(path);
            if (item != null && item.status() == UpdateStatus.UPDATABLE) {
                count++;
            }
        }
        return count;
    }

    /**
     * Tab width that fits all four labels plus their counters.
     *
     * <p>Counters are appended to the label, so the buttons have to be wider than the bare words;
     * on a narrow window they shrink instead of running off the screen.</p>
     */
    private int tabWidth() {
        int available = Math.max(PackCategory.values().length * TAB_MIN_WIDTH,
                this.width - 16 - (PackCategory.values().length - 1) * TAB_GAP);
        return Math.min(TAB_MAX_WIDTH, available / PackCategory.values().length);
    }

    /** @return y of the first list row; the config tab reserves a line for its warning. */
    private int listTop() {
        return this.currentCategory == PackCategory.CONFIGS ? LIST_TOP + WARNING_HEIGHT : LIST_TOP;
    }

    /** Keeps the list, the tabs and the footer buttons in step with the session. */
    private void syncWidgetState() {
        this.regroup();
        List<String> paths = this.visiblePaths();
        if (this.renderedPaths == null || !this.renderedPaths.equals(paths)) {
            this.renderedPaths = paths;
            if (this.modList != null) {
                this.modList.setItems(paths);
            }
        }

        // The config tab reserves a line for its warning; move the list instead of rebuilding it.
        int top = this.listTop();
        if (top != this.appliedListTop && this.modList != null) {
            this.appliedListTop = top;
            this.modList.updateSizeAndPosition(this.width,
                    Math.max(ENTRY_HEIGHT * 2, this.height - top - FOOTER_HEIGHT), top);
        }

        // The selected tab is shown disabled, which is the clearest "active" cue available without
        // a custom widget. The counter is refreshed here, so it follows downloads as they finish.
        this.tabButtons.forEach((category, button) -> {
            button.setMessage(TAB_LABELS.get(category).copy()
                    .append(" (" + this.updatableCount(category) + ")"));
            button.active = category != this.currentCategory;
        });

        if (this.primaryButton != null) {
            if (this.fetchFailed) {
                this.primaryButton.setMessage(BUTTON_RECHECK);
                this.primaryButton.active = true;
            } else {
                boolean anyUpdatable = this.updatableCount(this.currentCategory) > 0;
                this.primaryButton.setMessage(BUTTON_UPDATE_CATEGORY);
                this.primaryButton.active = anyUpdatable && !UpdateSession.queue().isBatchRunning();
            }
        }
        if (this.refreshButton != null) {
            // A running check owns the (multi megabyte) transfer; a second one would only compete.
            this.refreshButton.active = !this.refreshing && !UpdateCheck.isChecking();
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

        DownloadProgress pack = UpdateCheck.packProgress();
        if (!downloading && pack != null) {
            // The archive is fetched before rows can be installed; without this the screen sits on
            // "checking" for a whole minute on a slow line.
            int percent = Math.min(100, (int) Math.floor(pack.fraction() * 100.0F));
            if (pack.bytesPerSecond() > 0.0) {
                return Component.translatable("gui.updatepack.summary.fetching_pack",
                        String.valueOf(percent), formatSpeed(pack.bytesPerSecond()));
            }
            return Component.translatable("gui.updatepack.summary.fetching_pack_percent",
                    String.valueOf(percent));
        }
        if (downloading) {
            DownloadTotals totals = UpdateSession.totals();
            if (!totals.active()) {
                return SUMMARY_DOWNLOADING;
            }
            int percent = Math.min(100, (int) Math.floor(totals.fraction() * 100.0F));
            if (totals.bytesPerSecond() <= 0.0) {
                // Sizes are known before the first byte arrives; the speed word would only be a dash.
                return Component.translatable("gui.updatepack.summary.total_percent", String.valueOf(percent));
            }
            return Component.translatable(SUMMARY_TOTAL_KEY, String.valueOf(percent),
                    formatSpeed(totals.bytesPerSecond()));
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

    /** Shows how old the data is, and the GitHub source when mirrors actually apply. */
    private void renderSourceLine(GuiGraphics graphics) {
        Component line;
        if (this.probing) {
            line = MIRROR_PROBING;
        } else if (!this.mirrorsApplicable()) {
            line = this.freshnessText();
            if (line == null) {
                return;
            }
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

    private boolean mirrorsApplicable() {
        return this.probeTargetUrl != null && this.probeTargetUrl.startsWith("https://github.com/");
    }

    /** @return "刚刚更新" / "缓存 12 分钟前", or {@code null} before any pack index is known. */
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

    /**
     * Thin bar under the summary showing the progress of every active transfer together.
     *
     * <p>Hidden when nothing is downloading, so the header does not keep an empty groove.</p>
     */
    private void renderTotalBar(GuiGraphics graphics) {
        float fraction;
        DownloadTotals totals = UpdateSession.totals();
        if (totals.active()) {
            fraction = totals.fraction();
        } else {
            // No per-file transfer running: the bar tracks the archive download instead.
            DownloadProgress pack = UpdateCheck.packProgress();
            if (pack == null || pack.total() <= 0) {
                return;
            }
            fraction = pack.fraction();
        }
        int barWidth = Math.min(TOTAL_BAR_WIDTH, Math.max(80, this.width - 120));
        int barX = this.width / 2 - barWidth / 2;
        graphics.fill(barX, TOTAL_BAR_Y, barX + barWidth, TOTAL_BAR_Y + TOTAL_BAR_HEIGHT, BAR_TRACK_COLOR);
        int filled = (int) (barWidth * fraction);
        if (filled > 0) {
            graphics.fill(barX, TOTAL_BAR_Y, barX + filled, TOTAL_BAR_Y + TOTAL_BAR_HEIGHT, BAR_FILL_COLOR);
        }
    }

    /** Centres a line, clipping it to the window instead of letting it run off both edges. */
    private void drawCenteredClipped(GuiGraphics graphics, Component text, int y, int color) {
        String clipped = this.font.plainSubstrByWidth(text.getString(), Math.max(20, this.width - 16));
        graphics.drawCenteredString(this.font, clipped, this.width / 2, y, color);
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

    private static String formatSize(long bytes) {
        if (bytes <= 0) {
            return "?";
        }
        double kilobytes = bytes / 1024.0;
        if (kilobytes >= 1024.0) {
            return String.format(Locale.ROOT, "%.1f MB", kilobytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.0f KB", kilobytes);
    }

    /**
     * Scrolling list of pack rows. Rows render straight from the session, so downloads that finished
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

        /** Rebuilds the rows for the given paths, in the order of the session map. */
        void setItems(List<String> paths) {
            // clearEntries/addEntry are protected in AbstractSelectionList, hence this wrapper.
            this.clearEntries();
            for (String path : paths) {
                this.addEntry(new Entry(this.owner, path));
            }
            this.setScrollAmount(0.0);
        }

        static class Entry extends ContainerObjectSelectionList.Entry<Entry> {
            private final UpdatepackScreen owner;
            private final String path;
            private final Button actionButton;

            Entry(UpdatepackScreen owner, String path) {
                this.owner = owner;
                this.path = path;
                this.actionButton = Button.builder(
                                Component.empty(),
                                button -> owner.startDownload(this.path))
                        .size(ROW_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                               int mouseX, int mouseY, boolean hovering, float partialTick) {
                ModUpdateItem item = UpdateSession.item(this.path);
                if (item == null) {
                    return;
                }
                Font font = Minecraft.getInstance().font;

                this.actionButton.setMessage(item.status().label());
                this.actionButton.active = item.status().actionable();

                int buttonX = left + width - ROW_BUTTON_WIDTH - 4;
                DownloadProgress progress = item.status() == UpdateStatus.DOWNLOADING
                        ? UpdateSession.progress(this.path)
                        : null;
                // The live speed of this file sits right before the button, so a row can be read
                // without glancing at the progress line below it.
                String speed = progress == null ? null : formatSpeed(progress.bytesPerSecond());

                Component marker = (item.installed() ? MARKER_REPLACE : MARKER_NEW).copy()
                        .append(" · " + formatSize(item.fileSize()));
                int rightEdge = buttonX - 8;
                int speedWidth = speed == null ? 0 : font.width(speed);
                int speedX = rightEdge - speedWidth;
                int markerX = Math.max(left + 4,
                        speedX - (speed == null ? 0 : 10) - font.width(marker));
                int fileNameMaxWidth = Math.max(20, markerX - (left + 4) - 8);

                String fileName = font.plainSubstrByWidth(item.fileName(), fileNameMaxWidth);
                graphics.drawString(font, fileName, left + 4, top + 4, TEXT_COLOR, false);
                graphics.drawString(font, marker, markerX, top + 4, SUBTLE_TEXT_COLOR, false);
                if (speed != null) {
                    graphics.drawString(font, speed, speedX, top + 4, SPEED_TEXT_COLOR, false);
                }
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
                // The speed is already on the first line; the bar line keeps only the percentage.
                Component text = Component.translatable("gui.updatepack.progress", String.valueOf(percent));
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

            /**
             * Resolves a message that is a translation key; technical details are shown verbatim so
             * the exact cause survives into a bug report.
             */
            private static Component errorText(String message) {
                return message.startsWith("gui.updatepack.")
                        ? Component.translatable(message)
                        : Component.literal(message);
            }

            @Nullable
            private Component secondLine(ModUpdateItem item) {
                if (item.status() == UpdateStatus.PENDING_RESTART) {
                    return PENDING_HINT;
                }
                if (item.status() == UpdateStatus.FAILED && item.errorMsg() != null && !item.errorMsg().isEmpty()) {
                    return errorText(item.errorMsg());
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
