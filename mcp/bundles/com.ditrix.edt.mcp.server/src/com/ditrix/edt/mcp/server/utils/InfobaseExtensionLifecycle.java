/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.ipc.EndpointRegistry;
import com.ditrix.edt.mcp.server.ipc.PrivatePaths;
import com.ditrix.edt.mcp.server.protocol.GsonProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Runtime lifecycle policy, independent of the Designer transport. */
public final class InfobaseExtensionLifecycle
{
    private static final String UNINSTALL = "uninstall"; //$NON-NLS-1$
    private static final String INSTALL = "install"; //$NON-NLS-1$
    private static final String VERIFICATION_REASON = "verificationReason"; //$NON-NLS-1$

    public record Request(String action, String extensionName, Path cfePath, Boolean safeMode,
        Boolean protectionFromDangerousActions, String expectedVersion, boolean confirm, String expectedHash)
    {
    }

    public record Target(String projectName, String applicationId)
    {
    }

    /**
     * {@code version} is null when the Designer agent did not report it (#916); it is never guessed. The
     * wire omits null fields, so such a record says {@code versionReported:false} instead of a version.
     */
    public record Extension(String name, String version, boolean active, boolean safeMode,
        boolean protectionFromDangerousActions, String hash)
    {
        public Map<String, Object> details()
        {
            Map<String, Object> details = new java.util.LinkedHashMap<>();
            details.put("name", name);
            if (version != null)
            {
                details.put("version", version);
            }
            else
            {
                details.put("versionReported", false);
            }
            details.put("active", active);
            details.put("safeMode", safeMode);
            details.put("protectionFromDangerousActions", protectionFromDangerousActions);
            details.put("hash", hash);
            return details;
        }
    }

    public interface Backend
    {
        List<Extension> read() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
        void load(Path file, String name) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
        void update(String name) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
        void flags(String name, boolean safe, boolean protectedActions, Boolean active) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
        void delete(String name) throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    @FunctionalInterface
    public interface WriteGuard
    {
        void check() throws Exception; // NOSONAR test seam over platform calls that throw unrelated checked exceptions
    }

    @FunctionalInterface
    interface StagingParent
    {
        Path directory() throws java.io.IOException;
    }

    static final String VERSION_UNREPORTED = "The infobase's Designer agent did not report extension versions "
        + "(the standalone server's agent puts the active flag in place of the version), so expectedVersion was not read back.";

    /*
     * Each scope names exactly the checks of the branch that publishes it. Install and update check presence,
     * the requested runtime flags and the other extensions; only an update has an active state to preserve
     * and a version transition to observe. Uninstall checks prior presence, resulting absence and the other
     * extensions, and accepts no expectedVersion or runtime flags.
     */

    /** Install/update with readable versions. */
    static final String SCOPE = "Presence, runtime flags, other extensions, the preserved active state on update "
        + "and expectedVersion when supplied; an update additionally requires an observed transition to "
        + "expectedVersion; not binary file identity.";

    /** Install/update whose version after the write was not reported. */
    static final String SCOPE_WITHOUT_VERSION = "Presence, runtime flags, other extensions and the preserved active "
        + "state on update; the Designer agent did not report the extension version, so no version check "
        + "(expectedVersion or an update transition) was possible; not binary file identity.";

    static final String TRANSITION_UNREPORTED = "The Designer agent did not report the extension version before the "
        + "update, so the transition to expectedVersion was not observed; the version after the update was read back.";

    /** Update whose previous version was not reported: expectedVersion was read back, the transition was not observed. */
    static final String SCOPE_WITHOUT_TRANSITION = "Presence, runtime flags, preserved active state, other extensions and "
        + "expectedVersion when supplied; the Designer agent did not report the previous version, so no update "
        + "transition could be observed; not binary file identity.";

