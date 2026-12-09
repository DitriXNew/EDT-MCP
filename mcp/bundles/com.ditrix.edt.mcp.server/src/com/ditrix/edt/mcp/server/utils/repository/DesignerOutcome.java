/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.repository;

import java.util.List;

/**
 * What one Designer batch launch did, read from its exit code and its English output only. Every text in it is
 * already scrubbed of credentials.
 *
 * @param status the classification
 * @param exitCode the process exit code, {@code -1} when it was stopped on time-out or its result could not be read
 * @param timedOut whether the launch ran past its time limit and was stopped
 * @param lockedByOthers objects Designer reported as locked by another user
 * @param objectNotChanged whether Designer reported {@code Object is not changed}
 * @param infobaseBusy whether Designer could not lock the infobase (it is open in another Designer)
 * @param unrecognizedLines output lines that match no known message, at most {@link DesignerOutputParser#MAX_LINES}
 * @param reason one English sentence on why the status is what it is
 */
public record DesignerOutcome(Status status, int exitCode, boolean timedOut, List<LockedObject> lockedByOthers,
    boolean objectNotChanged, boolean infobaseBusy, List<String> unrecognizedLines, String reason)
{
    /** The classification of a launch. */
    public enum Status
    {
        /** Exit code 0 and every output line is a known message. */
        SUCCEEDED,
        /**
         * A non-zero exit code explained by known messages only. A failed lock list is not atomic: objects that are
         * not in {@link DesignerOutcome#lockedByOthers()} may have been locked all the same.
         */
        FAILED,
        /**
         * The output was cut off, missing, unknown or contradicts the exit code, or the launch was stopped on
         * time-out: the repository may have been changed in part, so the state must be read again before the next
         * change. Never treated as success.
         */
        UNKNOWN
    }

    /**
     * An object Designer reported as locked by another user.
     *
     * @param name the object as Designer printed it, in the configuration language ({@code Справочник.Товары})
     * @param canonicalFqn the same object with the English type token ({@code Catalog.Товары})
     * @param owner the repository user that holds the lock
     */
    public record LockedObject(String name, String canonicalFqn, String owner)
    {
    }

    public DesignerOutcome
    {
        lockedByOthers = List.copyOf(lockedByOthers);
        unrecognizedLines = List.copyOf(unrecognizedLines);
    }
}
