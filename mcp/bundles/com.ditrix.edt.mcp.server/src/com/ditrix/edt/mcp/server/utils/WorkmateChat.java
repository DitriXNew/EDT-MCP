/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.text.IDocument;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;
import com.ditrix.edt.mcp.server.utils.WorkmateRuntime.WorkmateAccess;

/** Hands the question to the Workmate UI and waits for confirmation from the claiming thread. */
final class WorkmateChat
{
    private WorkmateChat()
    {
    }

    private static final String CHAT = "com.e1c.edt.ai.ui.IChat"; //$NON-NLS-1$
    private static final String AI_CONTEXT = "com.e1c.edt.ai.AIContext"; //$NON-NLS-1$
    /**
     * How long the hand-off to the SWT thread may take. This bounds only the hand-off - opening
     * the view and posting the question - never Workmate's own work, which continues in its chat.
     */
    private static final int CHAT_HANDOFF_TIMEOUT_SECONDS = 30;

    /**
     * Builds the minimal non-null {@code AIContext} the chat needs when the question comes from
     * outside an editor: a project, no document, and EMPTY (not null) text fields, because
     * Workmate reads members such as {@code getPrefix()} without a null check.
     *
     * @param contextClass the resolved {@code AIContext} class
     * @param project optional project; {@code null} selects {@code ProjectId.Default}
     *            only on Workmate layouts that provide it
     * @return a usable empty context
     * @throws GatewayException when the expected constructor is missing
     */
    private static Object createEmptyContext(Class<?> contextClass, IProject project)
        throws GatewayException
    {
        Constructor<?> constructor = WorkmateCompatibility.findAiContextConstructor(contextClass, IDocument.class);
        if (constructor == null)
        {
            throw GatewayException.incompatible("constructor probe for '" //$NON-NLS-1$
                + contextClass.getName() + "' looked for public " //$NON-NLS-1$
                + "(X,int,java.lang.String,int,java.lang.String,java.lang.String,int," //$NON-NLS-1$
                + "java.lang.String,java.lang.String,int,int," + IDocument.class.getName() //$NON-NLS-1$
                + ",java.util.function.Supplier); selected: none; detected public " //$NON-NLS-1$
                + "constructors: " + WorkmateFailures.publicConstructorShapes(contextClass)); //$NON-NLS-1$
        }
        Object contextProject = WorkmateCompatibility.projectArgument(constructor.getParameterTypes()[0], project,
            "AIContext"); //$NON-NLS-1$
        Supplier<Boolean> notDisposed = () -> Boolean.FALSE;
        return WorkmateReflection.create(constructor, contextProject, Integer.valueOf(0), "", Integer.valueOf(0), //$NON-NLS-1$
            "", "", Integer.valueOf(0), "", "", Integer.valueOf(0), Integer.valueOf(0), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            null, notDisposed);
    }

    /** Keeps Workmate's shutdown refusal for any workbench-probe failure. */
    private static BoundedUiCall.UiExecutor workbenchExecutor()
    {
        try
        {
            return BoundedUiCall.workbenchExecutorOrNull();
        }
        catch (RuntimeException e)
        {
            // A workbench that is tearing down can throw rather than answer.
            return null;
        }
    }

    static void pushToChat(IProject project, String question, ProgressListener progress)
        throws GatewayException
    {
        try
        {
            WorkmateAccess access = WorkmateRuntime.authorizedWorkmate(progress);
            Class<?> chatClass = WorkmateBundles.requireClass(access.uiCommonBundle(), CHAT);
            Object chat = access.requireInstance(chatClass, CHAT);
            Class<?> contextClass = WorkmateBundles.requireClass(access.aiBundle(), AI_CONTEXT);
            Method askQuestion = WorkmateReflection.requireMethod(chatClass, "askQuestion", contextClass, //$NON-NLS-1$
                String.class);

            // A null AIContext is NOT safe, even though Chat.chat wraps it in
            // Optional.ofNullable: a live run with null logged
            // 'Cannot invoke "com.e1c.edt.ai.AIContext.getPrefix()"' inside Workmate and the
            // question never reached the chat. Build an EMPTY-but-real context instead - no
            // editor, no selection, empty text - which is what "asked from outside an editor"
            // actually means.
            Object aiContext = createEmptyContext(contextClass, project);
            progress.onProgress("Obtained the Workmate chat."); //$NON-NLS-1$

            deliverToChat(askQuestion, chat, aiContext, question, progress);
            progress.onProgress("Delivered the question to the Workmate chat view."); //$NON-NLS-1$
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw GatewayException.callFailed("the waiting thread was interrupted"); //$NON-NLS-1$
        }
        catch (RuntimeException | LinkageError e)
        {
            throw GatewayException.callFailed(WorkmateFailures.rootCauseMessage(e));
        }
    }