    /** Update that changed runtime flags, confirmed by read-back, with no version evidence (#1051). */
    static final String SCOPE_FLAGS_ONLY = "Presence, the changed runtime flags (read back), preserved active state "
        + "and other extensions; the extension content (.cfe) and its version were NOT verified because no new "
        + "version transition was observed; not binary file identity.";

    static final String FLAGS_ONLY_REASON = "The requested runtime flags were confirmed by read-back, but the update "
        + "has no version transition to prove that the .cfe content was applied; check the content separately if it matters.";

    /** Flags-only success where the version changed but the caller claimed no expectedVersion. */
    static final String SCOPE_FLAGS_ONLY_OBSERVED = "Presence, the changed runtime flags (read back), preserved active "
        + "state and other extensions; a version transition was observed but not validated because no expectedVersion "
        + "was supplied, so the extension content (.cfe) was NOT verified; not binary file identity.";

    static final String FLAGS_ONLY_REASON_OBSERVED = "The requested runtime flags were confirmed by read-back and the "
        + "version changed from %s to %s, but no expectedVersion was supplied, so the observed transition was not "
        + "validated and does not prove that the .cfe content was applied; check the content separately if it matters.";

    static final String HASH_CHANGED_NOTE = "The inventory content hash differs from before the update, which suggests "
        + "the content may have changed, but the hash is not binary identity and the verdict is unchanged.";

    /** Every uninstall, whatever the agent reported about versions. */
    static final String SCOPE_UNINSTALL = "Prior presence, resulting absence and unchanged other extensions; "
        + "not binary file identity.";

    private InfobaseExtensionLifecycle()
    {
    }

    /** Refuses unsupported combinations before resolving any application or starting a session. */
    public static String validate(Request request)
    {
        if (!List.of("list", INSTALL, "update", UNINSTALL).contains(request.action()))
        {
            return "Invalid action '" + request.action() + "'. Allowed values: list, install, update, uninstall.";
        }
        boolean list = "list".equals(request.action());
        boolean file = INSTALL.equals(request.action()) || "update".equals(request.action());
        String refusal = nameRefusal(request, list);
        if (refusal != null)
        {
            return refusal;
        }
        refusal = fileParameterRefusal(request, list, file);
        if (refusal != null)
        {
            return refusal;
        }
        if (file)
        {
            refusal = cfeFileRefusal(request.cfePath());
            if (refusal != null)
            {
                return refusal;
            }
        }
        if (request.confirm() && (request.expectedHash() == null || request.expectedHash().isBlank()))
        {
            return "expectedHash is required with confirm=true. Request a fresh preview without confirm and pass its contentHash.";
        }
        if (!request.confirm() && request.expectedHash() != null)
        {
            return "expectedHash is accepted only with confirm=true; omit it to request a fresh preview.";
        }
        return null;
    }

    /** Refuses write parameters on a list, and a missing or malformed extension name. */
    private static String nameRefusal(Request request, boolean list)
    {
        if (list && (request.extensionName() != null || request.cfePath() != null || request.confirm()
            || request.safeMode() != null || request.protectionFromDangerousActions() != null
            || request.expectedVersion() != null || request.expectedHash() != null))
        {
            return "action=list accepts only projectName, applicationId and timeoutSeconds; remove write parameters.";
        }
        if (!list && (request.extensionName() == null || request.extensionName().isBlank()))
        {
            return "extensionName is required for " + request.action()
                + "; pass the exact programmatic extension name, never a file-name guess.";
        }
        if (request.extensionName() != null && !request.extensionName().matches("[\\p{L}_][\\p{L}\\p{N}_]*"))
        {
            return "Invalid extensionName '" + request.extensionName() + "'; pass a single programmatic identifier.";
        }
        return null;
    }

