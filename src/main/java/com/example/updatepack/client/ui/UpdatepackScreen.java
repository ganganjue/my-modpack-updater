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
import com.example.updatepack.plan.PlanAction;
import com.example.updatepack.plan.PlanEntry;
import com.example.updatepack.plan.UpdatePlanStore;
import com.example.updatepack.util.BlacklistStore;
import com.example.updatepack.util.PackIndexCache;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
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
    private static final Component BUTTON_BLACKLIST = Component.translatable("gui.updatepack.button.blacklist");
    private static final Component BUTTON_UNBLACKLIST = Component.translatable("gui.updatepack.button.unblacklist");
    private static final Component BUTTON_CANCEL_DELETE = Component.translatable("gui.updatepack.button.cancel_delete");
    private static final Component DELETE_LABEL = Component.literal("\u00d7");
    private static final Component DELETE_TOOLTIP = Component.translatable("gui.updatepack.button.delete.tooltip");
    private static final Component PENDING_DELETE_HINT = Component.translatable("gui.updatepack.hint.pending_delete");
    private static final Component IGNORED_HINT = Component.translatable("gui.updatepack.hint.ignored");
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
    /** Ignore / restore / undo; one slot, three meanings depending on the row state. */
    private static final int SIDE_BUTTON_WIDTH = 46;
    /** The "x" that removes the local file; narrow on purpose, the tooltip explains it. */
    private static final int DELETE_BUTTON_WIDTH = 22;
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
    private final BlacklistStore blacklistStore = new BlacklistStore();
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
     * The single secondary button does whatever the row currently needs: ignore it, put it back,
     * or undo a queued removal.
     */
    void onSideAction(String path) {
        ModUpdateItem item = UpdateSession.item(path);
        if (item == null) {
            return;
        }
        switch (item.status()) {
            case BLACKLISTED -> this.setIgnored(item, false);
            case PENDING_DELETE -> this.cancelDelete(item);
            default -> this.setIgnored(item, true);
        }
    }

    /** Adds or removes {@code item} from the ignore list and refreshes just that row. */
    private void setIgnored(ModUpdateItem item, boolean ignored) {
        this.runIo(() -> {
            if (!ignored) {
                this.blacklistStore.remove(item.path());
                return;
            }
            this.blacklistStore.add(item.path(), item.fileName());
            // An update that was already queued must not slip in after the player said "not this
            // one": drop the plan entry and the staged copy for this path.
            this.planStore.removeEntry(item.path());
            this.deleteStagedCopy(item.path());
        }, () -> this.refreshRow(item));
    }

    /** Removes a previously staged download for {@code path}, if any. */
    private void deleteStagedCopy(String path) throws IOException {
        Path staging = this.stagingManager.getStagingDir();
        Path staged = staging.resolve(path.replace('\\', '/')).normalize();
        if (staged.startsWith(staging)) {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * Queues a removal for the next launch.
     *
     * <p>{@code mods/} is never touched while the game runs, so this only writes a plan entry; the
     * early service moves the file into the backup folder before the mods scan. Deleting is
     * independent of the ignore list: if the pack still lists the file it shows up as a new
     * install on the next check, and the player can ignore it then.</p>
     */
    void requestDelete(String path) {
        ModUpdateItem item = UpdateSession.item(path);
        if (item == null || !item.installed()) {
            return;
        }
        this.runIo(() -> {
            this.planStore.appendEntry(new PlanEntry(
                    item.path(),
                    item.fileName(),
                    item.fileName(),
                    item.category().planKind(),
                    item.source(),
                    item.category() == PackCategory.CONFIGS,
                    PlanAction.DELETE));
            // A copy downloaded earlier for this path must not linger in staging forever.
            this.deleteStagedCopy(item.path());
        }, () -> UpdateSession.putItem(item.withStatus(UpdateStatus.PENDING_DELETE, null)));
    }

    /** Drops the queued removal and restores the row to whatever it would be without it. */
    private void cancelDelete(ModUpdateItem item) {
        this.runIo(() -> this.planStore.removeDeletes(item.path()), () -> this.refreshRow(item));
    }

    /** Runs file work off the client thread, then {@code onDone} on it. Failures only get logged. */
    private void runIo(IoAction action, Runnable onDone) {
        CompletableFuture.runAsync(() -> {
            try {
                action.run();
            } catch (IOException | RuntimeException e) {
                Updatepack.LOGGER.warn("Could not update the ignore list or the plan", e);
            }
        }).thenRunAsync(onDone, Minecraft.getInstance());
    }

    private void refreshRow(ModUpdateItem item) {
        UpdateCheck.recheckItem(item).thenAccept(UpdateSession::putItem);
    }

    /** File work that may fail; kept separate so the lambda does not need a checked catch. */
    private interface IoAction {
        void run() throws IOException;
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
        int ignored = 0;
        boolean downloading = false;
        boolean failed = false;
        boolean pendingRestart = false;
        for (ModUpdateItem item : items) {
            switch (item.status()) {
                case DOWNLOADING -> downloading = true;
                case FAILED -> failed = true;
                case UPDATABLE -> updatable++;
                case PENDING_RESTART -> pendingRestart = true;
                case BLACKLISTED -> ignored++;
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
        Component summary;
        if (downloading) {
            DownloadTotals totals = UpdateSession.totals();
            int percent = Math.min(100, (int) Math.floor(totals.fraction() * 100.0F));
            if (!totals.active()) {
                summary = SUMMARY_DOWNLOADING;
            } else if (totals.bytesPerSecond() <= 0.0) {
                // Sizes are known before the first byte arrives; the speed word would only be a dash.
                summary = Component.translatable("gui.updatepack.summary.total_percent", String.valueOf(percent));
            } else {
                summary = Component.translatable(SUMMARY_TOTAL_KEY, String.valueOf(percent),
                        formatSpeed(totals.bytesPerSecond()));
            }
        } else if (failed) {
            summary = SUMMARY_PARTIAL_FAILED;
        } else if (pendingRestart && updatable == 0) {
            summary = SUMMARY_ALL_PENDING;
        } else if (updatable > 0) {
            summary = Component.translatable("gui.updatepack.summary.updates_found", String.valueOf(updatable));
        } else {
            summary = SUMMARY_UP_TO_DATE;
        }
        if (ignored <= 0) {
            return summary;
        }
        return summary.copy().append(Component.translatable(
                "gui.updatepack.summary.blacklisted_suffix", String.valueOf(ignored)));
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
            private final Button sideButton;
            private final Button deleteButton;

            Entry(UpdatepackScreen owner, String path) {
                this.owner = owner;
                this.path = path;
                this.actionButton = Button.builder(Component.empty(), button -> owner.startDownload(this.path))
                        .size(ROW_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
                this.sideButton = Button.builder(Component.empty(), button -> owner.onSideAction(this.path))
                        .size(SIDE_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
                this.deleteButton = Button.builder(DELETE_LABEL, button -> owner.requestDelete(this.path))
                        .size(DELETE_BUTTON_WIDTH, BUTTON_HEIGHT)
                        .build();
                this.deleteButton.setTooltip(Tooltip.create(DELETE_TOOLTIP));
            }

            private static boolean sideVisible(ModUpdateItem item) {
                return item != null && item.status() != UpdateStatus.DOWNLOADING;
            }

            private static boolean deleteVisible(ModUpdateItem item) {
                if (item == null || !item.installed()) {
                    return false;
                }
                return switch (item.status()) {
                    case DOWNLOADING, PENDING_RESTART, PENDING_DELETE -> false;
                    default -> true;
                };
            }

            private static Component sideLabel(ModUpdateItem item) {
                return switch (item.status()) {
                    case BLACKLISTED -> BUTTON_UNBLACKLIST;
                    case PENDING_DELETE -> BUTTON_CANCEL_DELETE;
                    default -> BUTTON_BLACKLIST;
                };
            }

            @Override
            public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                               int mouseX, int mouseY, boolean hovering, float partialTick) {
                ModUpdateItem item = UpdateSession.item(this.path);
                if (item == null) {
                    return;
                }
                Font font = Minecraft.getInstance().font;

                boolean showSide = sideVisible(item);
                boolean showDelete = deleteVisible(item);

                // Buttons are laid out from the right edge so the row degrades by dropping text
                // (marker, then speed) instead of overlapping them.
                int cursor = left + width - 4;
                int deleteX = 0;
                if (showDelete) {
                    deleteX = cursor - DELETE_BUTTON_WIDTH;
                    cursor = deleteX - 4;
                }
                int sideX = 0;
                if (showSide) {
                    sideX = cursor - SIDE_BUTTON_WIDTH;
                    cursor = sideX - 4;
                }
                int buttonX = cursor - ROW_BUTTON_WIDTH;
                int textRight = buttonX - 8;

                DownloadProgress progress = item.status() == UpdateStatus.DOWNLOADING
                        ? UpdateSession.progress(this.path)
                        : null;
                // The live speed of this file sits between the name and the buttons, so a row can be
                // read without glancing at the progress line below it.
                String speed = progress == null ? null : formatSpeed(progress.bytesPerSecond());
                Component marker = (item.installed() ? MARKER_REPLACE : MARKER_NEW).copy()
                        .append(" · " + formatSize(item.fileSize()));

                int textWidth = textRight - (left + 4);
                boolean showSpeed = speed != null && textWidth >= 160;
                boolean showMarker = textWidth - (showSpeed ? font.width(speed) + 10 : 0) >= 80;

                int textEdge = textRight;
                int speedX = 0;
                if (showSpeed) {
                    speedX = textEdge - font.width(speed);
                    textEdge = speedX - 10;
                }
                int markerX = textEdge;
                if (showMarker) {
                    textEdge -= font.width(marker);
                }
                int fileNameMaxWidth = Math.max(20, textEdge - (left + 4) - 8);

                String fileName = font.plainSubstrByWidth(item.fileName(), fileNameMaxWidth);
                graphics.drawString(font, fileName, left + 4, top + 4, TEXT_COLOR, false);
                if (showMarker) {
                    graphics.drawString(font, marker, markerX, top + 4, SUBTLE_TEXT_COLOR, false);
                }
                if (showSpeed) {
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

                int buttonY = top + (height - BUTTON_HEIGHT) / 2;
                this.actionButton.setMessage(item.status().label());
                this.actionButton.active = item.status().actionable();
                this.actionButton.setX(buttonX);
                this.actionButton.setY(buttonY);
                this.actionButton.render(graphics, mouseX, mouseY, partialTick);

                if (showSide) {
                    this.sideButton.setMessage(sideLabel(item));
                    this.sideButton.setX(sideX);
                    this.sideButton.setY(buttonY);
                    this.sideButton.render(graphics, mouseX, mouseY, partialTick);
                }
                if (showDelete) {
                    this.deleteButton.setX(deleteX);
                    this.deleteButton.setY(buttonY);
                    this.deleteButton.render(graphics, mouseX, mouseY, partialTick);
                }
            }

            /** Thin bar on the left, "下载中 42%" on the right. */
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
                return switch (item.status()) {
                    case PENDING_RESTART -> PENDING_HINT;
                    case PENDING_DELETE -> PENDING_DELETE_HINT;
                    case BLACKLISTED -> IGNORED_HINT;
                    case FAILED -> item.errorMsg() == null || item.errorMsg().isEmpty()
                            ? null
                            : errorText(item.errorMsg());
                    default -> null;
                };
            }

            private int secondLineColor(ModUpdateItem item) {
                return switch (item.status()) {
                    case FAILED -> ERROR_TEXT_COLOR;
                    case BLACKLISTED -> WARNING_TEXT_COLOR;
                    default -> SUBTLE_TEXT_COLOR;
                };
            }

            private List<Button> visibleButtons(ModUpdateItem item) {
                List<Button> buttons = new ArrayList<>(3);
                buttons.add(this.actionButton);
                if (sideVisible(item)) {
                    buttons.add(this.sideButton);
                }
                if (deleteVisible(item)) {
                    buttons.add(this.deleteButton);
                }
                return buttons;
            }

            @Override
            public List<? extends GuiEventListener> children() {
                return this.visibleButtons(UpdateSession.item(this.path));
            }

            @Override
            public List<? extends NarratableEntry> narratables() {
                return this.visibleButtons(UpdateSession.item(this.path));
            }
        }
    }
}
