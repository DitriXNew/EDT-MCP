// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** The batch consent grant is bound only around one step and covers only its own tool (#582). */
public class BatchConsentGrantTest
{
    private static final BatchConsentGrant GRANT = new BatchConsentGrant("b1", "hash", "delete_metadata");

    @Test
    public void noScopeMeansNoGrant()
    {
        assertNull(BatchConsentGrant.coveringOrNull("delete_metadata"));
    }

    @Test
    public void grantCoversExactlyItsToolAndOnlyInsideTheRun()
    {
        BatchConsentGrant[] seen = new BatchConsentGrant[2];
        BatchConsentGrant.runWith(GRANT, () -> {
            seen[0] = BatchConsentGrant.coveringOrNull("delete_metadata");
            seen[1] = BatchConsentGrant.coveringOrNull("modify_metadata");
        });
        assertNotNull(seen[0]);
        assertNull("another tool falls through to the normal gate", seen[1]);
        assertNull("the binding is gone after the run", BatchConsentGrant.coveringOrNull("delete_metadata"));
    }

    @Test
    public void bindingIsRestoredEvenWhenTheWorkThrows()
    {
        try
        {
            BatchConsentGrant.runWith(GRANT, () -> {
                throw new IllegalStateException("boom");
            });
        }
        catch (IllegalStateException expected)
        {
            // expected
        }
        assertNull(BatchConsentGrant.coveringOrNull("delete_metadata"));
    }

    @Test
    public void aNullGrantBindsNothing()
    {
        BatchConsentGrant[] seen = new BatchConsentGrant[1];
        BatchConsentGrant.runWith(null, () -> seen[0] = BatchConsentGrant.coveringOrNull("delete_metadata"));
        assertNull(seen[0]);
    }
}