    /** Refuses an install or update without a .cfe, and an uninstall with file or runtime-flag parameters. */
    private static String fileParameterRefusal(Request request, boolean list, boolean file)
    {
        if (file && request.cfePath() == null)
        {
            String missingFile = "cfePath is required for " + request.action() //$NON-NLS-1$
                + "; pass the '<root>/<path>' of a readable .cfe file."; //$NON-NLS-1$
            return INSTALL.equals(request.action()) ? missingFile
                + " To create an empty extension without a .cfe, use create_project with projectKind='extension', " //$NON-NLS-1$
                + "name and baseProjectName, then preview update_database on the base project's application " //$NON-NLS-1$
                + "(get_applications). Apply with confirm=true only when authorized: the update affects the base " //$NON-NLS-1$
                + "configuration and its dependent extensions. See get_tool_guide('create_project')." : missingFile; //$NON-NLS-1$
        }
        if (!file && !list && (request.cfePath() != null || request.safeMode() != null
            || request.protectionFromDangerousActions() != null || request.expectedVersion() != null))
        {
            return "action=uninstall accepts no cfePath, expectedVersion or runtime flags; remove those parameters.";
        }
        return null;
    }

    /** Refuses a .cfe path that is not an absolute, existing, readable, non-empty .cfe file. */
    private static String cfeFileRefusal(Path path)
    {
        if (!path.isAbsolute() || path.getFileName() == null
            || !path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".cfe")
            || !Files.isRegularFile(path) || !Files.isReadable(path))
        {
            return "Invalid cfePath '" + path + "'; pass the '<root>/<path>' of an existing readable .cfe file.";
        }
        try
        {
            if (Files.size(path) == 0)
            {
                return "cfePath '" + path + "' is empty; export a valid .cfe file first.";
            }
        }
        catch (java.io.IOException e)
        {
            return "Cannot read cfePath '" + path + "'; check the file permissions and retry.";
        }
        return null;
    }

    /** The inventory last read from each application, from which a confirmed write is described before it starts. */
    public static final class Inventories
    {
        private final Map<Target, List<Extension>> lastRead = new ConcurrentHashMap<>();

        private void remember(Target target, List<Extension> states)
        {
            lastRead.put(target, states);
        }

        /** A write spends the inventory: whatever it leaves behind needs a fresh preview. */
        private void forget(Target target)
        {
            lastRead.remove(target);
        }

        private List<Extension> of(Target target)
        {
            return lastRead.get(target);
        }
    }

    /**
     * Obtains consent for a confirmed write without opening the infobase. The approved facts are those of the preview
     * that {@code expectedHash} names: the last inventory read, the parameters and the .cfe bytes must still produce
     * that hash. {@link #execute} recomputes it from the live inventory, so a write that differs from what was
     * approved never starts.
     *
     * @param consent asks the user and answers the refusal text, or {@code null} when allowed
     * @return the refusal, or {@code null} when the write is approved
     */
    public static ToolResult approve(Request request, Target target, Inventories inventories,
        Function<ConsentPreview, String> consent) throws IOException, NoSuchAlgorithmException
    {
        List<Extension> before = inventories.of(target);
        if (before == null)
        {
            return ToolResult.error("expectedHash names no current extension preview of this application: none was " //$NON-NLS-1$
                + "taken since EDT started or since the last write; nothing was changed. " //$NON-NLS-1$
                + "Request a fresh preview without confirm and retry with its contentHash."); //$NON-NLS-1$
        }
        Extension previous = find(before, request.extensionName());
        boolean install = INSTALL.equals(request.action());
        boolean uninstall = UNINSTALL.equals(request.action());
        if (presenceRefusal(request, previous, install) != null)
        {
            // Such a request never got a preview, so its hash belongs to another one.
            return stalePreview();
        }
        Write write = Write.of(request, previous, install, uninstall);
        String artifactHash = artifactHash(uninstall ? null : request.cfePath());
        if (!ContentHash.matches(previewContent(request, target, before, write.safe(), write.protection(),
            artifactHash), request.expectedHash()))
        {
            return stalePreview();
        }
        String refused = consent.apply(consentPreview(write));
        return refused == null ? null : ToolResult.error(refused);
    }

