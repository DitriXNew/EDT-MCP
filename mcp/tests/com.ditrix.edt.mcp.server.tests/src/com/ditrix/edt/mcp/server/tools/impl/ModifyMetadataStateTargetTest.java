/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget;
import com.ditrix.edt.mcp.server.tools.metadata.write.PropertyStateTarget;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.tools.impl.ModifyMetadataOwnedFormObjectTest.Fixture;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/**
 * Issues #1063 / #1062: the object a property-state call ({@code properties=[{name, state}]}) addresses is
 * found by the resolver the value write of the same kind of address uses - the root, an owned form's
 * metadata object, the generic grammar - and an address that names no metadata object is refused with its
 * reason. Before, every state call went to the generic grammar alone, which has no form step, so an adopted
 * owned form always answered "Node not found".
 */
public class ModifyMetadataStateTargetTest
{
    private static ModificationTarget.ResolvedTarget target(Fixture f, String fqn)
    {
        return PropertyStateTarget.resolveStateTarget(f.scope, fqn, MetadataTypeUtils.normalizeFqn(fqn));
    }

    private static String refusal(Fixture f, String fqn)
    {
        ModificationTarget.ResolvedTarget target = target(f, fqn);
        assertNull(fqn, target.node);
        assertNotNull(fqn, target.error);
        return target.error;
    }

    @Test
    public void testAnOwnedFormResolvesToItsMetadataObjectInTheOwnersForms()
    {
        Fixture f = new Fixture();
        String fqn = "Catalog.Goods.Form.ItemForm"; //$NON-NLS-1$
        // the generic grammar alone - what a state call used before - has no step to an owned form
        assertNotNull(ModificationTarget.resolveModifyTarget(f.scope, fqn, fqn).error);
        ModificationTarget.ResolvedTarget target = target(f, fqn);
        assertNull(target.error, target.error);
        assertSame(f.itemForm, target.node.object);
        assertSame(f.catalog, target.node.owner);
        assertSame(MdClassPackage.Literals.CATALOG__FORMS, target.node.feature);
        assertFalse(target.node.topLevel);
        assertEquals(fqn, target.normFqn);
    }

    @Test
    public void testAnOwnedFormResolvesByRussianTokensAndOnAnotherOwnerKind()
    {
        Fixture f = new Fixture();
        ModificationTarget.ResolvedTarget russian = target(f, ModifyMetadataOwnedFormObjectTest.RU_CATALOG + "." //$NON-NLS-1$
            + ModifyMetadataOwnedFormObjectTest.RU_GOODS + "." + ModifyMetadataOwnedFormObjectTest.RU_FORM + "." //$NON-NLS-1$ //$NON-NLS-2$
            + ModifyMetadataOwnedFormObjectTest.RU_ITEM_FORM);
        assertNull(russian.error, russian.error);
        assertSame(f.ruForm, russian.node.object);
        ModificationTarget.ResolvedTarget processor = target(f, "DataProcessor.Import.Form.Main"); //$NON-NLS-1$
        assertNull(processor.error, processor.error);
        assertSame(f.processorForm, processor.node.object);
        assertSame(MdClassPackage.Literals.DATA_PROCESSOR__FORMS, processor.node.feature);
    }

    @Test
    public void testAMissingOwnedFormIsReportedAsAFormNotAsAGenericNode()
    {
        String refusal = refusal(new Fixture(), "Catalog.Goods.Form.NoSuchForm"); //$NON-NLS-1$
        assertTrue(refusal, refusal.contains("NoSuchForm") && refusal.contains("Goods")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(refusal, refusal.contains("Node not found")); //$NON-NLS-1$
    }

    @Test
    public void testTheRootACommonFormAndAMemberGoTheWayOfTheValueWrite()
    {
        Fixture f = new Fixture();
        ModificationTarget.ResolvedTarget root = target(f, "Configuration"); //$NON-NLS-1$
        assertNull(root.error, root.error);
        assertSame(f.config, root.node.object);
        assertEquals(ConfigurationRoot.FQN, root.normFqn);

        ModificationTarget.ResolvedTarget common = target(f, "CommonForm.Shared"); //$NON-NLS-1$
        assertNull(common.error, common.error);
        assertSame(f.common, common.node.object);
        assertTrue(common.node.topLevel);

        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Weight"); //$NON-NLS-1$
        f.catalog.getAttributes().add(attribute);
        ModificationTarget.ResolvedTarget member = target(f, "Catalog.Goods.Attribute.Weight"); //$NON-NLS-1$
        assertNull(member.error, member.error);
        assertSame(attribute, member.node.object);
        assertSame(f.catalog, member.node.owner);

        String missing = refusal(f, "Catalog.NoSuchCatalog"); //$NON-NLS-1$
        assertTrue(missing, missing.contains("Node not found")); //$NON-NLS-1$
    }

    @Test
    public void testAnAddressThatNamesNoMetadataObjectIsRefusedWithItsReason()
    {
        Fixture f = new Fixture();
        String item = refusal(f, "Catalog.Goods.Form.ItemForm.Item.Description"); //$NON-NLS-1$
        assertTrue(item, item.contains("a member of a form") && item.contains("Form.form") //$NON-NLS-1$ //$NON-NLS-2$
            && item.contains("no control state") && item.contains("Type.Name.Form.FormName") //$NON-NLS-1$ //$NON-NLS-2$
            && item.contains("Nothing was changed")); //$NON-NLS-1$
        assertFalse(item, item.contains("Node not found")); //$NON-NLS-1$

        String predefined = refusal(f, "Catalog.Goods.Predefined.Main"); //$NON-NLS-1$
        assertTrue(predefined, predefined.contains("a predefined item") //$NON-NLS-1$
            && predefined.contains("{name: 'predefined', state}") && predefined.contains("no control state")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(predefined, predefined.contains("Node not found")); //$NON-NLS-1$

        String xdto = refusal(f, "XDTOPackage.Exchange.ObjectType.Order"); //$NON-NLS-1$
        assertTrue(xdto, xdto.contains("a member of an XDTO package") && xdto.contains("no control state") //$NON-NLS-1$ //$NON-NLS-2$
            && xdto.contains("XDTOPackage.Name")); //$NON-NLS-1$
        assertFalse(xdto, xdto.contains("Node not found")); //$NON-NLS-1$
    }
}
