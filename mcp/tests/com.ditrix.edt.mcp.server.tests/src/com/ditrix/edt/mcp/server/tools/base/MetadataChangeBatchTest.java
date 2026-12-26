// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.base;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool;

/** The static check of a whole batch against the delegated tools' own schemas (#582). */
public class MetadataChangeBatchTest
{
    /** A delegated tool whose schema can be replaced. */
    static final class FakeWriter extends AbstractMetadataWriteTool
    {
        private final String name;
        final AtomicReference<String> schema = new AtomicReference<>(
            "{\"type\":\"object\",\"properties\":{\"projectName\":{\"type\":\"string\"},\"fqn\":{\"type\":\"string\"},"
                + "\"normalizeYo\":{\"type\":\"boolean\"},\"properties\":{\"type\":\"array\"},"
                + "\"confirm\":{\"type\":\"boolean\"},\"operations\":{\"type\":\"array\"}}}");

        FakeWriter(String name)
        {
            this.name = name;
        }

        @Override
        public String getName()
        {
            return name;
        }

        @Override
        public String getDescription()
        {
            return "fake";
        }

        @Override
        public String getInputSchema()
        {
            return schema.get();
        }

        @Override
        protected String executeOnUiThread(Map<String, String> params)
        {
            return "{}";
        }
    }

    private final FakeWriter create = new FakeWriter("create_metadata");
    private final FakeWriter modify = new FakeWriter("modify_metadata");
    private final FakeWriter delete = new FakeWriter("delete_metadata");

    private MetadataChangeBatch parse(String operations)
    {
        return MetadataChangeBatch.parse("P", operations, name -> {
            switch (name)
            {
            case "create_metadata":
                return create;
            case "modify_metadata":
                return modify;
            case "delete_metadata":
                return delete;
            default:
                return (IMcpTool)null;
            }
        }, name -> true);
    }