    /** Runs a list, a preview or a write that {@link #approve} approved. */
    public static ToolResult execute(Request request, Target target, Backend backend, Inventories inventories,
        WriteGuard guard, Runnable mutationEntered) throws Exception
    {
        return execute(request, target, backend, inventories, guard, mutationEntered, EndpointRegistry::userDirectory);
    }

    static ToolResult execute(Request request, Target target, Backend backend, Inventories inventories,
        WriteGuard guard, Runnable mutationEntered, StagingParent stagingParent) throws Exception
    {
        List<Extension> before = checked(backend.read());
        inventories.remember(target, before);
        if ("list".equals(request.action()))
        {
            return ToolResult.success().put("extensions", before.stream().map(Extension::details).toList())
                .put("count", before.size());
        }
        Extension previous = find(before, request.extensionName());
        boolean install = INSTALL.equals(request.action());
        boolean uninstall = UNINSTALL.equals(request.action());
        ToolResult presence = presenceRefusal(request, previous, install);
        if (presence != null)
        {
            return presence;
        }
        Write write = Write.of(request, previous, install, uninstall);
        Path stagedDirectory = null;
        Path staged = null;
        try
        {
            if (!uninstall)
            {
                stagedDirectory = PrivatePaths.temporaryDirectory(stagingParent.directory(), "edt-mcp-extension-");
                staged = Files.createTempFile(stagedDirectory, "extension-", ".cfe");
                stageCfe(request.cfePath(), staged);
            }
            String artifactHash = artifactHash(staged);
            String current = previewContent(request, target, before, write.safe(), write.protection(), artifactHash);
            ToolResult unconfirmed = unconfirmedResult(write, current);
            if (unconfirmed != null)
            {
                return unconfirmed;
            }
            guard.check();
            // Admission checks can wait; recheck immediately before mutation.
            if (!before.equals(checked(backend.read())))
            {
                return ToolResult.error("Installed extensions changed while awaiting admission checks; request a fresh preview before retrying.");
            }
            if (staged != null && !artifactHash.equals(sha256(staged)))
            {
                return ToolResult.error("Staged .cfe bytes changed while awaiting admission checks; nothing was changed. "
                    + "Request a fresh preview before retrying.");
            }
            // A local writer can still change bytes between this check and Designer opening the file.
            inventories.forget(target);
            return applyAndReadBack(write, backend, guard, mutationEntered, staged, before);
        }
        finally
        {
            deleteStaged(staged, stagedDirectory);
        }
    }

    /**
     * The request resolved against the installed state: the extension it replaces or removes (null for an
     * install) and the runtime flags it writes.
     */
    private record Write(Request request, Extension previous, boolean safe, boolean protection, boolean install,
        boolean uninstall)
    {
        /** Requested flags win; otherwise an install turns them on and an update keeps the installed ones. */
        static Write of(Request request, Extension previous, boolean install, boolean uninstall)
        {
            boolean safe = request.safeMode() != null ? request.safeMode() : install || previous.safeMode();
            boolean protection = request.protectionFromDangerousActions() != null
                ? request.protectionFromDangerousActions() : install || previous.protectionFromDangerousActions();
            return new Write(request, previous, safe, protection, install, uninstall);
        }
    }

    /** Refuses an install of an installed extension and any other action on a missing one, else {@code null}. */
    private static ToolResult presenceRefusal(Request request, Extension previous, boolean install)
    {
        if (install && previous != null)
        {
            return ToolResult.error("Extension '" + request.extensionName()
                + "' already exists; use action=update to replace it.");
        }
        if (!install && previous == null)
        {
            return ToolResult.error("Extension '" + request.extensionName()
                + "' is not installed; call action=list and use its exact name, or action=install.");
        }
        return null;
    }

    /** The content hash of the .cfe, {@code null} when the action has none. */
    private static String artifactHash(Path cfe) throws IOException, NoSuchAlgorithmException
    {
        return cfe == null ? null : sha256(cfe);
    }

