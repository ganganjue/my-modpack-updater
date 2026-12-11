package com.example.updatepack.client.ui;

import net.minecraft.network.chat.Component;

/**
 * Lifecycle of a single mod inside the update screen.
 *
 * <p>Only {@link #UPDATABLE} and {@link #FAILED} leave the row button clickable; every other
 * state is a terminal or in-progress state for this screen. Row level actions that are not about
 * downloading (ignore, restore, delete, undo) are decided by the screen from these states.</p>
 */
public enum UpdateStatus {
    UPDATABLE("gui.updatepack.button.update", true),
    DOWNLOADING("gui.updatepack.button.downloading", false),
    PENDING_RESTART("gui.updatepack.button.pending", false),
    FAILED("gui.updatepack.button.retry", true),
    UP_TO_DATE("gui.updatepack.button.uptodate", false),
    /** Listed in {@code updatepack-blacklist.json}: never downloaded, never counted as an update. */
    BLACKLISTED("gui.updatepack.button.blacklisted", false),
    /** A removal is queued in the plan and happens on the next launch. */
    PENDING_DELETE("gui.updatepack.button.pending_delete", false);

    private final String labelKey;
    private final boolean actionable;

    UpdateStatus(String labelKey, boolean actionable) {
        this.labelKey = labelKey;
        this.actionable = actionable;
    }

    /** Localised button label for this state. */
    public Component label() {
        return Component.translatable(this.labelKey);
    }

    /** Whether the row button may be clicked in this state. */
    public boolean actionable() {
        return this.actionable;
    }
}
