/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegisterDimension;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegisterResource;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.FullTextSearchUsing;
import com._1c.g5.v8.dt.metadata.mdclass.Indexing;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.TabularSectionAttribute;

/**
 * The full attributes table's Indexing and Full Text Search cells for members that are not an object's own
 * attribute: a tabular section's attribute and a register's dimension declare their own values.
 */
public class MetadataAttributesIndexingTest
{
    private static final String EN = "en"; //$NON-NLS-1$

    private final UniversalMetadataFormatter f = UniversalMetadataFormatter.getInstance();

    private static TypeDescription typeOf(String name)
    {
        Type type = McoreFactory.eINSTANCE.createType();
        type.setName(name);
        TypeDescription description = McoreFactory.eINSTANCE.createTypeDescription();
        description.getTypes().add(type);
        return description;
    }

    @Test
    public void aTabularSectionAttributeShowsItsIndexingAndFullTextSearch()
    {
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Products"); //$NON-NLS-1$
        CatalogTabularSection goods = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        goods.setName("Goods"); //$NON-NLS-1$
        TabularSectionAttribute product = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
        product.setName("Product"); //$NON-NLS-1$
        product.getSynonym().put(EN, "Product"); //$NON-NLS-1$
        product.setType(typeOf("Number")); //$NON-NLS-1$
        product.setIndexing(Indexing.INDEX);
        product.setFullTextSearch(FullTextSearchUsing.DONT_USE);
        goods.getAttributes().add(product);
        catalog.getTabularSections().add(goods);

        String md = f.format(catalog, true, EN);
        String row = "| Product | Product | Number | " + Indexing.INDEX + " | "; //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the column's Indexing cell must show its value, got:\n" + md, md.contains(row)); //$NON-NLS-1$
        assertTrue("the column's Full Text Search cell must show its value, got:\n" + md, //$NON-NLS-1$
            md.matches("(?s).*\\| Product \\| Product \\| Number \\| " + Indexing.INDEX + " \\| [^|]+ \\| " //$NON-NLS-1$ //$NON-NLS-2$
                + FullTextSearchUsing.DONT_USE + " \\|.*")); //$NON-NLS-1$
    }

    @Test
    public void aRegisterDimensionShowsItsIndexingAndAResourceKeepsADash()
    {
        AccumulationRegister stock = MdClassFactory.eINSTANCE.createAccumulationRegister();
        stock.setName("Stock"); //$NON-NLS-1$
        AccumulationRegisterDimension warehouse = MdClassFactory.eINSTANCE.createAccumulationRegisterDimension();
        warehouse.setName("Warehouse"); //$NON-NLS-1$
        warehouse.getSynonym().put(EN, "Warehouse"); //$NON-NLS-1$
        warehouse.setType(typeOf("Number")); //$NON-NLS-1$
        warehouse.setIndexing(Indexing.INDEX_WITH_ADDITIONAL_ORDER);
        stock.getDimensions().add(warehouse);
        AccumulationRegisterResource quantity = MdClassFactory.eINSTANCE.createAccumulationRegisterResource();
        quantity.setName("Quantity"); //$NON-NLS-1$
        quantity.getSynonym().put(EN, "Quantity"); //$NON-NLS-1$
        quantity.setType(typeOf("Number")); //$NON-NLS-1$
        stock.getResources().add(quantity);

        String md = f.format(stock, true, EN);
        assertTrue("the dimension's Indexing cell must show its value, got:\n" + md, //$NON-NLS-1$
            md.contains("| Warehouse | Warehouse | Number | " + Indexing.INDEX_WITH_ADDITIONAL_ORDER + " | ")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a resource has no Indexing and keeps a dash, got:\n" + md, //$NON-NLS-1$
            md.contains("| Quantity | Quantity | Number | - | ")); //$NON-NLS-1$
    }
}