    private static ToolResult stalePreview()
    {
        return ToolResult.error("expectedHash does not match the current extension preview. "
            + "The target, parameters, installed extensions or .cfe bytes changed; nothing was changed. "
            + "Request a fresh preview without confirm and retry with its up-to-date contentHash.");
    }

    /** The preview without confirm, the refusal of a stale expectedHash, or {@code null} to go on. */
    private static ToolResult unconfirmedResult(Write write, String current)
    {
        Request request = write.request();
        Extension previous = write.previous();
        boolean uninstall = write.uninstall();
        if (!request.confirm())
        {
            return ToolResult.success().put("requiresConfirmation", true).put("action", request.action())
                .put("extensionName", request.extensionName()).put("stateBefore", previous == null ? null : previous.details())
                .put("requestedSafeMode", uninstall ? null : write.safe())
                .put("requestedProtectionFromDangerousActions", uninstall ? null : write.protection())
                .put("contentHash", ContentHash.of(current))
                .put("message", "Preview only. Back up the infobase, then repeat with confirm=true and expectedHash=contentHash. "
                    + (uninstall ? "Uninstall can permanently delete extension data." : "Loading and restructuring can change infobase data."));
        }
        // Staleness check for an honest agent, not an authentication token.
        if (!ContentHash.matches(current, request.expectedHash()))
        {
            return stalePreview();
        }
        return null;
    }

    /** What the user is asked to approve. */
    private static ConsentPreview consentPreview(Write write)
    {
        Request request = write.request();
        Extension previous = write.previous();
        return new ConsentPreview("Modify infobase extension",
            request.action() + "; extension data can be changed or permanently deleted."
                + (write.uninstall() ? "" : " safeMode=" + write.safe() + ", protectionFromDangerousActions=" + write.protection()
                    + ", expectedVersion=" + request.expectedVersion() + ", source=" + request.cfePath())
                + (previous == null ? "" : ", installedVersion=" + previous.version() + ", active=" + previous.active()),
            1, List.of(request.extensionName()));
    }

    /**
     * Enters the mutation, runs the Designer write, then reports what the read-back proves; a failure of the
     * write or its read-back is reported, never thrown.
     */
    private static ToolResult applyAndReadBack(Write write, Backend backend, WriteGuard guard, Runnable mutationEntered,
        Path staged, List<Extension> before)
    {
        mutationEntered.run();
        Request request = write.request();
        Extension previous = write.previous();
        try
        {
            if (write.uninstall())
            {
                backend.delete(request.extensionName());
            }
            else
            {
                backend.load(staged, request.extensionName());
                guard.check();
                backend.flags(request.extensionName(), write.safe(), write.protection(), previous == null ? null : previous.active());
                guard.check();
                backend.update(request.extensionName());
            }
            List<Extension> after = checked(backend.read());
            return new ReadBack(write, before, after).result();
        }
        catch (Exception failure)
        {
            return failedWrite(request, backend, failure);
        }
    }

    /** The error of a failed Designer write, with the inventory observed after it when it can be read. */
    private static ToolResult failedWrite(Request request, Backend backend, Exception failure)
    {
        ToolResult failed = ToolResult.error("Designer extension operation failed: " //$NON-NLS-1$
            + PlatformFailures.describeWithRootCause(failure)
            + ". Inspect action=list and the EDT Error Log before retrying.") //$NON-NLS-1$
            .put("verification", "notVerified");
        try
        {
            Extension observed = find(checked(backend.read()), request.extensionName());
            failed.put("extensionInstalled", observed != null)
                .put("actualState", observed == null ? null : observed.details());
        }
        catch (Exception readFailure)
        {
            failed.put(VERIFICATION_REASON, "Post-failure inventory could not be read: "
                + PlatformFailures.describeWithRootCause(readFailure));
        }
        return failed;
    }

