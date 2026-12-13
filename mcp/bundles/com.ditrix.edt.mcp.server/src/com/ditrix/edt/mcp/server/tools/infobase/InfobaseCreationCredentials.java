/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.infobase;

import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_VERIFICATION;
import static com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.KEY_VERIFICATION_REASON;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.infobase.InfobaseCreation.Credentials;
import com.ditrix.edt.mcp.server.utils.BoundedJob;
import com.ditrix.edt.mcp.server.utils.InfobaseAccessSupport;
import com.e1c.g5.dt.applications.IApplication;

/** Runs a bounded credential store and reports the verification outcome. */
final class InfobaseCreationCredentials
{
    private InfobaseCreationCredentials()
    {
    }

    /**
     * Runs a credentials store and turns any exception into the message it is supposed to produce.
     *
     * <p>Both credential helpers promise that storing credentials never fails the creation or the
     * registration itself — the database is already there, and a rejected password must not undo it.
     * That promise cannot rest on the store never throwing: reading a stale application, or the
     * secure storage refusing, would otherwise turn a completed creation into an internal tool error.
     * Here it is structural (and logged, so a real failure stays visible).
     *
     * @param store the store call, returning its write and read-back result
     * @return the non-fatal note and any verification conclusion
     */
    static CredentialStoreReport storeSafely(
            InfobaseAccessSupport.BoundedStoreWork<InfobaseAccessSupport.StoreResult> store,
            Credentials credentials, boolean register)
    {
        return storeSafely(store, credentials, register,
            InfobaseAccessSupport.CREDENTIAL_STORE_TIMEOUT_MS);
    }

