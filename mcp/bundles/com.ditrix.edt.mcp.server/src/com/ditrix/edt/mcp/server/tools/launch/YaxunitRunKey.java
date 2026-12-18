/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.launch;

import com.ditrix.edt.mcp.server.utils.LaunchUpdateScope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;

import com.ditrix.edt.mcp.server.utils.StandaloneServerPortConflictPolicy;
import com.ditrix.edt.mcp.server.tools.launch.YaxunitRun.RunRequest;

/** Stable launch and report identities for YAXUnit requests. */
final class YaxunitRunKey
{
    private YaxunitRunKey() { }

    /**
     * Returns a stable directory under the system temp folder for the given run key.
     */
    static Path stableReportDir(String runKey)
    {
        String safeKey = runKey.replaceAll("[^a-zA-Z0-9_.-]", "_"); //$NON-NLS-1$ //$NON-NLS-2$
        // Always preserve a unique hash suffix so different runs can never collide into the same dir.
        String uniqueSuffix = sha1Full(runKey);
        int maxSafeKeyLength = Math.max(0, 80 - uniqueSuffix.length() - 1);
        if (safeKey.length() > maxSafeKeyLength)
        {
            safeKey = safeKey.substring(0, maxSafeKeyLength);
        }
        String dirName = safeKey.isEmpty() ? uniqueSuffix : safeKey + "_" + uniqueSuffix; //$NON-NLS-1$
        return Paths.get(System.getProperty("java.io.tmpdir"), "edt-mcp-yaxunit", dirName); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Computes a full hex SHA-1 hash for values that must remain unique after truncation.
     */
    private static String sha1Full(String input)
    {
        try
        {
            MessageDigest md = MessageDigest.getInstance("SHA-1"); //$NON-NLS-1$ // NOSONAR not a security use: a stable run and report-directory key
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest)
            {
                hex.append(String.format("%02x", b)); //$NON-NLS-1$
            }
            return hex.toString();
        }
        catch (Exception e)
        {
            return Integer.toHexString(input.hashCode());
        }
    }

