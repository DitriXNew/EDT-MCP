/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.ProgressListener;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.WorkmateResponse;
import com.ditrix.edt.mcp.server.utils.WorkmateIntent.JsonReply;

/** Tracks accepted answers and bounded continuations within one conversation. */
final class WorkmateConversation
{
    private WorkmateConversation()
    {
    }

    /**
     * Maximum follow-up turns in the same conversation.
     */
    private static final int MAX_CONTINUATIONS = 5;

    /**
     * The nudge sent as the continuation message. It is Russian because it is addressed to
     * Workmate's model, whose conversation runs in the IDE language — it is data for that model,
     * not surface text. Same intent as {@code DevAutopilot}'s own continuation prompt (answer with
     * the result, not with a plan), with one deliberate difference: it does NOT order a tool call.
     * Measured live, "continue with tools" kept a model that wanted a documentation search — a
     * tool this toolset does not have — announcing that search five times over. Naming the escape
     * hatch instead ("if the tool you need is unavailable, answer from your own knowledge") is
     * what turns the last continuation into an answer.
     */
    private static final String CONTINUATION_PROMPT =
        "\u041E\u0442\u0432\u0435\u0442\u044C \u043D\u0430 \u0438\u0441\u0445\u043E\u0434\u043D\u044B\u0439 \u0432\u043E\u043F\u0440\u043E\u0441 \u0418\u0422\u041E\u0413\u041E\u0412\u042B\u041C \u0442\u0435\u043A\u0441\u0442\u043E\u043C " //$NON-NLS-1$
        + "\u043F\u0440\u044F\u043C\u043E \u0441\u0435\u0439\u0447\u0430\u0441. \u041D\u0435 \u043E\u043F\u0438\u0441\u044B\u0432\u0430\u0439 \u043D\u0430\u043C\u0435\u0440\u0435\u043D\u0438\u044F \u0438 \u043D\u0435 \u043F\u0438\u0448\u0438 " //$NON-NLS-1$
        + "\u043F\u043B\u0430\u043D. \u0415\u0441\u043B\u0438 \u043D\u0443\u0436\u043D\u044B\u0439 \u0438\u043D\u0441\u0442\u0440\u0443\u043C\u0435\u043D\u0442 \u043D\u0435\u0434\u043E\u0441\u0442\u0443\u043F\u0435\u043D, " //$NON-NLS-1$
        + "\u043E\u0442\u0432\u0435\u0442\u044C \u0438\u0437 \u0441\u043E\u0431\u0441\u0442\u0432\u0435\u043D\u043D\u044B\u0445 \u0437\u043D\u0430\u043D\u0438\u0439."; //$NON-NLS-1$

    private static final String TEXT_TOOL_CALL_EFFECT = "No tool ran from that text."; //$NON-NLS-1$
    private static final String TEXT_TOOL_CALL_PROMPT =
        "Your previous message was a tool call written as text. " + TEXT_TOOL_CALL_EFFECT //$NON-NLS-1$
            + " Make a real tool call or answer the original question in plain words."; //$NON-NLS-1$

    @FunctionalInterface
    interface TurnSender
    {
        Turn send(String message, Object session) throws GatewayException;
    }

