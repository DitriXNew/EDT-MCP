/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.metadata.write.CreationPropertyTargets;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.HTTPMethod;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Method;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * create_metadata on an HTTPService URLTemplate and its Method takes the properties modify_metadata sets on
 * them - {@code template}, {@code httpMethod}, {@code handler} - by modify_metadata's rules, so a route is two
 * calls instead of four (issue #1207).
 */
public class CreateMetadataToolHttpRoutePropertiesTest
{
    private static final String TEMPLATE_FQN = "HTTPService.Orders.URLTemplate.Item"; //$NON-NLS-1$
    private static final String METHOD_FQN = "HTTPService.Orders.URLTemplate.Item.Method.Post"; //$NON-NLS-1$

    @Test
    public void theRouteNodesTakeModifysPropertiesInBothLanguages()
    {
        assertSame(MdClassPackage.Literals.URL_TEMPLATE, CreationPropertyTargets.writerClass(TEMPLATE_FQN));
        assertSame(MdClassPackage.Literals.METHOD, CreationPropertyTargets.writerClass(METHOD_FQN));
        // HTTPСервис.Orders.ШаблонURL.Item.Метод.Post
        assertSame(MdClassPackage.Literals.METHOD, CreationPropertyTargets.writerClass(
            "HTTPСервис.Orders.ШаблонURL.Item." //$NON-NLS-1$
                + "Метод.Post")); //$NON-NLS-1$
        assertSame(MdClassPackage.Literals.SCHEDULED_JOB, CreationPropertyTargets.writerClass("ScheduledJob.Nightly")); //$NON-NLS-1$
        assertSame(MdClassPackage.Literals.SUBSYSTEM, CreationPropertyTargets.writerClass("Subsystem.Sales")); //$NON-NLS-1$
        for (String other : new String[] {"HTTPService.Orders", "Catalog.Products", //$NON-NLS-1$ //$NON-NLS-2$
            "WebService.Orders.Operation.Get", "HTTPService.Orders.URLTemplate.Item.Method", //$NON-NLS-1$ //$NON-NLS-2$
            "Catalog.Products.Attribute.Price"}) //$NON-NLS-1$
        {
            assertNull(other, CreationPropertyTargets.writerClass(other));
            assertTrue(other, !CreationPropertyTargets.takesWriterProperties(other));
        }
    }

    @Test
    public void aRouteCreateKeepsTheRoutePropertiesForTheWriter()
    {
        CreateMetadataTool.Props props = new CreateMetadataTool.Props();
        String error = new CreateMetadataTool().parseProperties(
            list("{name:'httpMethod', value:'POST'}", "{name:'handler', value:'ItemPost'}"), props, //$NON-NLS-1$ //$NON-NLS-2$
            new MdNameNormalizer.Report(true), CreationPropertyTargets.takesWriterProperties(METHOD_FQN));
        assertNull(error);
        assertEquals(2, props.writerProperties.size());

        String refused = new CreateMetadataTool().parseProperties(list("{name:'template', value:'/items'}"), //$NON-NLS-1$
            new CreateMetadataTool.Props(), new MdNameNormalizer.Report(true),
            CreationPropertyTargets.takesWriterProperties("WebService.Orders.Operation.Get")); //$NON-NLS-1$
        assertNotNull("another service child still refuses it by name", refused);
        assertTrue(refused, refused.contains("'template' is not supported yet in create_metadata")); //$NON-NLS-1$
    }

    @Test
    public void theTemplateIsPreparedAndWrittenByModifysWriter()
    {
        CreateMetadataTool.Props props = writerProps("{name:'template', value:'/items/{Id}'}"); //$NON-NLS-1$
        assertNull(prepare(MdClassPackage.Literals.URL_TEMPLATE, props));
        URLTemplate created = MdClassFactory.eINSTANCE.createURLTemplate();
        MetadataPropertyApplier.applyChanges(created, props.writerChanges, null);
        assertEquals("/items/{Id}", created.getTemplate()); //$NON-NLS-1$
    }

    @Test
    public void theMethodAndHandlerArePreparedAndWrittenByModifysWriter()
    {
        CreateMetadataTool.Props props = writerProps("{name:'httpMethod', value:'POST'}", //$NON-NLS-1$
            "{name:'handler', value:'ItemPost'}"); //$NON-NLS-1$
        assertNull(prepare(MdClassPackage.Literals.METHOD, props));
        Method created = MdClassFactory.eINSTANCE.createMethod();
        MetadataPropertyApplier.applyChanges(created, props.writerChanges, null);
        assertEquals(HTTPMethod.POST, created.getHttpMethod());
        assertEquals("ItemPost", created.getHandler()); //$NON-NLS-1$
    }

    @Test
    public void anInvalidHttpMethodIsRefusedBeforeAnythingIsWritten()
    {
        CreateMetadataTool.Props props = writerProps("{name:'httpMethod', value:'FETCH'}"); //$NON-NLS-1$
        String error = prepare(MdClassPackage.Literals.METHOD, props);
        assertNotNull("never written, never ignored", error);
        assertTrue("the refusal names the value and the property: " + error, //$NON-NLS-1$
            error.contains("'FETCH' is not a valid value for 'httpMethod'")); //$NON-NLS-1$
        assertTrue("the refusal lists the allowed values: " + error, error.contains("Allowed: ") //$NON-NLS-1$ //$NON-NLS-2$
            && error.contains("POST")); //$NON-NLS-1$
        assertTrue("nothing is left to write", props.writerChanges.isEmpty());
    }

    @Test
    public void aPropertyTheNodeDoesNotHaveIsRefusedByName()
    {
        String error = prepare(MdClassPackage.Literals.URL_TEMPLATE, writerProps("{name:'handler', value:'X'}")); //$NON-NLS-1$
        assertNotNull(error);
        assertTrue(error, error.contains("'handler' is not assignable on URLTemplate")); //$NON-NLS-1$
    }

    private static String prepare(EClass eClass, CreateMetadataTool.Props props)
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        return CreateMetadataTool.prepareWriterChanges(null, MetadataScope.ofConfiguration(config), config, null,
            eClass, props, new MdNameNormalizer.Report(true), false);
    }

    private static CreateMetadataTool.Props writerProps(String... properties)
    {
        CreateMetadataTool.Props props = new CreateMetadataTool.Props();
        props.writerProperties.addAll(list(properties));
        return props;
    }

    private static List<JsonObject> list(String... objects)
    {
        List<JsonObject> out = new ArrayList<>();
        for (String object : objects)
        {
            out.add(JsonParser.parseString(object).getAsJsonObject());
        }
        return out;
    }
}
