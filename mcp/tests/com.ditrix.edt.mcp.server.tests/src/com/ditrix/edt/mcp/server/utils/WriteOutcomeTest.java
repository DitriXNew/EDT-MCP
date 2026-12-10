// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.WriteOutcome.Kind;

/** The classification matrix of a finished write answer (#582). */
public class WriteOutcomeTest
{
    @Test
    public void successIsApplied()
    {
        assertEquals(Kind.APPLIED, WriteOutcome.classify("{\"success\":true,\"action\":\"created\"}"));
    }

    @Test
    public void persistedFalseIsAppliedNotPersisted()
    {
        assertEquals(Kind.APPLIED_NOT_PERSISTED, WriteOutcome.classify("{\"success\":true,\"persisted\":false}"));
    }

    @Test
    public void failureWithMutationEvidenceIsUnknown()
    {
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("{\"success\":false,\"mutationCommitted\":true}"));
        assertEquals(Kind.OUTCOME_UNKNOWN,
            WriteOutcome.classify("{\"success\":false,\"mutationOutcomeUnknown\":true}"));
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("{\"success\":false,\"committed\":true}"));
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("{\"success\":false,\"applied\":[1]}"));
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("{\"success\":false,\"possibleApplied\":[2]}"));
    }

    @Test
    public void plainFailureIsNotApplied()
    {
        assertEquals(Kind.NOT_APPLIED, WriteOutcome.classify("{\"success\":false,\"error\":\"no\"}"));
        assertEquals(Kind.NOT_APPLIED,
            WriteOutcome.classify("{\"success\":false,\"applied\":[],\"mutationCommitted\":false}"));
    }

    @Test
    public void anAnswerThatIsNotJsonObjectIsUnknown()
    {
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("not json"));
        assertEquals(Kind.OUTCOME_UNKNOWN, WriteOutcome.classify("[1]"));
    }
}
