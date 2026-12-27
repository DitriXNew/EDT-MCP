/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.WorkmateConversation.Turn;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.FailureKind;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway.WorkmateResponse;
import com.ditrix.edt.mcp.server.utils.WorkmateIntent.JsonReply;

/**
 * Tests for {@link WorkmateIntent#needsContinuation(String)} - the decision that separates a
 * finished answer from Workmate announcing what it is ABOUT to do.
 *
 * <p>The shapes come from issue #427: 1C:Workmate's conversation facade completes its future
 * after ONE assistant turn, so a plan ("I will look it up in the documentation") and an empty
 * answer both arrived as the final result. Workmate's own driver does not accept them either -
 * it re-sends into the same conversation - and this predicate is what makes this plugin do the
 * same.
 */
public class WorkmateGatewayContinuationTest
{
    private static final String TEXT_TOOL_CALL =
        "{\"tool_name\":\"get_metadata_objects\",\"parameters\":{\"metadataType\":\"catalogs\"}}";
    private static final String JSON_PROCEDURE_DESCRIPTION =
        "{\"name\":\"CalculateTotal\",\"parameters\":[\"Price\",\"Quantity\"]}";

    /** The literal answer issue #427 reported as the (wrong) final result. */
    private static final String PLAN_ANSWER =
        "\u0414\u043B\u044F \u043F\u043E\u043B\u0443\u0447\u0435\u043D\u0438\u044F \u043F\u043E\u0434\u0440\u043E\u0431\u043D\u043E\u0439 \u0441\u043F\u0440\u0430\u0432\u043A\u0438 \u043F\u043E \u043E\u0431\u044A\u0435\u043A\u0442\u0443 \u0422\u0430\u0431\u043B\u0438\u0446\u0430\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u0439 \u044F \u0432\u043E\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u044E\u0441\u044C \u043F\u043E\u0438\u0441\u043A\u043E\u043C \u043F\u043E \u0434\u043E\u043A\u0443\u043C\u0435\u043D\u0442\u0430\u0446\u0438\u0438 1\u0421:\u041F\u0440\u0435\u0434\u043F\u0440\u0438\u044F\u0442\u0438\u044F."; //$NON-NLS-1$

    @Test
    public void testContinuationReusesSessionAndReportsOnlyTheFinalReasoning() throws Exception
    {
        Object conversation = new Object();
        AtomicInteger sends = new AtomicInteger();
        WorkmateResponse response = WorkmateConversation.runConversation("question", (message, session) -> {
            if (sends.getAndIncrement() == 0)
            {
                assertEquals("question", message);
                assertNull(session);
                return new Turn(PLAN_ANSWER, "plan", 2, conversation);
            }
            assertSame(conversation, session);
            return new Turn("Answer. " + WorkmateFinality.FINAL_MARKER, "final reasoning", 3, conversation);
        }, System.nanoTime() + TimeUnit.MINUTES.toNanos(1), message -> { });

        assertEquals(2, sends.get());
        assertEquals(1, response.getContinuations());
        assertEquals(Integer.valueOf(5), response.getAssistantMessageCount());
        assertEquals("Answer.", response.getText());
        assertEquals("final reasoning", response.getReasoning());
        assertTrue(response.isDeclaredFinal());
        assertTrue(response.isAnswerAccepted());
        assertFalse(response.wentQuiet());
    }

    @Test
    public void testQuietContinuationKeepsThePlanWithoutAcceptingItAsAnAnswer() throws Exception
    {
        WorkmateResponse response = WorkmateConversation.runConversation("question", (message, session) ->
            session == null ? new Turn(PLAN_ANSWER, "plan", null, new Object()) : null,
            System.nanoTime() + TimeUnit.MINUTES.toNanos(1), message -> { });

        assertEquals(1, response.getContinuations());
        assertEquals(PLAN_ANSWER, response.getText());
        assertNull(response.getAssistantMessageCount());
        assertNull(response.getReasoning());
        assertTrue(response.wentQuiet());
        assertFalse(response.isAnswerAccepted());
        assertFalse(response.isDeclaredFinal());
    }

