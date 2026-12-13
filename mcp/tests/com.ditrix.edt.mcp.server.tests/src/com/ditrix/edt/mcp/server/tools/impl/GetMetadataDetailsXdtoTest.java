/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.common.util.BasicEMap;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.XdtoFactory;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Production FQN dispatch and rollback rendering with real XDTO content, no SWT or OSGi mocks. */
public class GetMetadataDetailsXdtoTest
{
    private static final String RU_PACKAGE = "\u041f\u0430\u043a\u0435\u0442XDTO"; //$NON-NLS-1$
    private static final String RU_NAME = "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a." //$NON-NLS-1$
        + "\u041e\u0440\u0433\u0430\u043d\u0438\u0437\u0430\u0446\u0438\u0438"; //$NON-NLS-1$

    private final Package content = XdtoFactory.eINSTANCE.createPackage();
    private final XDTOPackage metadata = mock(XDTOPackage.class,
        withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
    private final IBmModel model = mock(IBmModel.class);
    private final IBmTransaction transaction = mock(IBmTransaction.class);
    private final MetadataScope scope;
    private int readDepth;
    private int rollbackDepth;

    public GetMetadataDetailsXdtoTest()
    {
        var configuration = MdClassFactory.eINSTANCE.createConfiguration();
        when(metadata.getName()).thenReturn("P"); //$NON-NLS-1$
        var synonyms = new BasicEMap<String, String>();
        synonyms.put("en", "Display XDTO package"); //$NON-NLS-1$ //$NON-NLS-2$
        when(metadata.getSynonym()).thenReturn(synonyms);
        when(metadata.eClass()).thenReturn(MdClassPackage.Literals.XDTO_PACKAGE);
        when(((IBmObject)metadata).bmGetId()).thenReturn(17L);
        when(transaction.getObjectById(17L)).thenReturn((IBmObject)metadata);
        configuration.getXDTOPackages().add(metadata);
        scope = MetadataScope.ofConfiguration(configuration);
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
            assertEquals(0, rollbackDepth);
            readDepth++;
            try { return ((IBmTask<?>)inv.getArgument(0)).execute(transaction, null); }
            finally { readDepth--; }
        });
        when(model.executeAndRollback(any())).thenAnswer(inv -> {
            assertEquals("Lazy materialization must not upgrade an active read", 0, readDepth); //$NON-NLS-1$
            rollbackDepth++;
            try { return ((IBmTask<?>)inv.getArgument(0)).execute(transaction, null); }
            finally { rollbackDepth--; }
        });
        when(metadata.getPackage()).thenAnswer(inv -> {
            assertEquals("XDTO content must only be touched in rollback", 1, rollbackDepth); //$NON-NLS-1$
            return content;
        });
        for (String name : List.of("Message", RU_NAME)) //$NON-NLS-1$
        {
            var type = XdtoFactory.eINSTANCE.createObjectType();
            type.setName(name);
            var property = XdtoFactory.eINSTANCE.createProperty();
            property.setName("Id.Code"); //$NON-NLS-1$
            type.getProperties().add(property);
            content.getObjects().add(type);
        }
        var value = XdtoFactory.eINSTANCE.createValueType();
        value.setName("Status.Code"); //$NON-NLS-1$
        content.getTypes().add(value);
    }

    @Test
    public void testEnglishAndRussianPackageTokensReadLiteralDottedNames()
    {
        for (String token : List.of("XDTOPackage", RU_PACKAGE)) //$NON-NLS-1$
        {
            for (boolean full : new boolean[] {false, true})
            {
                Rendered result = render(token + ".P.ObjectType." + RU_NAME, full, false, 100, 0); //$NON-NLS-1$
                assertTrue(result.failures.toString(), result.failures.isEmpty());
                assertTrue(result.body, result.body.contains("#### " + RU_NAME)); //$NON-NLS-1$
                assertTrue(result.body, result.body.contains("| Id.Code |")); //$NON-NLS-1$
                assertFalse(result.body, result.body.contains("#### Message")); //$NON-NLS-1$
                assertFalse(result.body, result.body.contains("Basic Properties")); //$NON-NLS-1$
            }
        }
        verify(model, never()).execute(any());
    }

    @Test
    public void testRussianPackageNameResolvesByNameAndPackageSynonymDoesNot()
    {
        String name = "\u041f\u0430\u043a\u0435\u0442"; //$NON-NLS-1$
        when(metadata.getName()).thenReturn(name);
        for (String token : List.of("XDTOPackage", RU_PACKAGE)) //$NON-NLS-1$
        {
            String address = token + "." + name + ".ObjectType." + RU_NAME; //$NON-NLS-1$ //$NON-NLS-2$
            Rendered result = render(address, false, false, 100, 0);
            assertTrue(result.body, result.body.contains("#### " + RU_NAME)); //$NON-NLS-1$
            assertTrue(result.failures.isEmpty());
            String addressBySynonym = token + ".Display XDTO package.ObjectType.Message"; //$NON-NLS-1$
            Rendered synonym = render(addressBySynonym, false, false, 100, 0);
            assertTrue(synonym.reason(), synonym.reason().contains("XDTO package not found")); //$NON-NLS-1$
            assertEquals("", synonym.body); //$NON-NLS-1$
        }
    }

    @Test
    public void testNestedKindIsCaseInsensitiveButNamesAreExact()
    {
        Rendered result = render("XDTOPackage.P.objecttype.Message.property.Id.Code", //$NON-NLS-1$
            false, false, 100, 0);
        assertTrue(result.body, result.body.contains("| Id.Code |")); //$NON-NLS-1$
        assertTrue(result.failures.isEmpty());
    }

    @Test
    public void testSimpleTypePropertyAndValueTypeHaveTheirOwnBodies()
    {
        Rendered type = render("XDTOPackage.P.ObjectType.Message", false, false, 100, 0); //$NON-NLS-1$
        assertTrue(type.body, type.body.contains("#### Message")); //$NON-NLS-1$
        assertTrue(type.body, type.body.contains("| Id.Code |")); //$NON-NLS-1$
        Rendered property = render("XDTOPackage.P.ObjectType.Message.Property.Id.Code", //$NON-NLS-1$
            false, false, 100, 0);
        assertTrue(property.body, property.body.contains("| Id.Code |")); //$NON-NLS-1$
        assertFalse(property.body, property.body.contains("#### Message")); //$NON-NLS-1$
        Rendered value = render("XDTOPackage.P.ValueType.Status.Code", false, false, 100, 0); //$NON-NLS-1$
        assertTrue(value.body, value.body.contains("- **Status.Code**")); //$NON-NLS-1$
        assertFalse(value.body, value.body.contains("| Id.Code |")); //$NON-NLS-1$
        assertTrue(type.failures.isEmpty() && property.failures.isEmpty() && value.failures.isEmpty());
    }

    @Test
    public void testPackagePagingReachesLazyContentWithoutMemberRedirect()
    {
        Rendered result = render("XDTOPackage.P", false, false, 1, 1); //$NON-NLS-1$
        assertTrue(result.body, result.body.contains("showing 2-2 of 3")); //$NON-NLS-1$
        assertTrue(result.body, result.body.contains("#### " + RU_NAME)); //$NON-NLS-1$
        assertFalse(result.body, result.body.contains("#### Message")); //$NON-NLS-1$
        assertTrue(result.failures.isEmpty());
    }

    @Test
    public void testPaginationOptionsReachActualObjectRendering()
    {
        var property = XdtoFactory.eINSTANCE.createProperty();
        property.setName("Second"); //$NON-NLS-1$
        content.getObjects().get(0).getProperties().add(property);
        Rendered result = render("XDTOPackage.P.ObjectType.Message", false, false, 1, 1); //$NON-NLS-1$
        assertTrue(result.body, result.body.contains("showing 2-2 of 2")); //$NON-NLS-1$
        assertTrue(result.body, result.body.contains("| Second |")); //$NON-NLS-1$
        assertFalse(result.body, result.body.contains("| Id.Code |")); //$NON-NLS-1$
    }

    @Test
    public void testMissingNameCaseAndSynonymNeverRenderPackageOrAnotherType()
    {
        for (String tail : List.of("ObjectType.message", "ObjectType.Display name", //$NON-NLS-1$ //$NON-NLS-2$
            "ValueType.Missing", "ObjectType.Message.Property.Missing", //$NON-NLS-1$ //$NON-NLS-2$
            "Property.Missing", "Unknown.Message", "ObjectType.")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            Rendered result = render("XDTOPackage.P." + tail, false, false, 100, 0); //$NON-NLS-1$
            assertEquals("", result.body); //$NON-NLS-1$
            assertEquals(1, result.failures.size());
            assertTrue(result.reason(), result.reason().contains("XDTO member not found")); //$NON-NLS-1$
            assertTrue(result.reason(), result.reason().contains("limit/offset")); //$NON-NLS-1$
        }
    }

    @Test
    public void testMissingPackageNamesPackageAndDiscoveryTool()
    {
        Rendered result = render("XDTOPackage.Missing.ObjectType.Message", false, false, 100, 0); //$NON-NLS-1$
        assertEquals("", result.body); //$NON-NLS-1$
        assertTrue(result.reason(), result.reason().contains("XDTOPackage.Missing")); //$NON-NLS-1$
        assertTrue(result.reason(), result.reason().contains("get_metadata_objects")); //$NON-NLS-1$
        verify(model, never()).executeAndRollback(any());
    }

    @Test
    public void testUnavailableLazyContentIsAnErrorRowNotSuccessfulEmptyDetails()
    {
        doReturn(null).when(metadata).getPackage();
        Rendered result = render("XDTOPackage.P.ObjectType.Message", false, false, 100, 0); //$NON-NLS-1$
        assertEquals("", result.body); //$NON-NLS-1$
        assertTrue(result.reason(), result.reason().contains("package content is unavailable")); //$NON-NLS-1$
        assertTrue(result.reason(), result.reason().contains("retry")); //$NON-NLS-1$
    }

    @Test
    public void testAssignableModeDoesNotMaterializeOrPretendToSupportXdtoMembers()
    {
        Rendered result = render("XDTOPackage.P.ObjectType.Message", false, true, 100, 0); //$NON-NLS-1$
        assertEquals("", result.body); //$NON-NLS-1$
        assertEquals(1, result.failures.size());
        verify(model, never()).executeAndRollback(any());
    }

    @Test
    public void testHugeTypePackageSummaryAndMemberPagesStayInsideRollbackInBothViews()
    {
        var type = content.getObjects().get(0);
        type.getProperties().clear();
        for (int i = 0; i < 1500; i++)
        {
            var property = XdtoFactory.eINSTANCE.createProperty();
            property.setName("Field" + i + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            type.getProperties().add(property);
        }
        for (String token : List.of("XDTOPackage", RU_PACKAGE)) //$NON-NLS-1$
        {
            for (boolean full : new boolean[] {false, true})
            {
                Rendered summary = render(token + ".P", full, false, 1, 0); //$NON-NLS-1$
                assertTrue(summary.failures.isEmpty());
                assertTrue(summary.body, summary.body.contains("**Properties:** 1500")); //$NON-NLS-1$
                assertTrue(summary.body.length() < 4000);
                assertFalse(summary.body, summary.body.contains("Field0")); //$NON-NLS-1$
                assertEquals("XDTOPackage.P.ObjectType.\"Message\"", summary.readAddress); //$NON-NLS-1$
                Rendered page = render(summary.readAddress, full, false, 1, 1499);
                assertTrue(page.failures.isEmpty());
                assertTrue(page.body, page.body.contains("| Field1499")); //$NON-NLS-1$
                assertFalse(page.body, page.body.contains("| Field1498")); //$NON-NLS-1$
                assertTrue(page.body, page.body.contains("showing 1500-1500 of 1500")); //$NON-NLS-1$
            }
        }
        verify(model, never()).execute(any());
    }

    @Test
    public void testTruncationUsesExactDetachedPackageMemberAddressAndSupportedArguments()
    {
        Rendered summary = render("XDTOPackage.P", false, false, 1, 1); //$NON-NLS-1$
        String large = summary.body + "x".repeat(OutputSizeGuard.MAX_CONTENT_CHARS); //$NON-NLS-1$
        String capped = MetadataDetailsRead.capDetailsResult(large, summary.readAddress);
        assertEquals(OutputSizeGuard.MAX_CONTENT_CHARS, capped.length());
        assertTrue(capped, capped.contains("[OUTPUT TRUNCATED]")); //$NON-NLS-1$
        assertTrue(capped, capped.contains("{\"objectFqns\":[\"XDTOPackage.P.ObjectType.\\\"" //$NON-NLS-1$
            + RU_NAME + "\\\"\"],\"limit\":100,\"offset\":0}")); //$NON-NLS-1$
        assertFalse(capped, capped.contains("'fqn'")); //$NON-NLS-1$
        assertFalse(capped, capped.contains("modulePath")); //$NON-NLS-1$
        assertSame(capped, OutputSizeGuard.cap(capped));
        assertSame(summary.body, MetadataDetailsRead.capDetailsResult(summary.body, summary.readAddress));
    }

    @Test
    public void testDirectMemberAndNonXdtoTruncationDoNotSuggestUnsupportedFqn()
    {
        String address = "XDTOPackage.P.ValueType.Status.Code"; //$NON-NLS-1$
        Rendered direct = render(address, false, false, 1, 0);
        assertEquals(address, direct.readAddress);
        for (String hint : new String[] {direct.readAddress, null})
        {
            String capped = MetadataDetailsRead.capDetailsResult("x".repeat(100001), hint); //$NON-NLS-1$
            assertTrue(capped, capped.contains("'objectFqns'")); //$NON-NLS-1$
            assertFalse(capped, capped.contains("'fqn'")); //$NON-NLS-1$
            if (hint != null) { assertTrue(capped, capped.contains(address)); }
        }
    }

    private Rendered render(String fqn, boolean full, boolean assignable, int limit, int offset)
    {
        var context = new MetadataDetailsRead.RenderContext(null, scope, model, "en", //$NON-NLS-1$
            full, assignable, false, 0, limit, offset);
        StringBuilder body = new StringBuilder();
        List<String[]> failures = new ArrayList<>();
        VendorSupportGuard.setServiceForTests(() -> null);
        String readAddress;
        try
        {
            readAddress = MetadataDetailsRead.processFqnWithReadAddress(fqn, body, failures, context);
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
        return new Rendered(body.toString(), failures, readAddress);
    }

    private record Rendered(String body, List<String[]> failures, String readAddress)
    {
        String reason() { return failures.get(0)[1]; }
    }
}
