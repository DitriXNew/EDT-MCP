/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import java.util.List;

/** Real shared-service results for tool adapter tests. */
public final class QueryValidationFixture
{
    private QueryValidationFixture() { }

    public static QueryValidationService.Result result(boolean dcsMode, QueryValidationService.Problem... issues)
    {
        return new QueryValidationService.Result(dcsMode, List.of(issues), List.of(), null);
    }

    /** One resolved source with a computed field; an ERROR issue makes it INVALID, otherwise VALID. */
    public static QueryValidationService.Result withField(boolean invalid)
    {
        var source = new QueryValidationService.Source(null, "Catalog.Items", null,
            List.of(java.util.Map.of("name", "Ref")), null);
        List<QueryValidationService.Problem> issues = invalid ? List.of(
            new QueryValidationService.Problem("ERROR", "bad", 1, 1, -1, "validator", null, false)) : List.of();
        return new QueryValidationService.Result(false, issues, List.of(source), null);
    }

    public static QueryValidationService.Result unavailable(boolean dcsMode)
    {
        return QueryValidationService.Result.unavailable(dcsMode, "Wait for project loading and retry validate_query.");
    }
}
