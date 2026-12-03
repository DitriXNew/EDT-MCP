/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;

import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypePackage;
import org.junit.Test;

public class MetadataCloneIdentityTest
{
    /** A new derived/composed identity must be audited before a platform upgrade can pass. */
    @Test
    public void allCollectionIdentitiesInTheReferencedModelPackagesAreAccountedFor() throws Exception
    {
        Set<String> names = new TreeSet<>();
        Set<EPackage> seen = new LinkedHashSet<>();
        var pending = new ArrayDeque<EPackage>(List.of(McorePackage.eINSTANCE, MdClassPackage.eINSTANCE,
            MdTypePackage.eINSTANCE, FormPackage.eINSTANCE));
        for (String external : List.of("com._1c.g5.v8.dt.rights.model.RightsPackage",
            "com._1c.g5.v8.dt.style.model.StylePackage", "com._1c.g5.v8.dt.htmldocument.model.HtmlDocumentPackage"))
            pending.add((EPackage)Class.forName(external).getField("eINSTANCE").get(null));
        while (!pending.isEmpty())
        {
            EPackage pack = pending.remove();
            if (!seen.add(pack)) continue;
            for (var classifier : pack.getEClassifiers())
            {
                if (!(classifier instanceof EClass type)) continue;
                for (var ref : type.getEReferences())
                {
                    pending.add(ref.getEReferenceType().getEPackage());
                    if (!ref.isContainment() || !ref.isMany()) continue;
                    var identity = MetadataCloneIdentity.feature(ref);
                    if (identity == null) continue;
                    names.add(identity.getName());
                    assertTrue(ref.toString(), identity instanceof org.eclipse.emf.ecore.EAttribute
                        || identity == FormPackage.Literals.FORM_ATTRIBUTE_ADDITIONAL_COLUMNS__TABLE_PATH
                        // DCS templates are refused cross-project; their Value-valued cell key is not a name.
                        || identity.getEType() == McorePackage.Literals.VALUE);
                    if (identity.isDerived() || identity.isTransient())
                        assertSame(ref.toString(), McorePackage.Literals.FIELD__FIELD_ID, identity);
                }
            }
        }
        assertEquals(Set.of("content", "fieldId", "key", "lang", "name", "namespace", "pattern", "tablePath"), names);
    }

    @Test
    public void composedFieldIdsKeepTheirKindAndRenameTheirName()
    {
        PrefixRename rename = new PrefixRename("set_", "tests_");
        assertEquals("set_Kind:tests_Field", MetadataCloneIdentity.renamed(
            McorePackage.Literals.FIELD__FIELD_ID, "set_Kind:set_Field", rename));
        assertEquals("Attribute:tests_Field", MetadataCloneIdentity.renamed(
            McorePackage.Literals.FIELD__FIELD_ID, "Attribute:set_Field", rename));
    }

    @Test
    public void mapKeysArePreservedAndTablePathsFollowTheActualCopiedString()
    {
        PrefixRename rename = new PrefixRename("set_", "tests_");
        var key = (org.eclipse.emf.ecore.EAttribute)MetadataCloneIdentity.feature(MdClassPackage.Literals.MD_OBJECT__SYNONYM);
        assertEquals("set_language", MetadataCloneIdentity.renamed(key, "set_language", rename));
        assertEquals("Object.tests_Rows.tests_Column", MetadataCloneIdentity.renamed(
            FormPackage.Literals.FORM_ATTRIBUTE_ADDITIONAL_COLUMNS__TABLE_PATH, "Object.set_Rows.set_Column", rename));
    }
}
