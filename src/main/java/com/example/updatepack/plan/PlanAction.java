package com.example.updatepack.plan;

/**
 * What the early service has to do with one plan entry.
 *
 * <p>{@link #REPLACE} is the normal case: a staged file takes the place of the local one. {@link
 * #DELETE} was requested from the update screen and only removes the local file (into the backup
 * folder, so it stays recoverable); it needs no staged file.</p>
 */
public enum PlanAction {
    REPLACE,
    DELETE
}
