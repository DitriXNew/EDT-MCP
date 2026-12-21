/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;

import com.e1c.g5.dt.applications.ApplicationException;
import com.e1c.g5.dt.applications.IApplication;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Owns one project-global default write so failed creation can compensate before dissociation. */
public final class ApplicationDefaultChange
{
    private final IApplicationManager manager;
    private final IProject project;
    private final Supplier<String> rawId;
    private String previousId;
    private boolean captured;
    private String ownedId;

    private ApplicationDefaultChange(IApplicationManager manager, IProject project, Supplier<String> rawId)
    {
        this.manager = manager;
        this.project = project;
        this.rawId = rawId;
    }

    public static ApplicationDefaultChange capture(IApplicationManager manager, IProject project)
    {
        return capture(manager, project, () -> ApplicationSupport.getStoredDefaultApplicationId(project));
    }

    public static ApplicationDefaultChange capture(IApplicationManager manager, IProject project,
            Supplier<String> rawId)
    {
        var change = new ApplicationDefaultChange(manager, project, rawId);
        try
        {
            change.previousId = rawId.get();
            if (change.previousId == null)
            {
                change.captured = true;
            }
            else
            {
                var lookup = ApplicationSupport.getApplicationBounded(manager, project,
                    change.previousId, ApplicationSupport.LOOKUP_TIMEOUT_MS);
                var value = lookup.concluded() ? lookup.valueOrRethrow() : null;
                if (value != null && value.isPresent())
                {
                    change.captured = change.previousId.equals(value.get().getId());
                }
            }
        }
        catch (Exception unavailable)
        {
            // Optional setDefault must not replace a value that cannot be restored.
            change.captured = false;
        }
        return change;
    }

    /** Serializes MCP default writes with registration/credential mutations, never an SDK monitor. */
    public static void write(IApplicationManager manager, IProject project, IApplication application)
            throws Exception
    {
        try (var coordination = InfobaseMutationCoordinator.acquire())
        {
            manager.setDefaultApplication(project, application);
        }
    }

    /** A non-null note means the optional setting was skipped or failed. */
    public String apply(IApplication application, Runnable contextGuard)
    {
        return apply(application, contextGuard, false);
    }

    /** Applies the caller's explicit setDefault request after the infobase write. */
    public String applyAfterInfobaseWrite(IApplication application, Runnable contextGuard)
    {
        return apply(application, contextGuard, true);
    }

    private String apply(IApplication application, Runnable contextGuard, boolean explicitDefault)
    {
        if (!captured)
        {
            return " setDefault was not applied: the previous explicit default could not be captured; inspect get_applications and set it manually."; //$NON-NLS-1$
        }
        try (var coordination = InfobaseMutationCoordinator.acquire())
        {
            return applyCoordinated(application, contextGuard, explicitDefault);
        }
        catch (InfobaseMutationCoordinator.Unavailable unavailable)
        {
            return " setDefault was not applied: " + unavailable.getMessage(); //$NON-NLS-1$
        }
    }

    /** Applies the default under the infobase mutation coordination; null when applied, otherwise why not. */
    private String applyCoordinated(IApplication application, Runnable contextGuard, boolean explicitDefault)
    {
        String current;
        try
        {
            current = rawId.get();
        }
        catch (Exception unavailable)
        {
            return " setDefault was not applied: the stored default could not be verified; set it manually."; //$NON-NLS-1$
        }
        if (!explicitDefault && !Objects.equals(previousId, current))
        {
            return " setDefault was not applied: the default changed during creation; the newer choice was kept."; //$NON-NLS-1$
        }
        contextGuard.run();
        String id = application.getId();
        if (id == null)
        {
            return " setDefault was not applied: the new application has no ID; inspect get_applications."; //$NON-NLS-1$
        }
        // Record BEFORE entry: EDT may persist the preference before notifying listeners fails.
        ownedId = id;
        try
        {
            manager.setDefaultApplication(project, application);
            return null;
        }
        catch (Exception failure)
        {
            return " setDefault failed; inspect get_applications and set it manually."; //$NON-NLS-1$
        }
    }