    @Test
    public void testTextToolCallIsContinuedInTheSameSession()
        throws Exception
    {
        assertContinuedTextToolCall(TEXT_TOOL_CALL);
    }

    @Test
    public void testFencedTextToolCallIsContinuedEvenWithFinalMarker()
        throws Exception
    {
        assertContinuedTextToolCall("```json\r\n{\"name\":\"list_projects\",\"arguments\":{}}\r\n```\n"
            + WorkmateFinality.FINAL_MARKER);
        assertContinuedTextToolCall("~~~\n" + TEXT_TOOL_CALL + "\n~~~~");
    }

    private static void assertContinuedTextToolCall(String text)
        throws Exception
    {
        Object conversation = new Object();
        WorkmateResponse response = WorkmateConversation.runConversation("question", (message, session) -> {
            if (session == null)
            {
                assertEquals("question", message);
                return new Turn(text, null, 1, conversation);
            }
            assertSame(conversation, session);
            assertEquals("Your previous message was a tool call written as text. No tool ran from that text. "
                + "Make a real tool call or answer the original question in plain words.", message);
            return new Turn("There are two catalogs.", null, 3, conversation);
        }, System.nanoTime() + TimeUnit.DAYS.toNanos(1), message -> { });

        assertEquals("There are two catalogs.", response.getText());
        assertEquals(1, response.getContinuations());
        assertEquals(Integer.valueOf(4), response.getAssistantMessageCount());
        assertTrue(response.isAnswerAccepted());
    }

    @Test
    public void testTextToolCallExhaustsContinuationsAndFailsWithoutEchoingTheCall()
    {
        Object conversation = new Object();
        AtomicInteger sends = new AtomicInteger();
        GatewayException failure = assertThrows(GatewayException.class, () ->
            WorkmateConversation.runConversation("question", (message, session) -> {
                assertSame(sends.getAndIncrement() == 0 ? null : conversation, session);
                return new Turn(TEXT_TOOL_CALL, null, 1, conversation);
            }, System.nanoTime() + TimeUnit.DAYS.toNanos(1), message -> { }));

        assertEquals(6, sends.get());
        assertEquals(FailureKind.FAILED_AFTER_DISPATCH, failure.getKind());
        assertEquals("1C:Workmate returned a tool call as text after 5 continuation(s). "
            + "No tool ran from that text. Try skillName 'edt' or ask a narrower question.", failure.getDetail());
    }

    @Test
    public void testQuietContinuationDoesNotReturnTheTextToolCall()
    {
        GatewayException failure = assertThrows(GatewayException.class, () ->
            WorkmateConversation.runConversation("question", (message, session) ->
                session == null ? new Turn(TEXT_TOOL_CALL, null, 1, new Object()) : null,
                System.nanoTime() + TimeUnit.DAYS.toNanos(1), message -> { }));

        assertEquals(FailureKind.FAILED_AFTER_DISPATCH, failure.getKind());
        assertEquals("1C:Workmate returned a tool call as text after 1 continuation(s). "
            + "No tool ran from that text. Try skillName 'edt' or ask a narrower question.", failure.getDetail());
    }

    @Test
    public void testClassifyJsonWithArrayParametersAsAnswer()
    {
        assertEquals(JsonReply.ANSWER, WorkmateIntent.classifyJson(JSON_PROCEDURE_DESCRIPTION));
    }

    @Test
    public void testClassifyJsonWithNumericNameAsAnswer()
    {
        assertEquals(JsonReply.ANSWER, WorkmateIntent.classifyJson("{\"name\":42,\"parameters\":{}}"));
    }

    @Test
    public void testClassifyJsonWithObjectParametersAsToolCall()
    {
        assertEquals(JsonReply.TOOL_CALL, WorkmateIntent.classifyJson(TEXT_TOOL_CALL));
    }

