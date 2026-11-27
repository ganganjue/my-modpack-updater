package com.example.modpackupdater.plan;

import java.util.List;

/**
 * Content of {@code update-plan.json}: everything the early service has to apply on next launch.
 */
public record UpdatePlan(List<PlanEntry> entries) {
    public static final UpdatePlan EMPTY = new UpdatePlan(List.of());

    public UpdatePlan {
        entries = entries == null ? List.of() : List.copyOf(entries);
    }

    public boolean isEmpty() {
        return this.entries.isEmpty();
    }
}
