/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.groups.handlers;

import static org.junit.Assert.assertEquals;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.groups.model.Group;

/** Tests for the confirmation text of {@link DeleteGroupHandler}. */
public class DeleteGroupHandlerTest
{
    @Test
    public void theConfirmationCountsNestedGroupsAndTheirObjects()
    {
        Group server = new Group("Server", "CommonModules"); //$NON-NLS-1$ //$NON-NLS-2$
        server.addChild("CommonModule.A"); //$NON-NLS-1$
        Group exchange = new Group("Exchange", "CommonModules/Server"); //$NON-NLS-1$ //$NON-NLS-2$
        exchange.addChild("CommonModule.B"); //$NON-NLS-1$
        exchange.addChild("CommonModule.C"); //$NON-NLS-1$

        assertEquals("Are you sure you want to delete the group 'Server'?" //$NON-NLS-1$
            + "\n\n1 nested group(s) will be deleted with it." //$NON-NLS-1$
            + "\n\n3 object(s) will return to their original location.", //$NON-NLS-1$
            DeleteGroupHandler.confirmation(server, List.of(server, exchange)));
    }

    @Test
    public void aGroupWithoutNestedGroupsKeepsTheShortConfirmation()
    {
        Group group = new Group("Server", "CommonModules"); //$NON-NLS-1$ //$NON-NLS-2$
        group.addChild("CommonModule.A"); //$NON-NLS-1$

        assertEquals("Are you sure you want to delete the group 'Server'?" //$NON-NLS-1$
            + "\n\n1 object(s) will return to their original location.", //$NON-NLS-1$
            DeleteGroupHandler.confirmation(group, List.of(group)));
    }
}
