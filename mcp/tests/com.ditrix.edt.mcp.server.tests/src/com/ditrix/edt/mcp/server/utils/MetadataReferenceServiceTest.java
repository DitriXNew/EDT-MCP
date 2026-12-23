/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.BasicEList;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmCrossReference;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.rights.model.ObjectRight;
import com._1c.g5.v8.dt.rights.model.ObjectRights;
import com._1c.g5.v8.dt.rights.model.Right;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;

/**
 * Tests the project qualification of BSL reference rows. An ADOPTED copy in an extension keeps the
 * base module's relative path, so once a search widens its target set to adopted copies, a base row
 * and an extension row can share the whole deduplication key (relative path plus line) and silently
 * merge - and even with different lines they would render as one module.
 */
public class MetadataReferenceServiceTest
{
    @Test
    public void bslRowsNameTheModuleByItsAddressAndForeignProjectsInParentheses()
    {
        assertEquals("CommonModule.Calc Module", //$NON-NLS-1$
            MetadataReferenceService.bslModuleLabel("CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertEquals("Document.\u0417\u0430\u043a\u0430\u0437 ObjectModule", MetadataReferenceService.bslModuleLabel( //$NON-NLS-1$
            "Documents/\u0417\u0430\u043a\u0430\u0437/ObjectModule.bsl")); //$NON-NLS-1$
        assertEquals("CommonModule.Calc Module (project Base.tests)", //$NON-NLS-1$
            MetadataReferenceService.bslModuleLabel("Base.tests/CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertEquals("Configuration", MetadataReferenceService.bslModuleLabel("Configuration")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void projectNameIsTakenFromAPlatformResourcePath()
    {
        assertEquals("Base.tests", MetadataReferenceService.extractProjectName( //$NON-NLS-1$
            "/Base.tests/src/CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertEquals("Base", MetadataReferenceService.extractProjectName( //$NON-NLS-1$
            "/Base/src/CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void pathWithoutAProjectSegmentYieldsNoName()
    {
        assertNull(MetadataReferenceService.extractProjectName(null));
        assertNull(MetadataReferenceService.extractProjectName(
            "CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
        assertNull(MetadataReferenceService.extractProjectName(
            "/src/CommonModules/Calc/Module.bsl")); //$NON-NLS-1$
    }

    @Test
    public void aRowFromTheSearchedProjectIsNotQualified()
    {
        assertEquals("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            MetadataReferenceService.qualifyWithProject("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
                "Base", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void aRowFromAnotherProjectKeepsThatProjectInItsIdentity()
    {
        // Same relative path and the same line in both projects: without the prefix these two share
        // the entire deduplication key and one of them disappears.
        assertEquals("Base.tests/CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            MetadataReferenceService.qualifyWithProject("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
                "Base.tests", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnknownProjectLeavesTheRowUnchanged()
    {
        assertEquals("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            MetadataReferenceService.qualifyWithProject("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
                null, "Base")); //$NON-NLS-1$
        assertEquals("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            MetadataReferenceService.qualifyWithProject("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
                "Base.tests", null)); //$NON-NLS-1$
    }

    /**
     * Deduplication keys on the IDENTITY path, not on what is displayed. Two different resources can
     * reduce to the same friendly module path - an adopted copy keeps the base module's relative path,
     * and a URI with no {@code /src/} segment is shortened to its last three segments - so keying on
     * the display path silently drops real references.
     */
    @Test
    public void aBslReferenceCarriesItsFullResourceIdentity()
    {
        MetadataReferenceService.ReferenceInfo ref = new MetadataReferenceService.ReferenceInfo(
            "BSL modules", "CommonModules/Calc/Module.bsl", 68, //$NON-NLS-1$ //$NON-NLS-2$
            "/Base.tests/src/CommonModules/Calc/Module.bsl"); //$NON-NLS-1$

        assertEquals("CommonModules/Calc/Module.bsl", ref.sourcePath); //$NON-NLS-1$
        assertEquals("/Base.tests/src/CommonModules/Calc/Module.bsl", ref.identityPath); //$NON-NLS-1$
    }

    /** With nothing better to key on, identity falls back to the displayed path. */
    @Test
    public void identityFallsBackToTheDisplayedPath()
    {
        assertEquals("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            new MetadataReferenceService.ReferenceInfo("BSL modules", //$NON-NLS-1$
                "CommonModules/Calc/Module.bsl", 68).identityPath); //$NON-NLS-1$
        assertEquals("CommonModules/Calc/Module.bsl", //$NON-NLS-1$
            new MetadataReferenceService.ReferenceInfo("BSL modules", //$NON-NLS-1$
                "CommonModules/Calc/Module.bsl", 68, null).identityPath); //$NON-NLS-1$
        assertEquals("Configuration - Common modules", //$NON-NLS-1$
            new MetadataReferenceService.ReferenceInfo("Metadata", //$NON-NLS-1$
                "Configuration - Common modules", "commonModules", null).identityPath); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anUnknownTypeTokenIsNamedNotReportedAsAMissingObject()
    {
        for (String fqn : new String[] {"NotAType.Whatever", "\u041D\u0435\u0422\u0438\u043F.\u0427\u0442\u043E\u0442\u043E", "NotAType.X.Attribute.Y"}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String message = MetadataReferenceService.notFoundMessage(fqn);
            assertEquals("Cannot resolve objectFqn '" + fqn + "'. " + MetadataTypeUtils.unknownTypeTokenReason(fqn) + ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                message);
            assertFalse(message, message.contains("Object not found")); //$NON-NLS-1$
        }
        assertEquals("Object not found: Catalog.Missing", MetadataReferenceService.notFoundMessage("Catalog.Missing")); //$NON-NLS-1$ //$NON-NLS-2$
        // \u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u0438 = the Russian plural of Catalog
        assertEquals("Object not found: \u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u0438.Missing", //$NON-NLS-1$
            MetadataReferenceService.notFoundMessage("\u0421\u043F\u0440\u0430\u0432\u043E\u0447\u043D\u0438\u043A\u0438.Missing")); //$NON-NLS-1$
        assertTrue(MetadataReferenceService.notFoundMessage("Catalog.X.Attribute.Y") //$NON-NLS-1$
            .contains("find_references only supports top-level metadata objects")); //$NON-NLS-1$
    }

    /** A role's row names the rights it allows and denies on the object; a right left at its default is not named. */
    @Test
    public void aRoleRowNamesTheRightsItSetsOnTheObject()
    {
        ObjectRights rights = mock(ObjectRights.class, withSettings().extraInterfaces(IBmObject.class));
        when(rights.eClass()).thenReturn(RightsFactory.eINSTANCE.createObjectRights().eClass());
        when(((IBmObject)rights).bmIsTop()).thenReturn(true);
        when(((IBmObject)rights).bmGetFqn()).thenReturn("Role.SalesManager"); //$NON-NLS-1$
        ObjectRight read = right("Read", RightValue.SET); //$NON-NLS-1$
        read.getRestrictionsByCondition().add(RightsFactory.eINSTANCE.createRls());
        when(rights.getRights()).thenReturn(new BasicEList<>(List.of(read, right("View", RightValue.SET), //$NON-NLS-1$
            right("Insert", RightValue.PROVIDED), right("Delete", RightValue.UNSET)))); //$NON-NLS-1$ //$NON-NLS-2$
        IBmCrossReference reference = mock(IBmCrossReference.class);
        when(reference.getObject()).thenReturn((IBmObject)rights);
        IBmObject target = mock(IBmObject.class, withSettings().extraInterfaces(InternalEObject.class));
        when(target.eClass()).thenReturn(EcorePackage.Literals.EOBJECT);
        IBmEngine engine = mock(IBmEngine.class);
        when(engine.getBackReferences(target)).thenReturn(List.of(reference));
        IBmModel model = mock(IBmModel.class);
        when(model.getEngine()).thenReturn(engine);
        ReferenceCollector collector = new ReferenceCollector(mock(IProject.class), model, target, 10,
            ReferenceSearchBound.of(10, 1000, () -> 0L));
        collector.scope = MetadataReferenceService.Scope.METADATA;
        collector.collect(() -> null, project -> null);

        String report = MetadataReferenceService.formatOutput("Catalog.Products", collector); //$NON-NLS-1$
        assertTrue(report, report.contains("- Role.SalesManager - rights: Read (RLS), View; denied: Delete\n")); //$NON-NLS-1$
    }

    private static ObjectRight right(String name, RightValue value)
    {
        Right right = RightsFactory.eINSTANCE.createRight();
        right.setName(name);
        ObjectRight objectRight = RightsFactory.eINSTANCE.createObjectRight();
        objectRight.setRight(right);
        objectRight.setValue(value);
        return objectRight;
    }
}
