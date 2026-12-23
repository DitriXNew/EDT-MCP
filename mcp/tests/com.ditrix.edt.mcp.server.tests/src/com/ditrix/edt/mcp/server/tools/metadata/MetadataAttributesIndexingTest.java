/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegisterDimension;
import com._1c.g5.v8.dt.metadata.mdclass.FullTextSearchUsing;
import com._1c.g5.v8.dt.metadata.mdclass.Indexing;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.TabularSectionAttribute;

/** The Indexing and Full Text Search cells of members that are not an object's own attribute. */
public class MetadataAttributesIndexingTest
{
    @Test
    public void aTabularSectionAttributeAndARegisterDimensionShowTheirOwnIndexing()
    {
        TabularSectionAttribute product = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
        product.setIndexing(Indexing.INDEX);
        product.setFullTextSearch(FullTextSearchUsing.DONT_USE);
        AccumulationRegisterDimension warehouse = MdClassFactory.eINSTANCE.createAccumulationRegisterDimension();
        warehouse.setIndexing(Indexing.INDEX_WITH_ADDITIONAL_ORDER);

        assertEquals(Indexing.INDEX.toString(), MetadataAttributes.enumFeature(product, "indexing"));
        assertEquals(FullTextSearchUsing.DONT_USE.toString(), MetadataAttributes.enumFeature(product, "fullTextSearch"));
        assertEquals(Indexing.INDEX_WITH_ADDITIONAL_ORDER.toString(),
            MetadataAttributes.enumFeature(warehouse, "indexing"));
    }

    @Test
    public void aMemberWithoutTheFeatureShowsADash()
    {
        assertEquals(AbstractMetadataFormatter.DASH,
            MetadataAttributes.enumFeature(MdClassFactory.eINSTANCE.createAccumulationRegisterResource(), "indexing"));
    }
}