    /** Removes the staged .cfe and its directory, logging what could not be removed. */
    private static void deleteStaged(Path staged, Path stagedDirectory)
    {
        if (staged != null)
        {
            try
            {
                Files.deleteIfExists(staged);
            }
            catch (java.io.IOException e)
            {
                Log.warning("Could not remove staged .cfe file: " + staged);
            }
        }
        if (stagedDirectory != null)
        {
            try { Files.deleteIfExists(stagedDirectory); }
            catch (java.io.IOException e)
            {
                Log.warning("Could not remove staged .cfe directory: " + stagedDirectory);
            }
        }
    }

    /** The inventory read back after a completed write and what it proves about the request. */
    private static final class ReadBack
    {
        private final Write write;
        private final Extension actual;
        private final boolean afterUnknown;
        private final boolean beforeUnknown;
        private final boolean matches;
        private final boolean othersUnchanged;
        private final boolean versionUnreported;
        private final boolean transitionUnreported;
        private final boolean verified;
        private final boolean flagsOnly;
        private final boolean hashChanged;
        private final boolean observedTransition;

        ReadBack(Write write, List<Extension> before, List<Extension> after)
        {
            Request request = write.request();
            Extension previous = write.previous();
            boolean install = write.install();
            boolean uninstall = write.uninstall();
            this.write = write;
            actual = find(after, request.extensionName());
            // The version after the write is unknown: it neither matches nor contradicts expectedVersion.
            afterUnknown = !uninstall && actual != null && actual.version() == null;
            // The version before the write is unknown: an update's transition cannot be observed.
            beforeUnknown = !install && previous != null && previous.version() == null;
            matches = readBackMatches(write, actual, afterUnknown);
            othersUnchanged = before.stream().filter(e -> !e.name().equals(request.extensionName())).toList()
                .equals(after.stream().filter(e -> !e.name().equals(request.extensionName())).toList());
            versionUnreported = afterUnknown && request.expectedVersion() != null;
            transitionUnreported = !install && !uninstall && beforeUnknown && request.expectedVersion() != null;
            boolean updateEvidence = hasUpdateEvidence(write);
            verified = matches && othersUnchanged && updateEvidence && !versionUnreported;
            // Update that changed a runtime flag: the read-back of the new flag values is the only evidence (#1051).
            boolean flagsChanged = flagsChanged(write);
            // Flag-only evidence is allowed only when the caller claims no new version.
            boolean noVersionClaim = request.expectedVersion() == null
                || request.expectedVersion().equals(previous == null ? null : previous.version());
            flagsOnly = !verified && matches && othersUnchanged && flagsChanged && noVersionClaim;
            hashChanged = flagsOnly && actual != null && previous.hash() != null && actual.hash() != null
                && !previous.hash().equals(actual.hash());
            // A version change that the caller did not claim via expectedVersion: observed, but not validated.
            observedTransition = flagsOnly && actual != null && previous.version() != null
                && actual.version() != null && !previous.version().equals(actual.version());
        }

        /** Whether the extension's presence, runtime flags, active state and version read back as requested. */
        private static boolean readBackMatches(Write write, Extension actual, boolean afterUnknown)
        {
            Request request = write.request();
            Extension previous = write.previous();
            return write.uninstall() ? actual == null : actual != null && actual.safeMode() == write.safe()
                && actual.protectionFromDangerousActions() == write.protection()
                && (previous == null || previous.active() == actual.active())
                && (request.expectedVersion() == null || afterUnknown
                    || request.expectedVersion().equals(actual.version()));
        }

        /** An install or uninstall proves itself; an update needs an expectedVersion other than the installed one. */
        private static boolean hasUpdateEvidence(Write write)
        {
            Request request = write.request();
            return write.install() || write.uninstall() || request.expectedVersion() != null
                && write.previous().version() != null && !request.expectedVersion().equals(write.previous().version());
        }

