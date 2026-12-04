/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;

/** Real detached model objects prove original/adopted target availability uses the same rules. */
public class BslReferenceTargetsTest
{
    @Test
    public void missingTargetIsIncomplete()
    {
        assertFalse(BslReferenceTargets.resolve(null).complete());
    }

    @Test
    public void missingOriginalProducedTypesRetainsObjectUriAndReportsIncomplete()
    {
        Catalog object = catalog();
        assertNull(object.getProducedTypes());
        var result = BslReferenceTargets.resolve((IBmObject)object);
        assertFalse(result.complete());
        assertEquals("produced types are unavailable", result.failureReason()); //$NON-NLS-1$
        assertEquals(List.of(EcoreUtil.getURI(object)), result.targetURIs());
    }

    @Test
    public void classWithoutProducedTypesIsComplete()
    {
        MdObject module = MdClassFactory.eINSTANCE.createCommonModule();
        attach(module);
        var result = BslReferenceTargets.resolve((IBmObject)module);
        assertTrue(result.complete());
        assertEquals(List.of(EcoreUtil.getURI(module)), result.targetURIs());
    }

    @Test
    public void unavailableTypeSlotDoesNotDiscardOtherResolvedTargets()
    {
        Catalog object = catalog();
        object.setProducedTypes(MdTypeFactory.eINSTANCE.createCatalogTypes());
        var valid = MdTypeFactory.eINSTANCE.createMdRefType();
        valid.setType(McoreFactory.eINSTANCE.createType());
        object.getProducedTypes().setRefType(valid);
        object.getProducedTypes().setObjectType(MdTypeFactory.eINSTANCE.createMdObjectType());
        var result = BslReferenceTargets.resolve((IBmObject)object);
        assertFalse(result.complete());
        assertEquals("a produced type is unavailable", result.failureReason()); //$NON-NLS-1$
        assertEquals(List.of(EcoreUtil.getURI(object), EcoreUtil.getURI(valid)), result.targetURIs());
    }

    @Test
    public void unavailableTypeSetIsIncomplete()
    {
        var object = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
        attach(object);
        object.setProducedTypes(MdTypeFactory.eINSTANCE.createChartOfCharacteristicTypesTypes());
        object.getProducedTypes().setContainerType(MdTypeFactory.eINSTANCE.createMdContainerType());
        var result = BslReferenceTargets.resolve((IBmObject)object);
        assertFalse(result.complete());
        assertEquals("a produced type set is unavailable", result.failureReason()); //$NON-NLS-1$
    }

    @Test
    public void completeTargetsPreserveDescriptionUrisRatherThanReplacingThemWithTypeItems()
    {
        Catalog object = catalog();
        object.setName("Номенклатура"); //$NON-NLS-1$
        object.setProducedTypes(MdTypeFactory.eINSTANCE.createCatalogTypes());
        var holder = MdTypeFactory.eINSTANCE.createMdRefType();
        holder.setType(McoreFactory.eINSTANCE.createType());
        object.getProducedTypes().setRefType(holder);
        var result = BslReferenceTargets.resolve((IBmObject)object);
        assertTrue(result.complete());
        assertEquals(List.of(EcoreUtil.getURI(object), EcoreUtil.getURI(holder)), result.targetURIs());
        assertFalse(result.targetURIs().contains(EcoreUtil.getURI(holder.getType())));
        var adopted = AdoptedReferenceTargets.resolveTargetForAdoptedOwner((IBmObject)catalog(), object);
        assertEquals(result.targetURIs(), adopted.getTargetURIs());
        assertEquals(result.complete(), adopted.isComplete());
    }

    private static Catalog catalog()
    {
        Catalog object = MdClassFactory.eINSTANCE.createCatalog();
        attach(object);
        return object;
    }

    private static void attach(EObject object)
    {
        new ResourceImpl(URI.createURI("bm:/test")).getContents().add(object); //$NON-NLS-1$
    }
}