    private static void deliverToChat(Method askQuestion, Object chat, Object aiContext, String question,
        ProgressListener progress) throws GatewayException, InterruptedException
    {
        // Chat.chat(...) opens a view, so dispatch on the workbench thread.
        // The workbench's display, and never Display.getDefault(): this runs on a background
        // worker, and getDefault() CREATES a display when none exists. During shutdown that
        // would build a fresh display on the worker thread with no event loop behind it, so
        // the asyncExec below would never run and the hand-off would hang until its timeout.
        BoundedUiCall.UiExecutor executor = workbenchExecutor();
        if (executor == null)
        {
            throw GatewayException.notReady("the EDT workbench UI is gone (EDT is closing " //$NON-NLS-1$
                + "or running headless), so the chat view cannot be opened"); //$NON-NLS-1$
        }

        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch delivered = new CountDownLatch(1);
        // ONE claim decides whether the question is asked, taken by whoever gets there
        // first: the runnable before invoking, or this thread when it gives up. A
        // queued asyncExec is NOT cancelled by our giving up on it, and a plain
        // read-then-set flag still loses the race at the boundary - the runnable can
        // read "not abandoned", this thread can then time out, and the question is
        // asked anyway, after the caller was told it failed and possibly retried.
        AtomicBoolean claimed = new AtomicBoolean(false);
        BoundedUiCall.submit(executor::asyncExec, () -> {
            if (!claimed.compareAndSet(false, true))
            {
                return;
            }
            try
            {
                // The point of no return, taken from HERE rather than from the waiting
                // thread: the waiter only learns that it lost the claim when its wait runs
                // out, and the job's own budget can expire long before that - exactly when
                // a manufactured "timed out, start a new job" would send this question to
                // Workmate a second time. A refusal means the caller already published a
                // failure, so the question must not be asked at all.
                if (!progress.onTryCommit())
                {
                    return;
                }
                askQuestion.invoke(chat, aiContext, question);
            }
            catch (Exception | LinkageError e)
            {
                failure.set(e);
            }
        }, delivered);
        awaitChatDelivery(delivered, claimed);
        Throwable error = failure.get();
        if (error != null)
        {
            throw GatewayException.callFailed(WorkmateFailures.rootCauseMessage(error));
        }
    }

    private static void awaitChatDelivery(CountDownLatch delivered, AtomicBoolean claimed)
        throws GatewayException, InterruptedException
    {
        try
        {
            if (!BoundedUiCall.awaitInterruptibly(delivered,
                TimeUnit.SECONDS.toMillis(CHAT_HANDOFF_TIMEOUT_SECONDS))
                && claimed.compareAndSet(false, true))
            {
                throw GatewayException.timedOut();
            }
            // Losing the claim here means the runnable started first, and only the runnable
            // knows how this ends: it either asks the question or finds the job already
            // terminal and skips it. Reporting either outcome before it decides would be a
            // guess - a timeout invites a duplicate question, a success can be a lie - so
            // this waits for the runnable itself. The wait is bounded by the job's own
            // budget, which interrupts this thread when it expires.
            delivered.await();
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            if (!claimed.compareAndSet(false, true))
            {
                // The runnable owns delivery. An interrupt here means the job was already
                // published as terminal - that is the only thing that interrupts this
                // thread - so the runnable's own commit check will refuse and the question
                // will NOT be sent. Claiming delivery would be a lie, and claiming a
                // failure changes nothing about a job that is already terminal.
                throw GatewayException.callFailed("the wait for the Workmate chat view was " //$NON-NLS-1$
                    + "cut short before it confirmed the hand-off"); //$NON-NLS-1$
            }
            throw e;
        }
    }
}
