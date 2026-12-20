/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.moxel.Format;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;

/** The content copy of an adopted-template clone: what the destination's adopted content ends up holding. */
public class CloneTemplateContentTest
{
    private static final MoxelFactory F = MoxelFactory.eINSTANCE;
    private static final String SOURCE = "source-ns"; //$NON-NLS-1$
    private static final String TARGET = "target-ns"; //$NON-NLS-1$

    /** The target keeps its identity, loses its own content and gets a copy of the source's, base sheet included. */
    @Test
    public void theTargetGetsACopyOfEverythingAndKeepsItsIdentity()
    {
        SpreadsheetDocument source = document(7);
        SpreadsheetDocument base = document(3);
        source.setBaseSheet(base);
        SpreadsheetDocument target = document(1);
        target.getFormats().add(F.createFormat());

        CloneTemplateContent.replace(source, target, value -> {
            throw new AssertionError("nothing in the source leaves its tree: " + value); //$NON-NLS-1$
        });

        assertEquals(7, target.getHeight());
        assertEquals(1, target.getFormats().size());
        assertNotSame(source.getFormats().get(0), target.getFormats().get(0));
        assertEquals(3, target.getBaseSheet().getHeight());
        assertNotSame(base, target.getBaseSheet());
        assertSame("the source keeps its base sheet", base, source.getBaseSheet()); //$NON-NLS-1$
        assertNotSame(source.getColumns(), target.getColumns());
        assertTrue("a reference inside the tree names the copy", //$NON-NLS-1$
            target.getAllColumns().contains(target.getColumns()));
    }

    /** A source feature that is unset leaves the target's feature unset, not the value the target had before. */
    @Test
    public void aFeatureTheSourceDoesNotSetIsClearedInTheTarget()
    {
        SpreadsheetDocument source = document(2);
        SpreadsheetDocument target = document(5);
        target.setBaseSheet(document(9));

        CloneTemplateContent.replace(source, target, value -> value);

        assertNull(target.getBaseSheet());
        assertEquals(2, target.getHeight());
    }

    /** A reference out of the content goes through the mapping; the source keeps its own reference. */
    @Test
    public void aReferenceOutOfTheContentIsMapped()
    {
        SpreadsheetDocument source = document(1);
        TypeItem sourceType = McoreFactory.eINSTANCE.createType();
        TypeItem targetType = McoreFactory.eINSTANCE.createType();
        Format format = source.getFormats().get(0);
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(sourceType);
        format.setValueType(description);
        SpreadsheetDocument target = document(1);

        CloneTemplateContent.replace(source, target, value -> value == sourceType ? targetType : value);

        assertSame(targetType, target.getFormats().get(0).getValueType().getTypes().get(0));
        assertSame(sourceType, description.getTypes().get(0));
    }

    /** A mapping that refuses stops the copy. */
    @Test
    public void aRefusedReferenceStopsTheCopy()
    {
        SpreadsheetDocument source = document(1);
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(McoreFactory.eINSTANCE.createType());
        source.getFormats().get(0).setValueType(description);

        assertThrows(IllegalStateException.class, () -> CloneTemplateContent.replace(source, document(1), value -> {
            throw new IllegalStateException("missing"); //$NON-NLS-1$
        }));
    }

    /** Only an address in the source project moves; the base and platform values stay where they are. */
    @Test
    public void onlyAReferenceIntoTheSourceProjectMoves()
    {
        URI own = BmUriUtil.createTopBmObjectUri(SOURCE, "StyleItem.Accent"); //$NON-NLS-1$
        URI member = BmUriUtil.createContainedBmObjectUri(SOURCE, "Catalog.Items", "/producedTypes/refType"); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(BmUriUtil.createTopBmObjectUri(TARGET, "StyleItem.Accent"), //$NON-NLS-1$
            CloneTemplateContent.moved(own, SOURCE, TARGET));
        assertEquals(BmUriUtil.createContainedBmObjectUri(TARGET, "Catalog.Items", "/producedTypes/refType"), //$NON-NLS-1$ //$NON-NLS-2$
            CloneTemplateContent.moved(member, SOURCE, TARGET));
        assertNull(CloneTemplateContent.moved(BmUriUtil.createTopBmObjectUri("base-ns", "StyleItem.Accent"), //$NON-NLS-1$ //$NON-NLS-2$
            SOURCE, TARGET));
        assertNull(CloneTemplateContent.moved(URI.createURI("platform:/types#String"), SOURCE, TARGET)); //$NON-NLS-1$
    }

    /** A source-project reference the destination cannot resolve is reported by its address; others are not. */
    @Test
    public void aReferenceTheDestinationLacksIsMissing()
    {
        URI lacking = BmUriUtil.createTopBmObjectUri(SOURCE, "CommonPicture.Logo"); //$NON-NLS-1$
        URI present = BmUriUtil.createTopBmObjectUri(SOURCE, "StyleItem.Accent"); //$NON-NLS-1$
        URI base = BmUriUtil.createTopBmObjectUri("base-ns", "Catalog.Items"); //$NON-NLS-1$ //$NON-NLS-2$
        SpreadsheetDocument source = document(1);
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(proxy(lacking));
        description.getTypes().add(proxy(present));
        description.getTypes().add(proxy(base));
        source.getFormats().get(0).setValueType(description);
        Map<URI, EObject> destination = Map.of(CloneTemplateContent.moved(present, SOURCE, TARGET),
            McoreFactory.eINSTANCE.createType());

        List<String> missing = CloneTemplateContent.missing(source, SOURCE, TARGET, destination::get);

        assertEquals(List.of("CommonPicture.Logo"), missing); //$NON-NLS-1$
    }

    private static TypeItem proxy(URI uri)
    {
        TypeItem type = McoreFactory.eINSTANCE.createType();
        ((InternalEObject)type).eSetProxyURI(uri);
        assertTrue(type.eIsProxy());
        return type;
    }

    private static SpreadsheetDocument document(int height)
    {
        SpreadsheetDocument document = F.createSpreadsheetDocument();
        document.setHeight(height);
        var columns = F.createColumns();
        document.getAllColumns().add(columns);
        document.setColumns(columns);
        document.getFormats().add(F.createFormat());
        return document;
    }
}
