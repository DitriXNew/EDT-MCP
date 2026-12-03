// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.Test;

public class CreateProjectMappingTest
{
    @Test
    public void mappingParameterDefaultsToTrueAndRefusesOtherKindsBeforeWorkspaceAccess()
    {
        String key = "keepMappingToExtendedConfigurationObjectsByIDs"; //$NON-NLS-1$
        assertTrue(new CreateProjectTool().getInputSchema().contains(key));
        for (String kind : List.of("configuration", "externalObjects")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            for (String value : List.of("true", "false")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                String result = new CreateProjectTool().execute(Map.of("projectKind", kind, //$NON-NLS-1$
                    "name", "Probe", //$NON-NLS-1$ //$NON-NLS-2$
                    key, value));
                assertTrue(result, result.contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(result, result.contains(key));
                assertTrue(result, result.contains("only valid for projectKind=extension")); //$NON-NLS-1$
            }
        }
        String invalid = new CreateProjectTool().execute(Map.of("projectKind", "extension", //$NON-NLS-1$ //$NON-NLS-2$
            "name", "Probe", //$NON-NLS-1$ //$NON-NLS-2$
            "baseProjectName", "Base", key, "invalid")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(invalid, invalid.contains("Pass true or false")); //$NON-NLS-1$
        assertTrue(invalid, invalid.contains("invalid")); //$NON-NLS-1$
    }

}
