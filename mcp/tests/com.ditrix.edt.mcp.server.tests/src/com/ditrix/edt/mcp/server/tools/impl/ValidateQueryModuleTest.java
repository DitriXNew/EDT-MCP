/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.BeforeClass;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.BslStandaloneSetup;
import com.ditrix.edt.mcp.server.utils.QueryValidationService;
import com.ditrix.edt.mcp.server.utils.QueryValidationFixture;
import com.google.gson.JsonParser;

public class ValidateQueryModuleTest
{
    @BeforeClass
    public static void setupParser()
    {
        new BslStandaloneSetup().createInjectorAndDoEMFRegistration();
    }

    @Test
    public void moduleModeUsesSharedServiceForEveryStaticQueryWithDcsAndMapsIssues()
    {
        IProject project = mock(IProject.class);
        QueryValidationService service = mock(QueryValidationService.class);
        var verdict = QueryValidationFixture.result(true,
            new QueryValidationService.Problem("ERROR", "bad", 2, 1, -1, "validator", null, false));
        String query = "SELECT" + System.lineSeparator() + "Missing AS Value";
        when(service.validate(project, query, true, CancelIndicator.NullImpl)).thenReturn(verdict);
        String source = "Procedure Queries()\n Q = \"SELECT\n |Missing AS Value\";\n"
            + " D = \"SELECT 1\" + Condition;\n Q2 = \"SELECT\n |Missing AS Value\";\nEndProcedure\n";
        var result = JsonParser.parseString(new ValidateQueryTool(service)
            .validateModuleText(project, com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/Queries/Module.bsl"), source, "QUERIES", true, CancelIndicator.NullImpl)).getAsJsonObject();
        assertTrue(result.get("success").getAsBoolean());
        assertEquals(2, result.get("foundCount").getAsInt());
        assertEquals(1, result.get("skippedCount").getAsInt());
        var queries = result.getAsJsonArray("queries");
        assertEquals("Queries", queries.get(0).getAsJsonObject().get("method").getAsString());
        assertEquals(2, queries.get(0).getAsJsonObject().get("line").getAsInt());
        assertEquals(3, queries.get(0).getAsJsonObject().getAsJsonArray("issues")
            .get(0).getAsJsonObject().get("line").getAsInt());
        assertEquals(6, queries.get(1).getAsJsonObject().getAsJsonArray("issues")
            .get(0).getAsJsonObject().get("line").getAsInt());
        assertEquals("dynamic", result.getAsJsonArray("skipped").get(0).getAsJsonObject().get("reason").getAsString());
        verify(service, times(2)).validate(project, query, true, CancelIndicator.NullImpl);
        verifyNoMoreInteractions(service);
    }

    private static boolean hasFields(com.google.gson.JsonObject query)
    {
        return query.toString().contains("availableFields");
    }

    @Test
    public void moduleModeAppliesIncludeFieldsToValidAndInvalidLiterals()
    {
        IProject project = mock(IProject.class);
        QueryValidationService service = mock(QueryValidationService.class);
        when(service.validate(project, "SELECT 1", false, CancelIndicator.NullImpl)).thenReturn(QueryValidationFixture.withField(false));
        when(service.validate(project, "SELECT 2", false, CancelIndicator.NullImpl)).thenReturn(QueryValidationFixture.withField(true));
        String source = "Procedure Q()\n A = \"SELECT 1\";\n B = \"SELECT 2\";\nEndProcedure\n";
        var tool = new ValidateQueryTool(service);
        for (Boolean flag : new Boolean[] {null, Boolean.FALSE, Boolean.TRUE})
        {
            var queries = JsonParser.parseString(tool.validateModuleText(project, source, "Q", false,
                CancelIndicator.NullImpl, new ValidateQueryTool.ModuleProgress(com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/Queries/Module.bsl"), false), flag))
                .getAsJsonObject().getAsJsonArray("queries");
            assertEquals(2, queries.size());
            assertEquals(String.valueOf(flag), flag == Boolean.TRUE, hasFields(queries.get(0).getAsJsonObject()));
            assertEquals(String.valueOf(flag), flag != Boolean.FALSE, hasFields(queries.get(1).getAsJsonObject()));
        }
    }

    @Test
    public void moduleReadUsesStoredFileContents()
        throws Exception
    {
        IProject project = com.ditrix.edt.mcp.server.utils.MockLocations.stub(mock(IProject.class), "/P"); //$NON-NLS-1$
        IFile file = com.ditrix.edt.mcp.server.utils.MockLocations.stub(mock(IFile.class),
            "/P/src/CommonModules/Saved/Module.bsl"); //$NON-NLS-1$
        when(project.getFile(any(org.eclipse.core.runtime.IPath.class))).thenReturn(file);
        when(file.exists()).thenReturn(true);
        when(file.getFullPath()).thenReturn(new org.eclipse.core.runtime.Path("/P/src/CommonModules/Saved/Module.bsl"));
        when(file.getCharset()).thenReturn("UTF-8");
        when(file.getProjectRelativePath()).thenReturn(new org.eclipse.core.runtime.Path("src/CommonModules/Saved/Module.bsl"));
        when(file.getProject()).thenReturn(project);
        when(file.getContents()).thenReturn(new java.io.ByteArrayInputStream(
            "Procedure Saved()\nQ = \"SELECT 1\";\nEndProcedure\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        QueryValidationService service = mock(QueryValidationService.class);
        var verdict = QueryValidationFixture.result(false);
        when(service.validate(project, "SELECT 1", false, CancelIndicator.NullImpl)).thenReturn(verdict);
        var result = JsonParser.parseString(new ValidateQueryTool(service)
            .doValidateModule(project, file, "sAVED", false, CancelIndicator.NullImpl)).getAsJsonObject();
        assertEquals(1, result.get("foundCount").getAsInt());
        assertEquals("CommonModule.Saved", result.get("fqn").getAsString());
        assertEquals("Module", result.get("moduleType").getAsString());
        assertFalse(result.toString(), result.toString().contains(".bsl"));
        verify(file).getContents();
        verify(service).validate(project, "SELECT 1", false, CancelIndicator.NullImpl);
    }

    @Test
    public void emptyModuleDoesNotClaimValidation()
    {
        QueryValidationService service = mock(QueryValidationService.class);
        var result = JsonParser.parseString(new ValidateQueryTool(service).validateModuleText(mock(IProject.class),
            com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/Queries/Module.bsl"), "Procedure Empty()\nEndProcedure", null, false, CancelIndicator.NullImpl)).getAsJsonObject();
        assertEquals(0, result.get("foundCount").getAsInt());
        assertEquals(0, result.get("skippedCount").getAsInt());
        assertTrue(result.get("message").getAsString().contains("no query literal found"));
        assertTrue(result.get("message").getAsString().contains("queryText"));
        verifyNoMoreInteractions(service);
    }

    @Test
    public void queryTextModeRemainsByteExact()
    {
        IProject project = mock(IProject.class);
        QueryValidationService service = mock(QueryValidationService.class);
        var verdict = QueryValidationFixture.result(true);
        String text = "  ВЫБРАТЬ\r\n 1 КАК Число ";
        String originalJson = verdict.toJson();
        when(service.validate(project, text, true, CancelIndicator.NullImpl)).thenReturn(verdict);
        assertEquals(originalJson, new ValidateQueryTool(service).doValidateQuery(project, text, true, CancelIndicator.NullImpl));
        verify(service).validate(project, text, true, CancelIndicator.NullImpl);
    }

    @Test
    public void nativeFailureRetainsPerLiteralIncompleteVerdictAndErrorsTheCall()
    {
        IProject project = mock(IProject.class);
        QueryValidationService service = mock(QueryValidationService.class);
        when(service.validate(project, "SELECT 1", false, CancelIndicator.NullImpl)).thenReturn(QueryValidationFixture.unavailable(false));
        var result = JsonParser.parseString(new ValidateQueryTool(service).validateModuleText(project,
            com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer.ofPath("src/CommonModules/Queries/Module.bsl"), "Procedure Queries()\nQ = \"SELECT 1\";\nEndProcedure", null, false, CancelIndicator.NullImpl)).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean());
        assertTrue(result.get("error").getAsString().contains("retry"));
        var query = result.getAsJsonArray("queries").get(0).getAsJsonObject();
        assertEquals("PARTIAL", query.get("validationState").getAsString());
        assertFalse(query.get("validationComplete").getAsBoolean());
        assertTrue(query.get("incompleteReason").getAsString().contains("Wait for project loading"));
    }

    @Test
    public void savedModuleQueryVerdictReportsAnUnsavedEditor() throws Exception
    {
        try (var fixture = com.ditrix.edt.mcp.server.utils.SearchFixtureProject.create())
        {
            var file = fixture.file("src/CommonModules/Цены/Module.bsl",
                "Процедура Цены()\n Текст = \"ВЫБРАТЬ 1\";\nКонецПроцедуры\n");
            var service = mock(QueryValidationService.class);
            when(service.validate(fixture.project(), "ВЫБРАТЬ 1", false, CancelIndicator.NullImpl))
                .thenReturn(QueryValidationFixture.result(false));
            String answer = com.ditrix.edt.mcp.server.utils.SavedModuleSourceTest.withDirtyEditor(file,
                () -> new ValidateQueryTool(service).doValidateModule(fixture.project(), file, "Цены", false,
                    CancelIndicator.NullImpl));
            var result = JsonParser.parseString(answer).getAsJsonObject();
            assertEquals(answer, 1, result.get("foundCount").getAsInt());
            assertEquals(2, result.getAsJsonArray("queries").get(0).getAsJsonObject().get("line").getAsInt());
            assertEquals("An open editor has unsaved changes in " + file.getFullPath()
                + "; this answer shows the saved file. Save the editor to read its text.", result.get("note").getAsString());
        }
    }
}