    @Test
    public void testClassifyJsonWithStringArgumentsAsToolCall()
    {
        assertEquals(JsonReply.TOOL_CALL, WorkmateIntent.classifyJson(
            "{\"name\":\"list_projects\",\"arguments\":\"{}\"}"));
    }

    @Test
    public void testLegitimateJsonAnswerIsAccepted()
        throws Exception
    {
        assertAcceptedWithoutContinuation("{\"name\":\"Catalogs\",\"count\":2,\"example\":\"I will check.\"}");
    }

    @Test
    public void testFinalJsonProcedureDescriptionIsAcceptedWithoutContinuation()
        throws Exception
    {
        String question = "Describe the CalculateTotal procedure in JSON.";
        WorkmateResponse response = WorkmateConversation.runConversation(question, (message, session) -> {
            assertNull("Unexpected continuation", session);
            assertEquals(question, message);
            return new Turn(JSON_PROCEDURE_DESCRIPTION + "\n" + WorkmateFinality.FINAL_MARKER, null, 1, new Object());
        }, System.nanoTime() + TimeUnit.DAYS.toNanos(1), message -> { });

        assertEquals(JSON_PROCEDURE_DESCRIPTION, response.getText());
        assertEquals(0, response.getContinuations());
        assertTrue(response.isAnswerAccepted());
        assertTrue(response.isDeclaredFinal());
    }

    @Test
    public void testProseWithJsonIsAccepted()
        throws Exception
    {
        assertAcceptedWithoutContinuation("Example payload: " + TEXT_TOOL_CALL);
        assertAcceptedWithoutContinuation(TEXT_TOOL_CALL + " is the example payload.");
    }

    private static void assertAcceptedWithoutContinuation(String text)
        throws Exception
    {
        WorkmateResponse response = WorkmateConversation.runConversation("question", (message, session) -> {
            assertEquals("question", message);
            assertNull(session);
            return new Turn(text, null, 1, new Object());
        }, System.nanoTime() + TimeUnit.DAYS.toNanos(1), message -> { });

        assertEquals(text, response.getText());
        assertEquals(0, response.getContinuations());
        assertTrue(response.isAnswerAccepted());
    }

    @Test
    public void testEmptyAnswerIsNeverTheResult()
    {
        assertTrue("a null answer says nothing and must be continued",
            WorkmateIntent.needsContinuation(null));
        assertTrue("an empty answer is the '1C:Workmate returned an empty answer' failure",
            WorkmateIntent.needsContinuation(""));
        assertTrue("whitespace is empty too", WorkmateIntent.needsContinuation(" \t \r\n "));
    }

    @Test
    public void testTheAnnouncementFromTheIssueIsContinued()
    {
        assertTrue("the exact text of #427 must not be reported as an answer",
            WorkmateIntent.needsContinuation(PLAN_ANSWER));
    }

    @Test
    public void testMarkerMatchingIsCaseInsensitive()
    {
        assertTrue(WorkmateIntent.needsContinuation("\u0412\u043E\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u044E\u0441\u044C \u043F\u043E\u0438\u0441\u043A\u043E\u043C \u043F\u043E \u0434\u043E\u043A\u0443\u043C\u0435\u043D\u0442\u0430\u0446\u0438\u0438.")); //$NON-NLS-1$
    }

    @Test
    public void testEnglishAnnouncementIsContinued()
    {
        assertTrue(WorkmateIntent.needsContinuation("I will look it up in the documentation."));
        assertTrue(WorkmateIntent.needsContinuation("Let me search the 1C documentation first."));
    }

    @Test
    public void testAShortRealAnswerIsNotContinued()
    {
        // No announcement in it: nothing here says "about to", so it is the result.
        assertFalse(WorkmateIntent.needsContinuation("\u0422\u0430\u0431\u043B\u0438\u0446\u0430\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u0439 - \u0443\u043D\u0438\u0432\u0435\u0440\u0441\u0430\u043B\u044C\u043D\u0430\u044F \u043A\u043E\u043B\u043B\u0435\u043A\u0446\u0438\u044F \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u0439: \u0441\u0442\u0440\u043E\u043A\u0438 \u0438 \u0442\u0438\u043F\u0438\u0437\u0438\u0440\u043E\u0432\u0430\u043D\u043D\u044B\u0435 \u043A\u043E\u043B\u043E\u043D\u043A\u0438.")); //$NON-NLS-1$
    }

