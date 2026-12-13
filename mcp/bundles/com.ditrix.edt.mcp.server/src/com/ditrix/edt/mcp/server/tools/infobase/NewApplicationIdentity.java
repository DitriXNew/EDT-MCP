/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import com._1c.g5.v8.dt.platform.services.model.InfobaseReference;
import com.ditrix.edt.mcp.server.host.Log;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationType;
import com.e1c.g5.dt.applications.infobases.IInfobaseApplication;

/** Matches the new application by type and infobase identity. */
final class NewApplicationIdentity
{
    private NewApplicationIdentity()
    {
    }

    /** Infobase application type ID as defined in the applications.infobases plugin.xml. */
    static final String INFOBASE_APP_TYPE = "com.e1c.g5.dt.applications.type.infobase"; //$NON-NLS-1$

    /**
     * What comparing ONE application against the new infobase produced. A comparison that could not be
     * made is deliberately NOT folded into {@link #NO_MATCH}: since the read-back now decides whether
     * the call succeeds, "I could not tell" must not be reported as "it is not there" (issue #412).
     */
    enum MatchResult
    {
        /** This application IS the one that was just created/registered. */
        MATCH,
        /**
         * This application is decidably a different one.
         *
         * <p><strong>The rule for every matcher:</strong> {@code NO_MATCH} is an ASSERTION — both
         * sides were read and they differ. Anything that is not an established difference (an
         * absent or unreadable type, name or infobase reference, or a failure while reading one)
         * is {@link #UNDECIDABLE}. This is what keeps a refusal ({@code boundToProject:false})
         * reachable only from a comparison that actually happened; the mechanism enforces it —
         * {@link #matchesApplicationType} is the only type test, and
         * {@link CreateInfobaseTool#readOneApplication} is the only place an application is read.
         */
        NO_MATCH,
        /** The comparison could not be made (missing/unreadable identity), so nothing was established. */
        UNDECIDABLE
    }

    /** Identifies the JUST-created application among the project's applications (tri-state). */
    interface ApplicationMatcher
    {
        MatchResult match(IApplication app);
    }

    /**
     * The ONLY type test in the read-back, shared by both matchers so neither can regress on its own:
     * a type that is present and different is an established {@link MatchResult#NO_MATCH}, while a
     * type that cannot be read at all is {@link MatchResult#UNDECIDABLE} — "I could not see what this
     * is" is not "this is not it".
     */
    static MatchResult matchesApplicationType(IApplication app, String expectedTypeId)
    {
        IApplicationType type = app.getType();
        if (type == null)
        {
            return MatchResult.UNDECIDABLE;
        }
        // Read the id ONCE: comparing a second read would let a value that arrived null decide
        // "different", which is the very substitution this gate exists to prevent.
        String typeId = type.getId();
        if (typeId == null)
        {
            return MatchResult.UNDECIDABLE;
        }
        return expectedTypeId.equals(typeId) ? MatchResult.MATCH : MatchResult.NO_MATCH;
    }

    /**
     * Whether the application is the newly created FILE infobase application, identified by type and
     * a connection-string match against {@code ibRef}. Read-only.
     *
     * <p>A different type is a decidable {@link MatchResult#NO_MATCH}; an infobase application whose
     * identity cannot be read is {@link MatchResult#UNDECIDABLE}, so an unreadable connection string
     * cannot masquerade as "this is not the one" and turn into a refusal (issue #412).
     */
    static MatchResult isMatchingNewInfobaseApp(IApplication app, InfobaseReference ibRef)
    {
        MatchResult byType = matchesApplicationType(app, INFOBASE_APP_TYPE);
        if (byType != MatchResult.MATCH)
        {
            return byType; // A readable, different type is a real miss; an unreadable one is not.
        }
        if (!(app instanceof IInfobaseApplication))
        {
            // It claims to BE an infobase application but does not expose one, so its infobase
            // identity cannot be read - which is not the same as being a different infobase.
            return MatchResult.UNDECIDABLE;
        }
        InfobaseReference appRef = ((IInfobaseApplication)app).getInfobase();
        if (appRef == null)
        {
            return MatchResult.UNDECIDABLE;
        }
        return matchesRef(appRef, ibRef);
    }

    /**
     * Checks whether two references identify the same registered infobase by UUID. A miss is what makes the read-back report
     * NOT_BOUND (it no longer merely skips the applicationId echo), so a comparison that could not be
     * made - an absent or unreadable UUID, or a failure while reading one - returns
     * {@link MatchResult#UNDECIDABLE} rather than a confident "different".
     */
    static MatchResult matchesRef(InfobaseReference a, InfobaseReference b)
    {
        try
        {
            if (a.getUuid() == null || b.getUuid() == null)
            {
                return MatchResult.UNDECIDABLE;
            }
            return a.getUuid().equals(b.getUuid()) ? MatchResult.MATCH : MatchResult.NO_MATCH;
        }
        catch (Exception e)
        {
            Log.error("create_infobase: could not compare an application's infobase " //$NON-NLS-1$
                + "reference with the new one", e); //$NON-NLS-1$
            return MatchResult.UNDECIDABLE;
        }
    }
}
