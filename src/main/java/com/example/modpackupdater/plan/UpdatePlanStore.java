package com.example.modpackupdater.plan;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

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
     * Adds {@code entry} to the plan, replacing any earlier entry that targets the same staged
     * file. Synchronized so parallel downloads cannot lose each other's entries.
     */
    public synchronized void appendEntry(PlanEntry entry) throws IOException {
        List<PlanEntry> merged = new ArrayList<>(this.read().entries());
        merged.removeIf(existing -> existing.newFile().equals(entry.newFile()));
        merged.add(entry);
        this.write(new UpdatePlan(merged));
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
