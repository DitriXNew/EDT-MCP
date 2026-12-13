/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.McpJobs;

/** Bounds concurrent model reads used to avoid removing a re-created form. */
public final class FormPresenceCheck
{
    private FormPresenceCheck()
    {
    }

    /** Whether the model holds the form a deleted form's folder path names, as far as it can be read. */
    public enum FormPresence
    {
        /**
         * A form of that name is under that owner again: the folder is that form's. A name that differs
         * only in case counts too, because on a case-insensitive file system both are the same directory.
         */
        PRESENT,
        /** The model was read and holds no such form: the folder is the deleted form's leftover. */
        ABSENT,
        /** The model could not be read: a transient state, asked again later, never a reason to delete. */
        UNKNOWN
    }

    /** Reads {@link FormPresence} for an owner FQN and a form name. */
    @FunctionalInterface
    public interface FormPresenceReader
    {
        /**
         * @param project the owning project
         * @param ownerFqn the owner's top-object FQN, {@code null} when it could not be named
         * @param formName the form name, as the folder path spells it
         * @return what the model shows now
         */
        FormPresence read(IProject project, String ownerFqn, String formName);
    }

    /**
     * The model's answer, read in one read-only BM transaction that waits as long as the model is held; the
     * production reader is this one {@link #bounded}. The owner is looked up by
     * the FQN the folder path names, not by the deleted owner's BM id: an owner deleted and created again
     * under the same name writes its forms to the same path with a new id, and a renamed owner keeps its id
     * while its forms move to another path.
     *
     * @param project the owning project
     * @param ownerFqn the owner's top-object FQN
     * @param formName the form name, as the folder path spells it
     * @return what the model shows now
     */
    public static FormPresence formPresenceInModel(IProject project, String ownerFqn, String formName)
    {
        if (ownerFqn == null || formName == null)
        {
            return FormPresence.UNKNOWN;
        }
        try
        {
            BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
            if (!resolution.isAvailable())
            {
                // EDT is re-registering the model: not having read it is no evidence that the form is gone.
                return FormPresence.UNKNOWN;
            }
            IBmModel bmModel = resolution.getModel();
            return BmTransactions.<FormPresence>read(bmModel, "DeletedFormPresence", //$NON-NLS-1$
                (tx, pm) -> presenceOf(tx.getTopObjectByFqn(ownerFqn), formName));
        }
        catch (RuntimeException e)
        {
            Log.error("delete_metadata: could not read whether form '" + formName //$NON-NLS-1$
                + "' was created again", e); //$NON-NLS-1$
            return FormPresence.UNKNOWN;
        }
    }

    /**
     * How long one read of the model may take before it counts as {@link FormPresence#UNKNOWN}. The removal
     * job reads it while holding the folder's delete rule, and the caller reads it on the MCP call's thread.
     */
    public static final long PRESENCE_READ_MS = 10_000L;

    /**
     * A reader, bounded. A read-only BM transaction waits without a limit while another BM operation holds
     * the model, and both places that ask must not: the removal job would block every save, create and
     * delete of the folder for as long as it holds the rule, and the caller would hang a delete that
     * already succeeded. A read that does not answer in time, or fails, is {@link FormPresence#UNKNOWN}:
     * the job then lets the rule go and asks again later, and the caller reports what it can.
     * <p>
     * The read itself cannot be cancelled - it takes no monitor - so one that hangs keeps its job worker.
     * An ask while an earlier read is still out therefore first WAITS for that read instead of starting
     * another, so a retrying removal job and its caller never pile up workers however long the model stays
     * held. It does not take that read's answer, though: the read began before this ask, and a form created
     * in between would be missing from it - an ABSENT that old must not delete the folder of a new form. Once
     * the earlier read is back, this ask starts its own; if it is not back in time, the answer is UNKNOWN.
     *
     * @param reader the reader to bound
     * @param timeoutMs how long one ask may wait, all in all
     * @return the bounded reader
     */
    public static FormPresenceReader bounded(FormPresenceReader reader, long timeoutMs)
    {
        return (project, ownerFqn, formName) ->
        {
            String key = project.getName() + '\n' + ownerFqn + '\n' + formName;
            long deadline = System.currentTimeMillis() + timeoutMs;
            CompletableFuture<FormPresence> earlier = READS_IN_FLIGHT.get(key);
            if (earlier != null && answerWithin(earlier, deadline) == null)
            {
                return FormPresence.UNKNOWN;
            }
            CompletableFuture<FormPresence> fresh = new CompletableFuture<>();
            CompletableFuture<FormPresence> read = READS_IN_FLIGHT.putIfAbsent(key, fresh);
            if (read == null)
            {
                read = fresh;
                Job job = new Job("delete_metadata: read the deleted form's owner") //$NON-NLS-1$
                {
                    @Override
                    protected IStatus run(IProgressMonitor monitor)
                    {
                        FormPresence answer;
                        try
                        {
                            answer = reader.read(project, ownerFqn, formName);
                        }
                        catch (RuntimeException e)
                        {
                            Log.error("delete_metadata: the read of form '" + formName //$NON-NLS-1$
                                + "' failed", e); //$NON-NLS-1$
                            answer = FormPresence.UNKNOWN;
                        }
                        // Out of the map BEFORE the answer is published, so no later ask can pick up a
                        // finished read as if it were still the one in flight.
                        READS_IN_FLIGHT.remove(key, fresh);
                        fresh.complete(answer);
                        return Status.OK_STATUS;
                    }
                };
                job.setSystem(true);
                McpJobs.schedule(job);
            }
            // A read another ask started after this one began is as fresh as this ask's own would be.
            FormPresence answer = answerWithin(read, deadline);
            return answer == null ? FormPresence.UNKNOWN : answer;
        };
    }

    /** The read's answer if it comes before {@code deadline}, otherwise {@code null}. */
    static FormPresence answerWithin(CompletableFuture<FormPresence> read, long deadline)
    {
        try
        {
            return read.get(Math.max(0L, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException | ExecutionException e)
        {
            return null;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /** The model reads still out, one per project, owner and form name; see {@link #bounded}. */
    static final Map<String, CompletableFuture<FormPresence>> READS_IN_FLIGHT = new ConcurrentHashMap<>();

    /**
     * What an owner read from the model says about a form name. The folder path is case-sensitive while
     * the model's names are not; a form whose name differs only in case still keeps the folder, because on
     * a case-insensitive file system both names are the same directory and removing it would strip that
     * form of its content.
     *
     * @param owner the owner as read, {@code null} when there is none under that FQN
     * @param formName the form name, as the folder path spells it
     * @return what the model shows
     */
    public static FormPresence presenceOf(Object owner, String formName)
    {
        if (!(owner instanceof MdObject))
        {
            return FormPresence.ABSENT;
        }
        MdObject form = FormStructureReader.findOwnedForm((MdObject)owner, formName);
        if (form == null)
        {
            return FormPresence.ABSENT;
        }
        return FormPresence.PRESENT;
    }
}