    @Test
    public void twoTyposInDifferentStepsBothReported()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"fqnn\":\"x\"},"
            + "{\"action\":\"modify\",\"fqn\":\"Catalog.A\",\"propertes\":[]}]");
        assertEquals(2, batch.errors().size());
        assertEquals(0, batch.errors().get(0).get("operationIndex"));
        assertEquals(MetadataChangeBatch.UNKNOWN_FIELD, batch.errors().get(0).get("reason"));
        assertEquals(1, batch.errors().get(1).get("operationIndex"));
        assertTrue(batch.steps().isEmpty());
    }

    @Test
    public void unknownFieldInsideStepRefusedWithToolsOwnValidatorText()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"bogus\":1}]");
        String message = (String)batch.errors().get(0).get("error");
        assertTrue(message, message.startsWith("operations[0] (create_metadata): "));
        assertTrue(message, message.contains("Unknown argument 'bogus'"));
        assertTrue(message, message.contains("fqn"));
    }

    /** An address no configuration can hold is found while parsing, before any step can write (#1626). */
    @Test
    public void unknownObjectTypeOrMemberKindInALaterStepRefusesTheBatch()
    {
        String[][] refused = {
            {"Catalogue.B", "Unknown metadata type 'Catalogue'"},
            {"Catalog.A.Atribute.B", "'Catalog 'A' has no 'Atribute' members. It accepts: Attribute,"},
            {"Справочник.A.Рекзивит.B", "has no 'Рекзивит' members"},
            {"Catalog.A.Dimension.B", "has no 'Dimension' members"},
            {"Catalog.A.TabularSection.T.Atribute.B", "'CatalogTabularSection 'T' has no 'Atribute' members"},
            {"Catalog.A.Form.F.Fielld.B", "Unsupported form element kind 'Fielld'"},
            {"Catalog.A.Form.F.Fielld.B.Handler.OnChange", "Unsupported form element kind 'Fielld'"},
            {"Catalog.A.Form.F.Column.B", "A column belongs to a collection form attribute"},
            {"Subsystem.S.Atribute.B", "is not a subsystem address"}};
        for (String action : List.of("create", "modify", "delete"))
        {
            for (String[] sample : refused)
            {
                MetadataChangeBatch batch = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.A\"},{\"action\":\""
                    + action + "\",\"fqn\":\"" + sample[0] + "\"}]");
                assertEquals(sample[0], 1, batch.errors().size());
                Map<String, Object> error = batch.errors().get(0);
                assertEquals(1, error.get("operationIndex"));
                assertEquals(MetadataChangeBatch.INVALID_ARGUMENT, error.get("reason"));
                String text = (String)error.get("error");
                assertTrue(text, text.startsWith("operations[1] (" + action + "_metadata): "));
                assertTrue(text, text.contains(sample[1]));
            }
        }
        assertEquals(1, parse("[{\"action\":\"delete\",\"operations\":[{\"fqn\":\"Catalog.A\"},"
            + "{\"fqn\":\"Catalogue.B\"}]}]").errors().size());
    }

    /** Every address family a delegated tool takes passes, whatever the project holds. */
    @Test
    public void addressesOfEveryFamilyAreLeftToTheirSteps()
    {
        for (String fqn : List.of("Catalog.A", "Справочники.A", "Catalog.A.Attribute.B", "Справочник.A.Реквизит.B",
            "Catalog.A.TabularSection.T.Attribute.B", "InformationRegister.R.Dimension.D", "Enum.E.EnumValue.V",
            "HTTPService.H.URLTemplate.U.Method.M", "WebService.W.Operation.O.Parameter.P",
            "ExternalDataSource.E.Table.T.Field.F", "ExternalDataSource.E.Table.T.Form.F",
            "ExternalDataSource.E.Cube.C.DimensionTable.D.Form.F", "Catalog.A.Form.F", "Catalog.A.Форма.F",
            "Catalog.A.Form.F.Attribute.B.Column.C", "Catalog.A.Form.F.Handler.OnOpen",
            "Catalog.A.Form.F.Field.B.Handler.OnChange", "CommonForm.F", "CommonForm.F.Command.C",
            "Subsystem.S.Subsystem.T", "Подсистема.S.Подсистема.T", "Subsystem.S.CommandInterface",
            "Configuration", "Configuration.CommandInterface", "XDTOPackage.X.ObjectType.T",
            "XDTOPackage.X.ObjectType.T.Property.P", "Catalog.A.Predefined.P", "ExternalDataProcessor.D.Attribute.B",
            "Report.R.Template.T", "Role.R", "ScheduledJob.J"))
        {
            MetadataChangeBatch batch = parse("[{\"action\":\"modify\",\"fqn\":\"" + fqn + "\"}]");
            assertTrue(fqn + ": " + batch.errors(), batch.errors().isEmpty());
        }
    }

    @Test
    public void wrongTypeIsAnInvalidArgumentWithTheToolsValidatorText()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"normalizeYo\":\"maybe\"}]");
        assertEquals(MetadataChangeBatch.INVALID_ARGUMENT, batch.errors().get(0).get("reason"));
    }

    @Test
    public void forbiddenStepKeysRefusedNamingBatchLevelKey()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"delete\",\"fqn\":\"Catalog.A\",\"confirm\":true,"
            + "\"projectName\":\"Q\",\"waitSeconds\":1}]");
        assertEquals(3, batch.errors().size());
        for (Map<String, Object> error : batch.errors())
        {
            assertEquals(MetadataChangeBatch.FORBIDDEN_STEP_KEY, error.get("reason"));
        }
        assertTrue(batch.errors().get(0).get("error").toString().contains("'confirm'"));
    }

    @Test
    public void renameActionUnsupported()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"rename\",\"fqn\":\"Catalog.A\"},{\"action\":\"zap\"}]");
        assertEquals(MetadataChangeBatch.UNSUPPORTED_STEP, batch.errors().get(0).get("reason"));
        assertTrue(batch.errors().get(0).get("error").toString().contains("rename_metadata_object"));
        assertEquals(MetadataChangeBatch.UNSUPPORTED_STEP, batch.errors().get(1).get("reason"));
    }

    @Test
    public void disabledToolStepRefused()
    {
        MetadataChangeBatch batch = MetadataChangeBatch.parse("P",
            "[{\"action\":\"delete\",\"fqn\":\"Catalog.A\"},{\"action\":\"create\",\"fqn\":\"Catalog.B\"}]",
            name -> name.equals("delete_metadata") ? delete : create, name -> !name.equals("delete_metadata"));
        assertEquals(1, batch.errors().size());
        assertEquals(MetadataChangeBatch.TOOL_DISABLED, batch.errors().get(0).get("reason"));
        assertEquals(1, batch.steps().size());
    }

    @Test
    public void newParameterOfDelegatedSchemaAcceptedWithoutBatchChange()
    {
        String operations = "[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"brandNew\":\"v\"}]";
        assertFalse(parse(operations).errors().isEmpty());
        create.schema.set("{\"type\":\"object\",\"properties\":{\"projectName\":{\"type\":\"string\"},"
            + "\"fqn\":{\"type\":\"string\"},\"brandNew\":{\"type\":\"string\"}}}");
        MetadataChangeBatch batch = parse(operations);
        assertTrue(batch.errors().toString(), batch.errors().isEmpty());
        assertEquals("v", batch.steps().get(0).arguments().get("brandNew"));
    }

    @Test
    public void hashStableUnderKeyOrderAndRuEnTokens()
    {
        String a = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.A\",\"normalizeYo\":false}]").contentHash();
        String b = parse("[{\"normalizeYo\":false,\"fqn\":\"Catalog.A\",\"action\":\"create\"}]").contentHash();
        String c = parse("[{\"action\":\"create\",\"fqn\":\"Справочник.A\",\"normalizeYo\":false}]").contentHash();
        String d = parse("[{\"action\":\"create\",\"fqn\":\"Catalog.B\",\"normalizeYo\":false}]").contentHash();
        assertEquals(a, b);
        assertEquals(a, c);
        assertFalse(a.equals(d));
        assertEquals(64, a.length());
    }

    @Test
    public void deleteStepTargetsIncludeItsOperationsList()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"delete\",\"operations\":[{\"action\":\"delete\","
            + "\"fqn\":\"Catalog.A.Form.F.Field.X\"}]}]");
        assertEquals(List.of("Catalog.A.Form.F.Field.X"), batch.steps().get(0).targets());
        assertTrue(batch.hasDelete());
    }

    @Test
    public void deleteStepTargetsIncludeAJsonEncodedOperationsList()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"delete\",\"operations\":\"[{\\\"action\\\":\\\"delete\\\","
            + "\\\"fqn\\\":\\\"Catalog.A.Form.F.Field.X\\\"}]\"}]");
        assertTrue(batch.errors().toString(), batch.errors().isEmpty());
        assertEquals(List.of("Catalog.A.Form.F.Field.X"), batch.steps().get(0).targets());
    }

    @Test
    public void emptyOrOversizedOperationsRefused()
    {
        assertFalse(parse("[]").errors().isEmpty());
        assertFalse(parse("not json").errors().isEmpty());
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i <= MetadataChangeBatch.MAX_STEPS; i++)
        {
            many.append(i == 0 ? "" : ",").append("{\"action\":\"create\",\"fqn\":\"Catalog.A").append(i).append("\"}");
        }
        assertFalse(parse(many.append("]").toString()).errors().isEmpty());
    }

    @Test
    public void previewScopeTokensAreBoundIntoTheHashByStep()
    {
        MetadataChangeBatch batch = parse("[{\"action\":\"delete\",\"fqn\":\"Catalog.A.Form.F.Attribute.X\"},"
            + "{\"action\":\"delete\",\"fqn\":\"Catalog.A.Form.F.Attribute.Y\"}]");
        assertEquals(batch.contentHash(), batch.contentHash(java.util.Map.of()));
        String one = batch.contentHash(java.util.Map.of(0, "s1"));
        assertFalse(one.equals(batch.contentHash()));
        assertFalse("the token is bound to its step", one.equals(batch.contentHash(java.util.Map.of(1, "s1"))));
        assertFalse("length-prefixed: no token can imitate a split", batch.contentHash(java.util.Map.of(0, "s1", 1, "s2"))
            .equals(batch.contentHash(java.util.Map.of(0, "s1scope1:12:s2"))));
    }
}
