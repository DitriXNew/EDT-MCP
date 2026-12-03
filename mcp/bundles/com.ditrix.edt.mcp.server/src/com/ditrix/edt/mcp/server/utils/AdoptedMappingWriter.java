// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

/** Confirms the entire plan before the first write, inside one rollback-capable boundary. */
public final class AdoptedMappingWriter
{
    /** The task body ended, but EDT did not return a confirmed commit or rollback. */
    public static final class UncertainWriteException extends IllegalStateException
    {
        private static final long serialVersionUID = 1L;

        public UncertainWriteException(Throwable cause)
        {
            super("EDT failed after the mapping task body ended; inspect the project before retrying.", //$NON-NLS-1$
                cause);
        }
    }

    public interface Environment
    {
        void write(Runnable work);

        AdoptedMappingPlan replan();

        void apply(AdoptedMappingPlan.Row row);
    }

    private AdoptedMappingWriter()
    {
    }

    public static void apply(Environment environment, AdoptedMappingPlan expected)
    {
        environment.write(() -> confirmAndApply(environment, expected));
    }

    private static void confirmAndApply(Environment environment, AdoptedMappingPlan expected)
    {
        AdoptedMappingPlan current = environment.replan();
        if (!expected.contentHash().equals(current.contentHash()))
        {
            throw new IllegalStateException("The plan changed since the preview; call without confirm " //$NON-NLS-1$
                + "to see the current plan."); //$NON-NLS-1$
        }
        for (AdoptedMappingPlan.Row row : current.rows())
        {
            if (row.changes())
            {
                environment.apply(row);
            }
        }
    }

    /** Mandatory readback: a failed or missing observation is never counted as a verified write. */
    public static void verify(AdoptedMappingPlan plan, Supplier<AdoptedMappingPlan> readback)
    {
        AdoptedMappingPlan observed = readback.get();
        if (observed == null || !plan.context().equals(observed.context()))
        {
            throw new IllegalStateException("The base or project settings changed during the call; " //$NON-NLS-1$
                + "preview again."); //$NON-NLS-1$
        }
        for (AdoptedMappingPlan.Row written : plan.rows())
        {
            if (!written.changes())
            {
                continue;
            }
            AdoptedMappingPlan.Row found = observed.rows().stream()
                .filter(row -> row.ref().fqn().equals(written.ref().fqn())).findFirst().orElse(null);
            if (found == null || !written.to().equals(found.ref().state())
                || AdoptedMappingPlan.RELINK.equals(plan.operation())
                    && !written.baseUuid().equals(found.ref().rawLink()))
            {
                throw new IllegalStateException("Mapping readback failed for '" + written.ref().fqn() //$NON-NLS-1$
                    + "'; inspect get_metadata_details and preview again before retrying."); //$NON-NLS-1$
            }
        }
    }
}