    static WorkmateResponse runConversation(String question, TurnSender sender, long deadlineNanos,
        ProgressListener progress) throws GatewayException
    {
        // ONE facade call answers ONE assistant turn: ConversationFacade completes its future
        // when the ask stream ends, and that stream ends on a plan ("I will look it up")
        // exactly as it ends on a finished answer (issue #427). Workmate's own driver does not
        // treat the first turn as the result either - DevAutopilot re-sends into the SAME
        // conversation while the answer still looks like an announcement. So does this loop.
        Object session = null;
        String message = question;
        ConversationResult result = new ConversationResult();
        int continuations = 0;
        while (true)
        {
            Turn turn = sender.send(message, session);
            if (turn == null)
            {
                return result.finish(continuations, true, progress);
            }
            if (result.accept(turn) || turn.session == null || continuations >= MAX_CONTINUATIONS
                || WorkmateCancellation.budgetSpent(deadlineNanos))
            {
                return result.finish(continuations, false, progress);
            }
            session = turn.session;
            message = result.lastTextWasToolCall ? TEXT_TOOL_CALL_PROMPT : CONTINUATION_PROMPT;
            continuations++;
            String reason = result.lastTextWasToolCall ? "Workmate wrote a tool call as text." //$NON-NLS-1$
                : "Workmate answered with an intention rather than a result."; //$NON-NLS-1$
            progress.onProgress(reason + " Continuing the same conversation (" + continuations + " of " //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_CONTINUATIONS + ")."); //$NON-NLS-1$
        }
    }

    /** Per request. Only a non-empty accepted answer contributes reasoning to the response. */
    private static final class ConversationResult
    {
        private String answer;
        private String reasoning;
        private String lastAnnouncement;
        private boolean lastTextWasToolCall;
        private boolean declaredFinal;
        // Nullable on purpose: "the platform did not report a count" is not "zero", and the
        // renderer omits the field for the former. One turn without a count makes the whole
        // aggregate unknown, because a partial sum would be published as if it were the total.
        private Integer assistantMessages = Integer.valueOf(0);

        boolean accept(Turn turn)
        {
            assistantMessages = addMessages(assistantMessages, turn.messages);
            boolean declared = WorkmateFinality.declaresFinal(turn.text);
            String stripped = WorkmateFinality.stripFinalMarker(turn.text);
            if (stripped == null)
            {
                return false;
            }
            JsonReply json = WorkmateIntent.classifyJson(stripped);
            lastTextWasToolCall = json == JsonReply.TOOL_CALL;
            declaredFinal = declared && !lastTextWasToolCall;
            boolean isAnswer = !lastTextWasToolCall
                && (declared || json == JsonReply.ANSWER || !WorkmateIntent.needsContinuation(turn.text));
            if (isAnswer)
            {
                answer = stripped;
                reasoning = turn.reasoning;
            }
            else if (!lastTextWasToolCall)
            {
                lastAnnouncement = stripped;
            }
            return isAnswer;
        }

        WorkmateResponse finish(int continuations, boolean wentQuiet, ProgressListener progress)
            throws GatewayException
        {
            if (lastTextWasToolCall)
            {
                throw GatewayException.failedAfterDispatch("1C:Workmate returned a tool call as text after " //$NON-NLS-1$
                    + continuations + " continuation(s). " + TEXT_TOOL_CALL_EFFECT //$NON-NLS-1$
                    + " Try skillName '" + WorkmateGateway.DEFAULT_SKILL + "' or ask a narrower question."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (answer == null && lastAnnouncement != null && !wentQuiet)
            {
                // Workmate said something every time and never finished. Reporting its last
                // announcement as the answer would be exactly the #427 behaviour; reporting
                // "empty" would be untrue. So the call fails, quoting what it kept saying.
                throw GatewayException.failedAfterDispatch("1C:Workmate never produced a final answer: " //$NON-NLS-1$
                    + "after " + continuations + " continuation(s) - each of which had already " //$NON-NLS-1$ //$NON-NLS-2$
                    + "run, possibly through its tools, so inspect Workmate and the project " //$NON-NLS-1$
                    + "before repeating the request - it was still announcing what " //$NON-NLS-1$
                    + "it intended to do (\"" + summarize(lastAnnouncement) + "\"). Ask a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "narrower question, or raise timeoutSeconds so its tool loop can finish."); //$NON-NLS-1$
            }
            // Quiet or exhausted, the caller still gets what Workmate produced - with the fact
            // that it never said it was finished, which is the difference between an answer and
            // the last thing it happened to say.
            String reported = answer != null ? answer : WorkmateFinality.stripFinalMarker(lastAnnouncement);
            progress.onProgress(declaredFinal ? "Received the Workmate response." //$NON-NLS-1$
                : "Received a response that Workmate did not mark as final."); //$NON-NLS-1$
            return new WorkmateResponse(reported, reasoning, assistantMessages, continuations,
                declaredFinal, wentQuiet, answer != null);
        }

        /**
         * First line (or first 160 characters) of a message, for quoting inside an error.
         *
         * @param text the message (never {@code null})
         * @return a single-line excerpt
         */
        private static String summarize(String text)
        {
            String oneLine = text.trim().replaceAll("\\s+", " "); //$NON-NLS-1$ //$NON-NLS-2$
            return oneLine.length() <= 160 ? oneLine : oneLine.substring(0, 157) + "..."; //$NON-NLS-1$
        }

        /**
         * Adds one turn's assistant-message count to the running total, keeping "unknown" unknown.
         *
         * @param total the total so far, or {@code null} once any turn failed to report one
         * @param turnCount this turn's count, or {@code null} when the platform did not report it
         * @return the new total, or {@code null}
         */
        private static Integer addMessages(Integer total, Integer turnCount)
        {
            if (total == null || turnCount == null)
            {
                return null;
            }
            return Integer.valueOf(total.intValue() + turnCount.intValue());
        }
    }

    /** One assistant turn: what it said, how many messages it took, and how to continue it. */
    static final class Turn
    {
        private final String text;
        private final String reasoning;
        private final Integer messages;
        private final Object session;

        Turn(String text, String reasoning, Integer messages, Object session)
        {
            this.text = text;
            this.reasoning = reasoning;
            this.messages = messages;
            this.session = session;
        }
    }
}
