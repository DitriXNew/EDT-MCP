/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.resources.IProject;
import org.osgi.framework.Bundle;

import com.ditrix.edt.mcp.server.utils.WorkmateConversation.TurnSender;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;
import com.ditrix.edt.mcp.server.utils.WorkmateRuntime.WorkmateAccess;

/** Resolves the conversation facade and builds each request before committing the first send. */
final class WorkmatePrompts
{
    private WorkmatePrompts()
    {
    }

    static final String CONVERSATION_FACADE = "com.e1c.edt.ai.ConversationFacade"; //$NON-NLS-1$
    private static final String CONVERSATION_SESSION =
        "com.e1c.edt.ai.assistent.ConversationSession"; //$NON-NLS-1$
    private static final String SEND_REQUEST =
        "com.e1c.edt.ai.assistent.SendUserMessageRequest"; //$NON-NLS-1$
    private static final String SEND_RESULT =
        "com.e1c.edt.ai.assistent.SendMessageResult"; //$NON-NLS-1$
    static TurnSender prepareConversation(IProject project, Integer maxToolRounds, String skillName,
        long deadlineNanos, ProgressListener progress, AtomicBoolean dispatched) throws GatewayException
    {
        WorkmateAccess access = WorkmateRuntime.authorizedWorkmate(progress);
        Bundle aiBundle = access.aiBundle();
        Class<?> facadeClass = WorkmateBundles.requireClass(aiBundle, CONVERSATION_FACADE);
        Object facade = access.requireInstance(facadeClass, CONVERSATION_FACADE);
        progress.onProgress("Obtained the Workmate conversation facade."); //$NON-NLS-1$

        Class<?> sessionClass = WorkmateBundles.requireClass(aiBundle, CONVERSATION_SESSION);
        Class<?> requestClass = WorkmateBundles.requireClass(aiBundle, SEND_REQUEST);
        Constructor<?> requestConstructor =
            WorkmateCompatibility.findConversationRequestConstructor(requestClass, sessionClass);
        if (requestConstructor == null)
        {
            throw GatewayException.incompatible("constructor probe for '" //$NON-NLS-1$
                + requestClass.getName() + "' looked for public " //$NON-NLS-1$
                + "(X,java.lang.String," + sessionClass.getName() //$NON-NLS-1$
                + ",boolean,java.lang.String,java.lang.Boolean,java.lang.Integer); " //$NON-NLS-1$
                + "selected: none; detected public constructors: " //$NON-NLS-1$
                + WorkmateFailures.publicConstructorShapes(requestClass));
        }
        Object requestProject = WorkmateCompatibility.projectArgument(requestConstructor.getParameterTypes()[0],
            project, "SendUserMessageRequest"); //$NON-NLS-1$
        Class<?> cancellationTokenClass = WorkmateBundles.requireClass(aiBundle, WorkmateCancellation.CANCELLATION_TOKEN);
        Method sendAsync = WorkmateCompatibility.findSendAsync(facadeClass, requestClass, cancellationTokenClass);
        if (sendAsync == null)
        {
            throw GatewayException.incompatible("method probe for '" //$NON-NLS-1$
                + facadeClass.getName() + "' looked for public sendAsync(" //$NON-NLS-1$
                + requestClass.getName() + ',' + cancellationTokenClass.getName()
                + ") and sendAsync(" + requestClass.getName() + ',' //$NON-NLS-1$
                + cancellationTokenClass.getName() + ",X), preferring 2 arguments; " //$NON-NLS-1$
                + "selected: none; detected public sendAsync methods: " //$NON-NLS-1$
                + WorkmateFailures.publicMethodShapes(facadeClass, "sendAsync")); //$NON-NLS-1$
        }
        Class<?> resultClass = WorkmateBundles.requireClass(aiBundle, SEND_RESULT);

        String effectiveSkill =
            skillName == null || skillName.isEmpty() ? WorkmateGateway.DEFAULT_SKILL : skillName;
        return (message, session) -> {
            Object request = WorkmateReflection.create(requestConstructor, requestProject,
                message + WorkmateFinality.FINALITY_INSTRUCTION, session,
                session == null,
                // chat = FALSE matches Workmate's OWN default (ConversationFacade maps a null
                // getChat() to false), and it is NOT what decides whether Workmate works the
                // task with its tools: with TRUE and with FALSE alike, a "raw" request came
                // back in ~1.2 s with assistantMessages = 1 and no tool round at all.
                //
                // The SKILL is what decides it, measured live against Workmate 1.0.5. Under
                // ConversationFacade's own default "raw" the cloud answers from the model
                // alone. Under WorkmateGateway.DEFAULT_SKILL the same facade runs Workmate's full tool loop:
                // the model called JShellManual, JShellSession and JShell, reached this plugin
                // through IEdtMcpBridge and answered from real EDT-MCP output (7 assistant
                // messages). Not every name is accepted - "chat"/"agent"/"git-review" are
                // refused by the cloud with "Failed to create conversation" in ~35 ms - so do
                // not treat this as a free-form field.
                effectiveSkill, Boolean.FALSE, maxToolRounds);

            if (session == null)
            {
                commitQuestion(deadlineNanos, progress);
            }
            return WorkmateDispatch.sendTurn(facade, sendAsync, request, cancellationTokenClass,
                resultClass, deadlineNanos, session == null,
                session == null ? "Sent the request to Workmate." //$NON-NLS-1$
                    : "Asked Workmate to continue in the same conversation.", //$NON-NLS-1$
                progress, dispatched);
        };
    }

    private static void commitQuestion(long deadlineNanos, ProgressListener progress) throws GatewayException
    {
        // Dispatching is irreversible in the way that matters: Workmate's tool loop can
        // edit this configuration, and the cancellation token stops us WAITING, not the
        // edits already made. So the job is committed before the FIRST send - a later
        // "timed out, start a new job" would invite a retry that runs those edits again.
        // The continuations need no second commit: they belong to a job already committed.
        // Checked BEFORE the commit handshake, not only inside the send: a request that
        // has not gone out yet leaves nothing behind, so an expired budget here is an
        // ordinary retryable timeout rather than the "already dispatched" kind.
        if (WorkmateCancellation.budgetSpent(deadlineNanos))
        {
            throw GatewayException.timedOut();
        }
        if (!progress.onTryCommit())
        {
            throw GatewayException.callFailed("the job was already reported as finished " //$NON-NLS-1$
                + "before the question could be sent, so it was not sent"); //$NON-NLS-1$
        }
    }
}