    @Test
    public void testAnInclusiveRecommendationIsNotMistakenForAPlan()
    {
        // Review of #440: "let us use an index" is a FINISHED short recommendation, not an
        // announcement of future work. Continuing it would run Workmate's tools again and let a
        // later turn replace an answer that was already correct.
        assertFalse(WorkmateIntent.needsContinuation(
            "\u0414\u0430\u0432\u0430\u0439\u0442\u0435 \u0438\u0441\u043F\u043E\u043B\u044C\u0437\u043E\u0432\u0430\u0442\u044C \u0438\u043D\u0434\u0435\u043A\u0441 \u043F\u043E \u043F\u043E\u043B\u044E \u0414\u0430\u0442\u0430 - \u0437\u0430\u043F\u0440\u043E\u0441 \u0441\u0442\u0430\u043D\u0435\u0442 \u0431\u044B\u0441\u0442\u0440\u0435\u0435.")); //$NON-NLS-1$
    }

    @Test
    public void testARhetoricalLetMeIsNotAnAnnouncement()
    {
        // Review of #440, second round: "let me" on its own is a discourse marker. Only the
        // phrases that name an ACTION (search, check, look, find, run) announce future work.
        assertFalse(WorkmateIntent.needsContinuation(
            "Let me clarify: ValueTable is an in-memory collection, not a database table."));
        assertTrue(WorkmateIntent.needsContinuation(
            "Let me search the 1C documentation for the exact method list."));
    }

    @Test
    public void testAPunctuatedAnnouncementIsStillAnAnnouncement()
    {
        // Review of #440, fourth round: a marker with a trailing space missed every announcement
        // the model punctuates, which is exactly the shape this predicate exists to catch.
        assertTrue(WorkmateIntent.needsContinuation("I will:\n- search the documentation"));
        assertTrue(WorkmateIntent.needsContinuation("I will."));
        assertTrue(WorkmateIntent.needsContinuation("I'll: look at the module first"));
        assertFalse("a longer word that merely starts the same way is not a marker",
            WorkmateIntent.needsContinuation("Willingness to index the column decides the plan."));
    }

    @Test
    public void testANegatedPromiseIsADecisionNotAPlan()
    {
        // Review of #440, fifth round: a refusal looks exactly like an announcement and means
        // the opposite. Continuing it would ask Workmate to do what it just declined to do.
        assertFalse(WorkmateIntent.needsContinuation(
            "I will not edit generated files; change the source model instead."));
        assertFalse(WorkmateIntent.needsContinuation("I won't touch the infobase."));
        assertTrue("the affirmative form still announces work",
            WorkmateIntent.needsContinuation("I will check the module list."));
    }

    @Test
    public void testARussianRefusalBuiltFromTheVerbItselfIsNotAPlan()
    {
        // Review of #440, sixth round: Russian negates the future by putting the particle in
        // front of the very verb this list matches, so the refusal contained its own marker.
        assertFalse(WorkmateIntent.needsContinuation(
            "\u042F \u043D\u0435 \u043F\u0440\u043E\u0432\u0435\u0440\u044E \u0437\u0430\u043A\u0440\u044B\u0442\u0443\u044E \u0431\u0430\u0437\u0443; \u043F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u043F\u0440\u0430\u0432\u0430 \u0434\u043E\u0441\u0442\u0443\u043F\u0430.")); //$NON-NLS-1$
    }

