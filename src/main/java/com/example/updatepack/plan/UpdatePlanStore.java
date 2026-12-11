package com.example.updatepack.plan;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.logging.LogUtils;

import net.neoforged.fml.loading.FMLPaths;

/**
 * Reads and writes {@code update-plan.json} in the game directory.
 *
 * <p>The file is small, so every mutation is a read-modify-write of the whole document. Writes go
 * through a temporary file and an atomic rename, which keeps the plan readable for the early
 * service even if the game is killed mid-write.</p>
 */
public final class UpdatePlanStore {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String PLAN_FILE_NAME = "update-plan.json";
    private static final String PLAN_TEMP_NAME = PLAN_FILE_NAME + ".tmp";

    public Path getPlanPath() {
        return FMLPaths.GAMEDIR.get().resolve(PLAN_FILE_NAME);
    }

    /** Returns the stored plan, or an empty plan when the file is missing or unreadable. */
    public synchronized UpdatePlan read() {
        Path path = this.getPlanPath();
        if (!Files.isRegularFile(path)) {
            return UpdatePlan.EMPTY;
        }
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            UpdatePlan plan = GSON.fromJson(reader, UpdatePlan.class);
            return plan == null ? UpdatePlan.EMPTY : plan;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not read {}; treating the plan as empty", path, e);
            return UpdatePlan.EMPTY;
        }
    }

    /**
     * Adds {@code entry} to the plan, replacing any earlier entry that targets the same path.
     * Synchronized so parallel downloads cannot lose each other's entries.
     *
     * <p>Nothing else in the plan is touched: parallel entries keep their order and an existing
     * {@code tempMrpackPath} survives unless this call supplies a new one.</p>
     */
    public synchronized void appendEntry(PlanEntry entry) throws IOException {
        this.appendEntry(entry, null);
    }

    /**
     * Same as {@link #appendEntry(PlanEntry)}, additionally recording the pack archive the entry was
     * extracted from.
     *
     * @param tempMrpack the downloaded {@code .mrpack}, or {@code null} to keep the record unchanged
     */
    public synchronized void appendEntry(PlanEntry entry, @Nullable Path tempMrpack) throws IOException {
        UpdatePlan current = this.read();
        List<PlanEntry> merged = new ArrayList<>(current.entries());
        merged.removeIf(existing -> existing.path().equals(entry.path()));
        merged.add(entry);
        String temp = tempMrpack != null ? tempMrpack.toAbsolutePath().toString() : current.tempMrpackPath();
        this.write(new UpdatePlan(temp, merged));
    }

    /**
     * Records the pack archive so the early service can delete it after applying the plan.
     *
     * <p>Does nothing when the plan is empty: a plan with no entries would make the early service
     * skip everything, and the file is better removed by the caller.</p>
     */
    public synchronized void setTempMrpack(@Nullable Path tempMrpack) throws IOException {
        UpdatePlan current = this.read();
        if (current.isEmpty() || tempMrpack == null) {
            return;
        }
        this.write(new UpdatePlan(tempMrpack.toAbsolutePath().toString(), current.entries()));
    }

    /**
     * Drops every pending entry for {@code path}, whatever its action.
     *
     * <p>Used when a row is ignored after it was already queued: "do not update this" has to win
     * over a download that finished a moment earlier, otherwise the file changes on the next launch
     * while the screen says it is ignored.</p>
     */
    public synchronized void removeEntry(String path) throws IOException {
        UpdatePlan current = this.read();
        List<PlanEntry> kept = new ArrayList<>(current.entries());
        if (!kept.removeIf(entry -> entry.path().equals(path))) {
            return;
        }
        this.write(new UpdatePlan(current.tempMrpackPath(), kept));
    }

    /**
     * Drops any pending {@link PlanAction#DELETE} for {@code path}, used by the "undo" button.
     *
     * <p>Replacement entries for the same path are left alone: undoing a removal must not throw
     * away an update the player already downloaded.</p>
     */
    public synchronized void removeDeletes(String path) throws IOException {
        UpdatePlan current = this.read();
        List<PlanEntry> kept = new ArrayList<>(current.entries());
        if (!kept.removeIf(entry -> entry.deletes() && entry.path().equals(path))) {
            return;
        }
        this.write(new UpdatePlan(current.tempMrpackPath(), kept));
    }

    /** @return the pack archive referenced by the stored plan, or {@code null}. */
    @Nullable
    public String tempMrpackPath() {
        return this.read().tempMrpackPath();
    }

    private void write(UpdatePlan plan) throws IOException {
        Path path = this.getPlanPath();
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path temp = path.resolveSibling(PLAN_TEMP_NAME);
        Files.writeString(temp, GSON.toJson(plan), StandardCharsets.UTF_8);
        try {
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            LOGGER.warn("Atomic move unsupported for {}, falling back to a normal replace", path);
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