        /** Whether an update requests runtime flags other than the installed ones. */
        private static boolean flagsChanged(Write write)
        {
            Extension previous = write.previous();
            return !write.install() && !write.uninstall() && previous != null
                && (previous.safeMode() != write.safe() || previous.protectionFromDangerousActions() != write.protection());
        }

        /** Names the predicates that actually failed, so the text never blames a flag that read back as requested. */
        private String mismatchDetail()
        {
            List<String> parts = new java.util.ArrayList<>();
            if (write.uninstall())
            {
                if (actual != null)
                {
                    parts.add("the extension is still present");
                }
            }
            else if (actual == null)
            {
                parts.add("the extension is absent after the operation");
            }
            else
            {
                addPresentMismatches(parts);
            }
            if (!othersUnchanged)
            {
                parts.add("other extensions changed");
            }
            return parts.isEmpty() ? "" : " (" + String.join("; ", parts) + ")";
        }

        /** The failed predicates of an extension that is present after an install or update. */
        private void addPresentMismatches(List<String> parts)
        {
            Request request = write.request();
            Extension previous = write.previous();
            boolean safe = write.safe();
            boolean protection = write.protection();
            if (actual.safeMode() != safe)
            {
                parts.add("requested safeMode=" + safe + "; read back safeMode=" + actual.safeMode());
            }
            if (actual.protectionFromDangerousActions() != protection)
            {
                parts.add("requested protectionFromDangerousActions=" + protection
                    + "; read back protectionFromDangerousActions=" + actual.protectionFromDangerousActions());
            }
            if (previous != null && previous.active() != actual.active())
            {
                parts.add("the active state changed from " + previous.active() + " to " + actual.active());
            }
            if (request.expectedVersion() != null && !afterUnknown && !request.expectedVersion().equals(actual.version()))
            {
                parts.add("requested expectedVersion=" + request.expectedVersion() + "; read back version="
                    + actual.version());
            }
        }

        /** The result of the completed write. */
        ToolResult result()
        {
            Extension previous = write.previous();
            String flagsOnlyReason = observedTransition
                ? FLAGS_ONLY_REASON_OBSERVED.formatted(previous.version(), actual.version()) : FLAGS_ONLY_REASON;
            ToolResult result;
            if (flagsOnly)
            {
                result = ToolResult.success().put(VERIFICATION_REASON,
                    hashChanged ? flagsOnlyReason + " " + HASH_CHANGED_NOTE : flagsOnlyReason); //$NON-NLS-1$
            }
            else if (verified)
            {
                result = ToolResult.success();
            }
            else if (matches && othersUnchanged)
            {
                result = unprovenUpdate(versionUnreported, transitionUnreported);
            }
            else
            {
                result = ToolResult.error("The Designer operation returned, but extension read-back mismatched the request" //$NON-NLS-1$
                    + mismatchDetail()
                    + ". Inspect action=list and the EDT Error Log before retrying."); //$NON-NLS-1$
            }
            return result.put("verification", verificationOf(verified, flagsOnly, matches && othersUnchanged)) //$NON-NLS-1$
                .put("extensionInstalled", actual != null).put("actualState", actual == null ? null : actual.details()) //$NON-NLS-1$ //$NON-NLS-2$
                .put("stateBefore", previous == null ? null : previous.details()) //$NON-NLS-1$
                .put("verificationScope", //$NON-NLS-1$
                    verificationScopeOf(write.uninstall(), flagsOnly, observedTransition, afterUnknown, beforeUnknown));
        }