    public enum Restoration
    {
        NOT_CHANGED,
        RESTORED,
        PRESERVED_OTHER,
        PENDING,
        UNVERIFIED
    }

    /** Use the raw ID before dissociation; resolving a default here can erase the evidence. */
    public Restoration restore()
    {
        return restore(ApplicationSupport.LOOKUP_TIMEOUT_MS);
    }

    Restoration restore(long timeoutMs)
    {
        if (ownedId == null)
        {
            return Restoration.NOT_CHANGED;
        }
        // Resolution may block: the caller never waits for a worker under the coordinator.
        // The worker serializes explicit default/launcher writes and revalidates liveness.
        // Association changes and GUI edits still have no atomic public SDK boundary here.
        var restored = new AtomicReference<>(Restoration.UNVERIFIED);
        var admission = new CredentialWriteControl();
        BoundedJob.Result result;
        try (admission)
        {
            result = BoundedJob.runWithCancellation("Restore explicit EDT application default", //$NON-NLS-1$
                timeoutMs, monitor -> {
                    try (var coordination = InfobaseMutationCoordinator.acquire())
                    {
                        PreviousDefault previous = previousToRestore(monitor, restored);
                        if (previous == null)
                        {
                            return;
                        }
                        try (var permit = admission.tryBeginWrite())
                        {
                            if (permit == null)
                            {
                                return;
                            }
                            // No public CAS against GUI edits/implicit SDK clears is available.
                            manager.setDefaultApplication(project, previous.application());
                        }
                        confirmRestored(restored);
                    }
                }, admission::close);
        }
        catch (Exception failure)
        {
            return admission.writeInProgress() ? Restoration.PENDING : Restoration.UNVERIFIED;
        }
        // Admission is closed before pending is read, as with bounded credential writes. A
        // native call that already owns a permit can still commit after this response.
        if (admission.writeInProgress())
        {
            return Restoration.PENDING;
        }
        return result.isSuccess() ? restored.get() : Restoration.UNVERIFIED;
    }

    /** The previous default to put back; the application is {@code null} when there was none. */
    private record PreviousDefault(IApplication application)
    {
    }

    /**
     * Runs on the restore worker under the coordinator, before the write.
     *
     * @return the previous default to restore, or {@code null} when nothing may be written
     */
    private PreviousDefault previousToRestore(IProgressMonitor monitor, AtomicReference<Restoration> restored)
        throws ApplicationException
    {
        if (!ownedId.equals(rawId.get()))
        {
            restored.set(Restoration.PRESERVED_OTHER);
            return null;
        }
        IApplication livePrevious = null;
        if (previousId != null)
        {
            livePrevious = liveApplication(previousId);
            if (livePrevious == null)
            {
                return null;
            }
        }
        // The lookup can block while a GUI choice or an implicit SDK clear occurs.
        if (!ownedId.equals(rawId.get()))
        {
            restored.set(Restoration.PRESERVED_OTHER);
            return null;
        }
        if (monitor.isCanceled())
        {
            return null;
        }
        return new PreviousDefault(livePrevious);
    }

    /** Runs on the restore worker under the coordinator, after the write. */
    private void confirmRestored(AtomicReference<Restoration> restored) throws ApplicationException
    {
        // A raw preference alone does not prove that its application still exists.
        if (previousId != null && liveApplication(previousId) == null)
        {
            return;
        }
        if (Objects.equals(previousId, rawId.get()))
        {
            restored.set(Restoration.RESTORED);
        }
    }

    /** The application the id resolves to, or {@code null} when it no longer resolves to that id. */
    private IApplication liveApplication(String id) throws ApplicationException
    {
        var found = manager.getApplication(project, id);
        return found.isEmpty() || !id.equals(found.get().getId()) ? null : found.get();
    }
}