    @Test
    public void testABarePresentTimeStatusIsNotAPlan()
    {
        // "Right now I am in debug mode" is a status, not an announcement of work.
        assertFalse(WorkmateIntent.needsContinuation(
            "\u0421\u0435\u0439\u0447\u0430\u0441 \u044F \u0432 \u0440\u0435\u0436\u0438\u043C\u0435 \u043E\u0442\u043B\u0430\u0434\u043A\u0438, \u043F\u043E\u044D\u0442\u043E\u043C\u0443 \u0442\u043E\u0447\u043A\u0430 \u043E\u0441\u0442\u0430\u043D\u043E\u0432\u0430 \u0430\u043A\u0442\u0438\u0432\u043D\u0430.")); //$NON-NLS-1$
    }

    @Test
    public void testMixedRefusalAndPromiseIsStillAPlan()
    {
        // Review of #440, seventh round: negation belongs to ITS occurrence, not to the whole
        // turn - the sentence refuses one thing and announces another, and the announcement wins.
        assertTrue(WorkmateIntent.needsContinuation(
            "I will not edit generated files; I will inspect the source model instead."));
    }

    @Test
    public void testAMarkerInsideAnotherWordIsNotAMarker()
    {
        // "api will" contains "i will": without a boundary BEFORE the match, a finished
        // technical answer was continued.
        assertFalse(WorkmateIntent.needsContinuation(
            "The API will return null when the project is closed."));
    }

    @Test
    public void testTheAnalyticFutureAnnouncesWorkButPolitenessDoesNot()
    {
        assertTrue(WorkmateIntent.needsContinuation("\u042F \u0431\u0443\u0434\u0443 \u0438\u0441\u043A\u0430\u0442\u044C \u0434\u043E\u043A\u0443\u043C\u0435\u043D\u0442\u0430\u0446\u0438\u044E \u043F\u043E \u044D\u0442\u043E\u043C\u0443 \u043E\u0431\u044A\u0435\u043A\u0442\u0443.")); //$NON-NLS-1$
        assertFalse("the bare auxiliary also opens finished statements",
            WorkmateIntent.needsContinuation("\u042F \u0431\u0443\u0434\u0443 \u0440\u0430\u0434 \u043F\u043E\u043C\u043E\u0447\u044C \u0441 \u044D\u0442\u0438\u043C \u0437\u0430\u043F\u0440\u043E\u0441\u043E\u043C.")); //$NON-NLS-1$
    }

    @Test
    public void testNotOnlyIntensifiesRatherThanNegates()
    {
        // Review of #440, eighth round: the correlative denies nothing - the sentence announces
        // MORE work, not less.
        assertTrue(WorkmateIntent.needsContinuation(
            "I will not only inspect the module, I will also fix the query."));
    }

    @Test
    public void testATypographicApostropheIsTheSameContraction()
    {
        // Review of #440, ninth round: models punctuate with the curly apostrophe, and an
        // ASCII-only marker silently accepted the plan as the answer.
        assertTrue(WorkmateIntent.needsContinuation(
            "I’ll search the documentation for the exact method list."));
    }

    @Test
    public void testTheDeclaredMarkerIsWhatDecidesFinality()
    {
        // The protocol this adapter adds to every request: an explicit end-of-answer marker
        // beats phrasing, in any language, which is what the phrase lists cannot promise.
        assertTrue(WorkmateFinality.declaresFinal("The table has 6 columns. " + WorkmateFinality.FINAL_MARKER));
        assertFalse(WorkmateFinality.declaresFinal("The table has 6 columns."));
        assertFalse(WorkmateFinality.declaresFinal(null));
    }

    @Test
    public void testTheMarkerNeverReachesTheCaller()
    {
        assertEquals("Done.", WorkmateFinality.stripFinalMarker("Done. " + WorkmateFinality.FINAL_MARKER));
        assertEquals("A\n\nB",
            WorkmateFinality.stripFinalMarker("A\n\nB\n" + WorkmateFinality.FINAL_MARKER));
        assertNull("a text that was ONLY the marker carries no answer",
            WorkmateFinality.stripFinalMarker(WorkmateFinality.FINAL_MARKER));
        assertNull(WorkmateFinality.stripFinalMarker(null));
    }

