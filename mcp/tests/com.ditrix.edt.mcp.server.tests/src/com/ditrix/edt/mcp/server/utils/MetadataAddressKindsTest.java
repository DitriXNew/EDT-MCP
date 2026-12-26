/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/** The model-free judgement of type and kind tokens; the address families are covered by MetadataChangeBatchTest. */
public class MetadataAddressKindsTest
{
    @Test
    public void testTheRefusalNamesTheOwnerTheTokenAndTheKindsItHas()
    {
        assertEquals("'CatalogTabularSection 'T' has no 'Field' members. It accepts: Attribute. A form is addressed "
            + "separately as 'Catalog.A.TabularSection.T.Form.<Name>'; see get_metadata_details for what this object "
            + "already has.", MetadataAddressKinds.refusal("Catalog.A.TabularSection.T.Field.B"));
        assertNull(MetadataAddressKinds.refusal("Catalog"));
        assertNull(MetadataAddressKinds.refusal(null));
    }

    /**
     * The walk follows the DECLARED element type of each member collection. It would refuse a real address if a
     * subclass of that type had member kinds of its own.
     */
    @Test
    public void testNoSubclassOfAMemberTypeAddsAMemberKind()
    {
        int collections = 0;
        for (EClassifier classifier : MdClassPackage.eINSTANCE.getEClassifiers())
        {
            for (String token : MetadataNodeResolver.childFeatureByToken().keySet())
            {
                EReference members = classifier instanceof EClass owner
                    ? MetadataNodeResolver.childFeature(owner, token) : null;
                if (members == null)
                {
                    continue;
                }
                collections++;
                List<String> declared = MetadataNodeResolver.childKindsOfType(members.getEReferenceType());
                for (EClassifier candidate : MdClassPackage.eINSTANCE.getEClassifiers())
                {
                    if (candidate instanceof EClass type && members.getEReferenceType().isSuperTypeOf(type))
                    {
                        assertEquals(classifier.getName() + "." + token + " holds " + type.getName(), declared,
                            MetadataNodeResolver.childKindsOfType(type));
                    }
                }
            }
        }
        assertTrue("the walk must see the catalogue", collections > 100);
    }
}