    /** Testable deadline form of the shared bounded credential store/read-back. */
    static CredentialStoreReport storeSafely(
            InfobaseAccessSupport.BoundedStoreWork<InfobaseAccessSupport.StoreResult> store,
            Credentials credentials, boolean register, long timeoutMs)
    {
        try
        {
            InfobaseAccessSupport.BoundedStoreResult<InfobaseAccessSupport.StoreResult> storeRun =
                InfobaseAccessSupport.runBoundedCredentialStore(
                    register ? "registered infobase" : "new infobase", timeoutMs, store); //$NON-NLS-1$ //$NON-NLS-2$
            BoundedJob.Result bounded = storeRun.boundedResult();
            if (storeRun.publishedResult() != null)
            {
                return credentialStoreReport(storeRun.publishedResult(), credentials, register);
            }
            if (BoundedJob.isInconclusive(bounded.getOutcome())
                || bounded.getOutcome() == BoundedJob.Outcome.TIMED_OUT_BEFORE_START)
            {
                String interruption = bounded.getOutcome() == BoundedJob.Outcome.INTERRUPTED
                    ? " was interrupted before it finished" //$NON-NLS-1$
                    : " did not finish within " + formatCredentialStoreDeadline(timeoutMs); //$NON-NLS-1$
                return new CredentialStoreReport(" The infobase WAS " //$NON-NLS-1$
                    + (register ? "registered" : "created") //$NON-NLS-1$ //$NON-NLS-2$
                    + ", but credential storage" + interruption //$NON-NLS-1$
                    + "; credential state is UNDETERMINED. Run set_infobase_credentials to " //$NON-NLS-1$
                    + "settle it.", null); //$NON-NLS-1$
            }
            if (bounded.getFailure() != null)
            {
                return failedCredentialStoreReport(bounded.getFailure());
            }
            return new CredentialStoreReport(
                " WARNING: connection credentials were NOT stored because the bounded store " //$NON-NLS-1$
                    + "operation never ran (" + bounded.getOutcome() + ").", null); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (Exception e)
        {
            return failedCredentialStoreReport(e);
        }
    }

    /** Reports a store failure by type only, so an exception can never echo credential text. */
    static CredentialStoreReport failedCredentialStoreReport(Throwable failure)
    {
        String failureType = failure == null ? "unknown failure" //$NON-NLS-1$
            : failure.getClass().getSimpleName();
        Log.error("create_infobase: storing the connection credentials failed (" //$NON-NLS-1$
            + failureType + ")", null); //$NON-NLS-1$
        return new CredentialStoreReport(
            " WARNING: connection credentials were NOT stored because the store operation failed " //$NON-NLS-1$
                + "(" + failureType + "). Run set_infobase_credentials to retry.", null); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Human-readable form used only in the non-secret timeout note. */
    static String formatCredentialStoreDeadline(long timeoutMs)
    {
        return timeoutMs % 1000L == 0L
            ? (timeoutMs / 1000L) + " seconds" : timeoutMs + "ms"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Message plus the structured conclusion of an optional credential store/read-back. */
    static final class CredentialStoreReport
    {
        final String note;
        final InfobaseAccessSupport.StoreResult storeResult;

        CredentialStoreReport(String note, InfobaseAccessSupport.StoreResult storeResult)
        {
            this.note = note;
            this.storeResult = storeResult;
        }
    }

    /**
     * Converts the shared three-state store result into create_infobase's non-fatal note and
     * structured verification fields. Package-visible so all three states are unit-testable without
     * secure storage.
     */
    static CredentialStoreReport credentialStoreReport(InfobaseAccessSupport.StoreResult result,
            Credentials credentials, boolean register)
    {
        if (result.error() != null)
        {
            return new CredentialStoreReport(
                " WARNING: connection credentials were NOT stored: " + result.error(), result); //$NON-NLS-1$
        }
        if (InfobaseAccessSupport.StoreResult.Verification.MISMATCHED == result.verification())
        {
            // Preserve the existing create contract: a mismatch is a warning and does not undo the
            // database creation/registration that already committed.
            return new CredentialStoreReport(
                " WARNING: connection credentials were NOT stored: " //$NON-NLS-1$
                    + result.verificationReason(), result);
        }

        String user = credentials.user == null ? "" : credentials.user; //$NON-NLS-1$
        // mode='create' makes a brand-new EMPTY infobase with NO users, so credentials for a named
        // user authenticate only once a MATCHING user is added (via the configurator / БСЛ
        // ПользователиИнформационнойБазы). Surface that so the caller is not surprised when a later
        // update prompts for credentials (which the MCP server now auto-cancels).
        String userNote = register
            ? "" //$NON-NLS-1$
            : " NOTE: a newly created infobase has no users yet — these credentials authenticate " //$NON-NLS-1$
                + "only after a matching infobase user is added."; //$NON-NLS-1$
        if (InfobaseAccessSupport.StoreResult.Verification.NOT_VERIFIABLE == result.verification())
        {
            return new CredentialStoreReport(
                " EDT accepted the connection-credentials update for user '" + user //$NON-NLS-1$
                    + "', but read-back could not verify a stored entry: " //$NON-NLS-1$
                    + result.verificationReason()
                    + " Change the settings later with set_infobase_credentials." + userNote, //$NON-NLS-1$
                result);
        }
        return new CredentialStoreReport(" Stored connection credentials for user '" + user //$NON-NLS-1$
            + "' (change them later with set_infobase_credentials)." + userNote, result); //$NON-NLS-1$
    }

    /** Adds credential verification only when a credential store reached read-back. */
    static void putCredentialVerification(ToolResult result,
            CredentialStoreReport credentialStore)
    {
        if (credentialStore == null || credentialStore.storeResult == null
            || credentialStore.storeResult.verification() == null)
        {
            return;
        }
        result.put(KEY_VERIFICATION, credentialStore.storeResult.verificationName())
            .put(KEY_VERIFICATION_REASON, credentialStore.storeResult.verificationReason());
    }

    /**
     * Stores infobase connection credentials against the READ-BACK wst-server application (issue
     * #275) when the caller supplied any of {@code user}/{@code password}/{@code access}, returning
     * a report to append to the result — a success note, a non-fatal WARNING when the store
     * failed (or the read-back produced no application to store them against), or
     * {@code null} when no credentials were requested. Credential storage never fails the
     * standalone-server registration itself (the server itself is already registered). Mirrors
     * {@link #storeCredentialsIfRequested(InfobaseReference, Credentials, boolean)}, the plain
     * file-infobase equivalent.
     *
     * @param application the read-back wst-server application ({@code null} when the read-back
     *            produced none — measured absent, unreadable or interrupted)
     * @param credentials the requested connection credentials (any field may be {@code null}/empty)
     * @return the note and verification, or {@code null} when no credentials were requested
     */
    static CredentialStoreReport storeStandaloneCredentialsIfRequested(IApplication application,
            Credentials credentials)
    {
        if (!credentials.any())
        {
            return null;
        }
        if (application == null)
        {
            // Why it was not available (measured absent, unreadable, interrupted) is the read-back's
            // story, told by the message this note is appended to — do not restate it as a fact here.
            return new CredentialStoreReport(
                " WARNING: connection credentials were NOT stored: the new standalone-server " //$NON-NLS-1$
                    + "application was not available from the read-back - check get_applications and " //$NON-NLS-1$
                    + "store them with set_infobase_credentials.", null); //$NON-NLS-1$
        }
        return storeSafely((publish, writeCommitted, writeAllowed) -> publish.accept(
            InfobaseAccessSupport.storeCredentials(application,
                credentials.user, credentials.password,
                InfobaseAccessSupport.parseAccess(credentials.access), writeCommitted,
                writeAllowed)),
            credentials, true);
    }
}
