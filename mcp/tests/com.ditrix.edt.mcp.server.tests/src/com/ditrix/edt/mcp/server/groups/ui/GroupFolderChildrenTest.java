// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.groups.ui;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.groups.model.Group;

public class GroupFolderChildrenTest
{
    @Test
    public void aGroupWhoseParentGroupIsMissingIsListedAtTheCollectionRoot()
    {
        // groups.yaml edited by hand: Exchange sits under a Server group that no longer exists, and
        // its objects were shown nowhere. Reports sits under an existing group and stays there.
        Group top = new Group("Top", "CommonModules");
        Group reports = new Group("Reports", "CommonModules/Top");
        Group orphan = new Group("Exchange", "CommonModules/Server");
        Group elsewhere = new Group("Other", "Catalogs/Server");
        IProject project = mock(IProject.class);
        IGroupService service = mock(IGroupService.class);
        when(service.getGroupsAtPath(project, "CommonModules")).thenReturn(List.of(top));
        when(service.getAllGroups(project)).thenReturn(List.of(top, reports, orphan, elsewhere));

        assertEquals(List.of(top, orphan), GroupFolderChildren.rootGroups(service, project, "CommonModules"));
    }
}