        /** The error for a read-back that matched the request but could not prove that the update happened. */
        private static ToolResult unprovenUpdate(boolean versionUnreported, boolean transitionUnreported)
        {
            if (versionUnreported)
            {
                return ToolResult.error("The Designer operation returned, " //$NON-NLS-1$
                    + "but expectedVersion cannot be checked: the infobase's Designer agent did not report extension " //$NON-NLS-1$
                    + "versions (versionReported:false). Check the version in the infobase " //$NON-NLS-1$
                    + "before relying on this operation.") //$NON-NLS-1$
                    .put(VERIFICATION_REASON, VERSION_UNREPORTED);
            }
            if (transitionUnreported)
            {
                return ToolResult.error("The Designer operation returned " //$NON-NLS-1$
                    + "and the extension reports expectedVersion, but the update cannot be verified: the version before the " //$NON-NLS-1$
                    + "update was not reported (versionReported:false), so the transition to expectedVersion was not observed. " //$NON-NLS-1$
                    + "Check the infobase before relying on this operation.") //$NON-NLS-1$
                    .put(VERIFICATION_REASON, TRANSITION_UNREPORTED);
            }
            return ToolResult.error("The Designer operation returned, but the update cannot be verified " //$NON-NLS-1$
                + "without an expectedVersion different from the installed version. " //$NON-NLS-1$
                + "Inspect action=list before retrying."); //$NON-NLS-1$
        }

        /** The {@code verification} value of a completed write. */
        private static String verificationOf(boolean verified, boolean flagsOnly, boolean consistent)
        {
            if (verified)
            {
                return "verified"; //$NON-NLS-1$
            }
            if (flagsOnly)
            {
                return "verifiedFlagsOnly"; //$NON-NLS-1$
            }
            return consistent ? "notVerified" : "mismatched"; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The {@code verificationScope} of a completed write: what its read-back could prove. */
        private static String verificationScopeOf(boolean uninstall, boolean flagsOnly, boolean observedTransition,
            boolean afterUnknown, boolean beforeUnknown)
        {
            if (uninstall)
            {
                return SCOPE_UNINSTALL;
            }
            if (flagsOnly)
            {
                return observedTransition ? SCOPE_FLAGS_ONLY_OBSERVED : SCOPE_FLAGS_ONLY;
            }
            if (afterUnknown)
            {
                return SCOPE_WITHOUT_VERSION;
            }
            return beforeUnknown ? SCOPE_WITHOUT_TRANSITION : SCOPE;
        }
    }

    static void stageCfe(Path source, Path staged) throws java.io.IOException
    {
        // Preserve the temporary file's identity and permissions instead of replacing it.
        try (var output = Files.newOutputStream(staged, java.nio.file.StandardOpenOption.WRITE,
            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING))
        {
            Files.copy(source, output);
        }
    }

    private static String sha256(Path file) throws IOException, NoSuchAlgorithmException
    {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file))
        {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1)
            {
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String previewContent(Request request, Target target, List<Extension> before,
        boolean safe, boolean protection, String artifactHash)
    {
        Map<String, Object> inputs = new TreeMap<>();
        inputs.put("projectName", target.projectName());
        inputs.put("applicationId", target.applicationId());
        inputs.put("action", request.action());
        inputs.put("extensionName", request.extensionName());
        inputs.put("cfePath", request.cfePath() == null ? null : request.cfePath().toAbsolutePath().normalize().toString());
        inputs.put("safeMode", safe);
        inputs.put("protectionFromDangerousActions", protection);
        inputs.put("expectedVersion", request.expectedVersion());
        inputs.put("artifactHash", artifactHash);
        inputs.put("inventory", before.stream().map(e -> new TreeMap<>(e.details())).toList());
        return GsonProvider.toJson(inputs);
    }

    private static Extension find(List<Extension> states, String name)
    {
        return states.stream().filter(state -> state.name().equals(name)).findFirst().orElse(null);
    }

    private static List<Extension> checked(List<Extension> states)
    {
        if (states == null || states.stream().anyMatch(e -> e == null || e.name() == null || e.name().isBlank()
            || e.hash() == null)
            || states.stream().map(Extension::name).distinct().count() != states.size())
        {
            throw new IllegalStateException("Designer returned an unreadable extension inventory; inspect the EDT Error Log and retry action=list.");
        }
        return states.stream().sorted(java.util.Comparator.comparing(Extension::name)).toList();
    }
}