    /**
     * Builds the stable run key that identifies one (launch target + filter + freshness
     * guarantee) combination.
     *
     * <p>The launch config name is the key root — stable across the
     * {@code (project, applicationId)} and {@code launchConfigurationName} call styles. Everything
     * that changes WHICH tests run, WHERE they run, or WHAT code they run against is folded into
     * the hash, because the key governs live-job reuse ({@link YaxunitJobSubmission#RUN_JOBS}), active-launch reuse
     * ({@link YaxunitLaunchRegistry#ACTIVE_LAUNCHES}) and the report directory ({@link #stableReportDir}), and those
     * reuse checks happen BEFORE preparation. A term
     * that is NOT in the key lets a run started under one request be polled by — and have its
     * report delivered to — a call that asked for a different one, and the answer is
     * indistinguishable from an honest fresh run.
     *
     * <p>Every term, and why it changes the outcome:
     * <ul>
     *   <li>the RESOLVED {@code applicationId} — the config name does NOT pin it: a named launch
     *       configuration is returned BY NAME, and a caller-supplied {@code applicationId} then
     *       overrides the config's own binding (see {@code deriveLaunchContext}) and is stamped
     *       onto the launch working copy. Two calls naming one config and two applications run
     *       against two infobases;</li>
     *   <li>the RESOLVED {@code projectName} — the project the pre-launch chain recompiles and
     *       locks on. (It is NOT the project the client launches with: that one comes from the
     *       launch configuration itself.) Keying the RESOLVED values rather than the request's is
     *       also what keeps the two call styles that reach one target sharing a run;</li>
     *   <li>{@code extensions} / {@code modules} / {@code tests} / {@code tags} — WHICH tests run;
     *       normalised through {@link #filterKeyPart} so two requests that generate a
     *       byte-identical {@code xUnitParams.json} filter are one run;</li>
     *   <li>the auto-chain — {@code updateBeforeLaunch} and {@code updateScope} as a single
     *       {@linkplain #preLaunchKeyPart term}: whether the extension is recomputed and the
     *       infobase updated before the run, and which projects that covers. A call asking for
     *       a refresh must never be answered by a run started without one: that report came
     *       from a possibly STALE {@code .cfe} and reads exactly like an honest one;</li>
     *   <li>{@code externalChanges} — how EDT's conflict modal is answered; one of the answers
     *       rewrites project sources. Kept UNCONDITIONAL, unlike the scope: its contract states
     *       no applicability condition, so there is nothing declared to lean on. Today the code
     *       happens to make it inert with the chain off (no preparation runs, and both arm paths
     *       null the policy), but that is an implementation detail no test or contract holds in
     *       place; narrowing the key on it would turn a future change into a silently wrong
     *       report, while keeping it costs at most one extra run.</li>
     * </ul>
     *
     * <p>Deliberately NOT keyed: {@code timeout} (the caller's waiting window — keying it would
     * drop a Pending report the moment a caller retried with a longer one) and {@code debug} (the
     * DEBUG path returns before any run key exists). The request's own
     * {@code configName}/{@code projectName}/{@code applicationId} are not keyed either; their
     * RESOLVED counterparts are, above.
     *
     * <p>Terms are {@linkplain #framed length-framed} rather than joined with a separator. Most
     * of them are caller-controlled strings, and a separator join is forgeable across any two
     * adjacent parts whenever one ENDS with the separator and the next BEGINS with it: under
     * the previous literal {@code "|"} joiner, {@code extensions="a|", modules="b"} and
     * {@code extensions="a", modules="|b"} were the same key. A collision here is a false HIT —
     * the quietest failure this method has, since it is served as a successful report. With a
     * length there is nothing to impersonate. (The digest is then truncated to 48 bits, so the
     * key is not injective in the cryptographic sense; the framing removes what a caller can hit
     * by accident, which is the threat model — a caller can always ask for another run directly,
     * so there is no boundary to attack.)
     *
     * <p>Package-private and static so a test can pin the PRODUCTION formula: this is the exact
     * method the run path calls, not a reconstruction of it. It takes the whole {@link RunRequest}
     * rather than its individual fields on purpose — a call site listing them could silently omit
     * one, and an omitted term fails as a SHARED run identity. The resolved trio is passed
     * separately because the request deliberately does not carry the resolved values.
     *
     * @param configName resolved launch configuration name
     * @param projectName the RESOLVED project name the run targets
     * @param applicationId the RESOLVED application id the run targets (may be empty)
     * @param req the request whose filter, freshness guarantee and conflict policy identify the run
     * @return the run key
     */
    static String buildRunKey(String configName, String projectName, String applicationId,
            RunRequest req)
    {
        return configName + ":" //$NON-NLS-1$
            + sha1(framed(projectName, applicationId, filterKeyPart(req.extensions),
                filterKeyPart(req.modules), filterKeyPart(req.tests), filterKeyPart(req.tags),
                req.externalChanges.wireValue(), portConflictKeyPart(req),
                preLaunchKeyPart(req)));
    }

    /**
     * Pre-resolution identity used only to close the admission window before a final run key can
     * be derived. It is never exposed to callers and never addresses a completed run. Timeout is
     * deliberately excluded because it controls only how long this call waits for the same job.
     */
    static String buildSubmissionKey(RunRequest req)
    {
        return (req.debug ? "debug:" : "run:") //$NON-NLS-1$ //$NON-NLS-2$
            + sha1(framed(req.configName, req.projectName, req.applicationId,
                filterKeyPart(req.extensions), filterKeyPart(req.modules),
                filterKeyPart(req.tests), filterKeyPart(req.tags),
                req.externalChanges.wireValue(), portConflictKeyPart(req),
                preLaunchKeyPart(req)));
    }

    /**
     * The port-conflict term of both keys: how this request answers EDT's standalone-server
     * port-conflict modal.
     *
     * <p>Keyed for the same reason {@code externalChanges} is: it is a decision the CALLER made
     * about what may happen to their stand, and the two answers are not interchangeable — one
     * refuses, the other lets EDT rewrite the server configuration. Attaching a caller who asked
     * for "reassign" to a run started under "cancel" would silently drop their choice and hand
     * back a report produced under a decision they did not make.
     *
     * <p>Null-tolerant: a request built without a policy reads as the default.
     */
    private static String portConflictKeyPart(RunRequest req)
    {
        return (req.portConflict == null
            ? StandaloneServerPortConflictPolicy.DEFAULT : req.portConflict).wireValue();
    }