    @Test
    public void testAMentionedMarkerIsNotADeclaration()
    {
        // Review of #440: the protocol asks for the marker as the LAST line. A turn that only
        // talks about it - or quotes an earlier answer - has declared nothing.
        assertFalse(WorkmateFinality.declaresFinal(
            "I will add " + WorkmateFinality.FINAL_MARKER + " once the search is done."));
        assertTrue("trailing whitespace still ends the turn",
            WorkmateFinality.declaresFinal("Answer. " + WorkmateFinality.FINAL_MARKER + "  \n"));
    }

    @Test
    public void testStrippingSurvivesACharacterThatGrowsWhenLowercased()
    {
        // Review of #440: U+0130 lowercases to TWO chars, so an index taken from a lowercased
        // copy no longer points at the same place in the original - the answer got cut.
        String answer = "\u0130 answer";
        assertEquals(answer,
            WorkmateFinality.stripFinalMarker(answer + "\n" + WorkmateFinality.FINAL_MARKER));
    }

    @Test
    public void testALongAnswerIsTakenAtFaceValueEvenWithAMarkerInIt()
    {
        // THE guard against over-eagerness: a finished reference answer may well contain the word
        // the predicate keys on, and continuing would spend a round-trip re-asking for what the
        // caller already has.
        StringBuilder longAnswer = new StringBuilder("\u0422\u0430\u0431\u043B\u0438\u0446\u0430\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u0439 - \u044D\u0442\u043E \u0443\u043D\u0438\u0432\u0435\u0440\u0441\u0430\u043B\u044C\u043D\u0430\u044F \u043A\u043E\u043B\u043B\u0435\u043A\u0446\u0438\u044F \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u0439 \u043F\u043B\u0430\u0442\u0444\u043E\u0440\u043C\u044B 1\u0421:\u041F\u0440\u0435\u0434\u043F\u0440\u0438\u044F\u0442\u0438\u0435. \u041E\u043D\u0430 \u0445\u0440\u0430\u043D\u0438\u0442 \u0441\u0442\u0440\u043E\u043A\u0438 \u0438 \u043A\u043E\u043B\u043E\u043D\u043A\u0438, \u043A\u043E\u043B\u043E\u043D\u043A\u0438 \u0442\u0438\u043F\u0438\u0437\u0438\u0440\u0443\u044E\u0442\u0441\u044F \u0447\u0435\u0440\u0435\u0437 \u041E\u043F\u0438\u0441\u0430\u043D\u0438\u0435\u0422\u0438\u043F\u043E\u0432, \u0430 \u0441\u0442\u0440\u043E\u043A\u0438 \u0430\u0434\u0440\u0435\u0441\u0443\u044E\u0442\u0441\u044F \u043A\u0430\u043A \u043F\u043E \u0438\u043D\u0434\u0435\u043A\u0441\u0443, \u0442\u0430\u043A \u0438 \u043F\u043E \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u044E \u043A\u043E\u043B\u043E\u043D\u043A\u0438. "); //$NON-NLS-1$
        while (longAnswer.length() <= 400)
        {
            longAnswer.append("\u0422\u0430\u0431\u043B\u0438\u0446\u0430\u0417\u043D\u0430\u0447\u0435\u043D\u0438\u0439 - \u044D\u0442\u043E \u0443\u043D\u0438\u0432\u0435\u0440\u0441\u0430\u043B\u044C\u043D\u0430\u044F \u043A\u043E\u043B\u043B\u0435\u043A\u0446\u0438\u044F \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u0439 \u043F\u043B\u0430\u0442\u0444\u043E\u0440\u043C\u044B 1\u0421:\u041F\u0440\u0435\u0434\u043F\u0440\u0438\u044F\u0442\u0438\u0435. \u041E\u043D\u0430 \u0445\u0440\u0430\u043D\u0438\u0442 \u0441\u0442\u0440\u043E\u043A\u0438 \u0438 \u043A\u043E\u043B\u043E\u043D\u043A\u0438, \u043A\u043E\u043B\u043E\u043D\u043A\u0438 \u0442\u0438\u043F\u0438\u0437\u0438\u0440\u0443\u044E\u0442\u0441\u044F \u0447\u0435\u0440\u0435\u0437 \u041E\u043F\u0438\u0441\u0430\u043D\u0438\u0435\u0422\u0438\u043F\u043E\u0432, \u0430 \u0441\u0442\u0440\u043E\u043A\u0438 \u0430\u0434\u0440\u0435\u0441\u0443\u044E\u0442\u0441\u044F \u043A\u0430\u043A \u043F\u043E \u0438\u043D\u0434\u0435\u043A\u0441\u0443, \u0442\u0430\u043A \u0438 \u043F\u043E \u0437\u043D\u0430\u0447\u0435\u043D\u0438\u044E \u043A\u043E\u043B\u043E\u043D\u043A\u0438. "); //$NON-NLS-1$
        }
        longAnswer.append("\u0414\u0430\u043B\u044C\u0448\u0435 \u044F \u0432\u043E\u0441\u043F\u043E\u043B\u044C\u0437\u0443\u044E\u0441\u044C \u043F\u0440\u0438\u043C\u0435\u0440\u043E\u043C."); //$NON-NLS-1$
        assertFalse("a long answer is an answer, marker or not",
            WorkmateIntent.needsContinuation(longAnswer.toString()));
    }

