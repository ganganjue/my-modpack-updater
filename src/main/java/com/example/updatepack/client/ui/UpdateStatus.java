package com.example.updatepack.client.ui;

import net.minecraft.network.chat.Component;

/**
 * Lifecycle of a single mod inside the update screen.
 *
 * <p>Only {@link #UPDATABLE} and {@link #FAILED} leave the row button clickable; every other
 * state is a terminal or in-progress state for this screen.</p>
 */
public enum UpdateStatus {
    UPDATABLE("gui.updatepack.button.update", true),
    DOWNLOADING("gui.updatepack.button.downloading", false),
    PENDING_RESTART("gui.updatepack.button.pending", false),
    FAILED("gui.updatepack.button.retry", true),
    UP_TO_DATE("gui.updatepack.button.uptodate", false),
    /** The jar exists in mods/ but carries no mod metadata, e.g. the early service jar. */
    NON_MOD("gui.updatepack.button.not_a_mod", false);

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
