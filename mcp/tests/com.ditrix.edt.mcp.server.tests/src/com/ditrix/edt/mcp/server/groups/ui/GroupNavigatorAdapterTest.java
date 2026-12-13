// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.groups.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com.ditrix.edt.mcp.server.groups.model.Group;
import com.ditrix.edt.mcp.server.navigator.NavigatorFolder;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;

public class GroupNavigatorAdapterTest
{
    @Test
    public void folderReportsCurrentMembersWithoutResolvingModelObjects()
    {
        IProject project = mock(IProject.class);
        Group group = new Group("Favorites", "Catalogs");
        NavigatorFolder folder = new GroupNavigatorAdapter(group, project, null);

        assertSame(project, NavigatorObjects.extractProjectFromElement(folder));
        assertEquals(List.of(), folder.getChildFqns());
        group.setChildren(List.of("Catalog.One", "Catalog.Two"));
        assertEquals(List.of("Catalog.One", "Catalog.Two"), folder.getChildFqns());
        group.setChildren(List.of("Catalog.Two"));
        assertEquals(List.of("Catalog.Two"), folder.getChildFqns());
    }
}