    @Test
    public void testALineBreakDoesNotHideTheNegation()
    {
        // Review of #440: the scan skipped literal spaces only, so a refusal the model wrapped
        // onto the next line read as the announcement it denies - and was continued.
        assertFalse(WorkmateIntent.needsContinuation(
            "I will\nnot edit generated files; change the source model instead."));
        assertFalse(WorkmateIntent.needsContinuation(
            "\u042F \u043D\u0435\n\u043F\u0440\u043E\u0432\u0435\u0440\u044E \u0437\u0430\u043A\u0440\u044B\u0442\u0443\u044E \u0431\u0430\u0437\u0443; \u043F\u0440\u043E\u0432\u0435\u0440\u044C\u0442\u0435 \u043F\u0440\u0430\u0432\u0430 \u0434\u043E\u0441\u0442\u0443\u043F\u0430.")); //$NON-NLS-1$
        assertTrue("a wrapped affirmative is still an announcement",
            WorkmateIntent.needsContinuation("I will\ncheck the module list."));
    }

    @Test
    public void testOnlyTheTrailingMarkerIsProtocol()
    {
        // Review of #440: a marker the model WRITES ABOUT belongs to the answer. Deleting every
        // occurrence edited the text; only the last line is this adapter's bookkeeping.
        String answer = "End every final answer with " + WorkmateFinality.FINAL_MARKER
            + " on its own line.";
        assertEquals(answer,
            WorkmateFinality.stripFinalMarker(answer + "\n" + WorkmateFinality.FINAL_MARKER));
    }

    @Test
    public void testTheGoingToFutureIsAnAnnouncementToo()
    {
        // Review of #440: the phrase fallback knew "I will" but not the equally common
        // "I am going to", so that turn was accepted as a finished answer.
        assertTrue(WorkmateIntent.needsContinuation(
            "I\u2019m going to inspect the module and report back."));
        assertTrue(WorkmateIntent.needsContinuation(
            "I am going to search the documentation first."));
        assertFalse("bare \"going to\" is a preposition, not a promise",
            WorkmateIntent.needsContinuation(
                "The value going to the register is rounded to two places."));
    }

    @Test
    public void testTheFinalityInstructionCannotBeSwallowedByACodeFence()
    {
        // Review of #440: appended after a single space, the instruction landed on the same
        // line as a closing ``` and became part of the sample - so the marker was never asked
        // for. It must start on a line of its own.
        assertTrue("the instruction has to begin with a hard break",
            WorkmateFinality.FINALITY_INSTRUCTION.startsWith("\n\n"));
    }
}
