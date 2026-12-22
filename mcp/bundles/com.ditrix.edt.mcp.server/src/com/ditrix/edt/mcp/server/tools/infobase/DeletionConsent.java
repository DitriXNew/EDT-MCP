// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.infobase;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * The consent of one deletion: asked in the call for the target it resolved, spent by the call's job only on that same
 * target. The job resolves the target again, because the bindings lock is not held between the two.
 */
final class DeletionConsent
{
    private Target granted;

    /**
     * What is about to be removed.
     *
     * @param name the display name shown to the person
     * @param subtitle what the removal does, shown to the person
     * @param identity what makes the target the same one when it is resolved again
     */
    record Target(String name, String subtitle, List<Object> identity)
    {
    }

    /** Stands between the last check of a deletion and its first removal. */
    interface Gate
    {
        /**
         * @param target the resolved target
         * @return {@code null} to remove it now, otherwise the answer
         */
        String pass(Target target);

        /** @return whether the slow reads only a removal needs come before this gate */
        default boolean measures()
        {
            return true;
        }
    }

    /**
     * The call's gate: asks, remembers the granted target and removes nothing.
     *
     * @param prompt asks the person; {@code null} when allowed, otherwise the refusal
     * @return the gate
     */
    Gate ask(Function<Target, String> prompt)
    {
        return new Gate()
        {
            @Override
            public String pass(Target target)
            {
                String declined = prompt.apply(target);
                if (declined != null)
                {
                    return declined;
                }
                granted = target;
                return ToolResult.error("Consented; the removal runs in the call's job.").toJson(); //$NON-NLS-1$
            }

            @Override
            public boolean measures()
            {
                // The question does not depend on them; the job makes them right before the removal.
                return false;
            }
        };
    }

    /** @return whether the call's gate was passed */
    boolean isGranted()
    {
        return granted != null;
    }

    /**
     * The job's gate: lets only the consented target through, and only while the job was not cancelled.
     *
     * @param commit asked right before the first removal; {@code false} removes nothing
     * @return the gate
     */
    Gate spend(BooleanSupplier commit)
    {
        return target -> {
            if (!target.equals(granted))
            {
                return ToolResult.error("'" + granted.name() + "' changed after its deletion was confirmed; request a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "new preview. Nothing was deleted.").toJson(); //$NON-NLS-1$
            }
            return commit.getAsBoolean() ? null
                : ToolResult.error(McpConstants.NOTHING_RAN).toJson();
        };
    }
}
