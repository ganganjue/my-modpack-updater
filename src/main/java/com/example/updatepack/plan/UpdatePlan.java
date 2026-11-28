package com.example.updatepack.plan;

import java.util.List;

import javax.annotation.Nullable;

/**
 * Content of {@code update-plan.json}: everything the early service has to apply on next launch.
 *
 * @param tempMrpackPath absolute path of the downloaded {@code .mrpack} that some entries were
 *                       extracted from; the early service deletes it once the plan is applied.
 *                       {@code null} when nothing came from the archive
 * @param entries        the replacements, in the order they were queued
 */
public record UpdatePlan(@Nullable String tempMrpackPath, List<PlanEntry> entries) {
    public static final UpdatePlan EMPTY = new UpdatePlan(null, List.of());

    public UpdatePlan {
        entries = entries == null ? List.of() : List.copyOf(entries);
        if (tempMrpackPath != null && tempMrpackPath.isBlank()) {
            tempMrpackPath = null;
        }
    }

    public boolean isEmpty() {
        return this.entries.isEmpty();
    }
}