    /**
     * The pre-launch auto-chain term of the run key: WHETHER the run refreshes what it executes,
     * and HOW MUCH of it.
     *
     * <p>{@code updateBeforeLaunch} and {@code updateScope} are ONE decision, so they are one
     * term. Writing them as two — a boolean plus a scope that empties itself when the boolean is
     * false — makes each of them redundant with the other: dropping either one leaves the key
     * still telling the two cases apart, so neither can be shown to be load-bearing and a
     * regression in either is invisible to a test. (Measured, not assumed: with both terms
     * present, deleting the boolean from the formula broke nothing.)
     *
     * <p>The scope is folded in only when the chain is on, because the parameter's own contract
     * says so — "Only applies when updateBeforeLaunch=true", see
     * {@link RunYaxunitTestsTool#UPDATE_SCOPE_DESCRIPTION} — and the implementation agrees: with the chain off no
     * preparation is scheduled at all, on either the RUN or the DEBUG path. Keying a scope that
     * applies to nothing would split requests the tool itself declares identical, and every such
     * call would re-run the whole suite instead of joining the run already in flight.
     */
    private static String preLaunchKeyPart(RunRequest req)
    {
        return req.updateBeforeLaunch
            ? "chain:" + LaunchUpdateScope.canonicalUpdateScope(req.updateScope) //$NON-NLS-1$
            : "no-chain"; //$NON-NLS-1$
    }

    /**
     * The key term for one filter family: empty when the family is absent, otherwise {@code "+"}
     * plus the family exactly as {@link YaxunitParameters#buildParamsJson} would write it.
     *
     * <p>Two requests get the same term precisely when the generated {@code xUnitParams.json}
     * carries the same filter for that family — no more and no less. That needs both halves:
     * {@link YaxunitParameters#splitToList} (trim, drop empty tokens) because {@code " smoke "} and {@code "smoke"}
     * generate the same array and must be one run, and the {@code "+"} presence marker because
     * {@code null} (family omitted) and {@code ","} (family written as an empty array) generate
     * DIFFERENT files.
     *
     * <p>The framework very likely treats those two files alike ({@link YaxunitParameters#buildParamsJson} explains
     * why an empty list is not a filter), so the marker probably costs one re-run for a caller who
     * passes a filter of nothing but separators. The identity deliberately stops at what this file
     * can prove — the bytes it writes — rather than at an assumption about the framework: being
     * wrong that way costs a re-run, being wrong the other way serves the wrong report. The
     * previous formula kept these two apart as well, so nothing is lost either.
     */
    private static String filterKeyPart(String value)
    {
        if (value == null || value.isEmpty())
        {
            return ""; //$NON-NLS-1$
        }
        return "+" + String.join(",", YaxunitParameters.splitToList(value)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * Length-frames the parts of a key so the concatenation is injective for arbitrary content.
     *
     * <p>Each part is written as {@code <length>:<value>} (netstring framing), so no value can
     * impersonate a separator: with a plain joiner, a part ENDING in that joiner and the next
     * part BEGINNING with it produce one key — and a key collision here is served as a
     * successful, wrong report. The framing is injective over the values it frames; {@code null}
     * is normalised to the empty string FIRST, deliberately, because every caller of this method
     * treats an absent value and an empty one as the same thing.
     */
    static String framed(String... parts)
    {
        StringBuilder sb = new StringBuilder();
        for (String part : parts)
        {
            String value = safe(part);
            sb.append(value.length()).append(':').append(value);
        }
        return sb.toString();
    }

    /**
     * Computes a short hex SHA-1 hash of the framed run-key identity (target, filter,
     * conflict policy and pre-launch chain) so the runKey stays bounded in length.
     *
     * <p>Six digest bytes: the key is therefore not injective, and {@link #buildRunKey}
     * explains why that is accepted.
     */
    private static String sha1(String input)
    {
        try
        {
            MessageDigest md = MessageDigest.getInstance("SHA-1"); //$NON-NLS-1$ // NOSONAR not a security use: a stable run and report-directory key
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 6 && i < digest.length; i++)
            {
                hex.append(String.format("%02x", digest[i])); //$NON-NLS-1$
            }
            return hex.toString();
        }
        catch (Exception e)
        {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static String safe(String s)
    {
        return s == null ? "" : s; //$NON-NLS-1$
    }
}
