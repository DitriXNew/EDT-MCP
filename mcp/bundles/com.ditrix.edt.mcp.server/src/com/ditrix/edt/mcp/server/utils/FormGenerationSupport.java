/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.form.generator.FormFieldInfo;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.form.generator.IFormFieldGenerator;
import com._1c.g5.v8.dt.form.generator.IFormGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.Cube;
import com._1c.g5.v8.dt.metadata.mdclass.DimensionTable;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableDataType;
import com._1c.g5.v8.dt.metadata.mdclass.ExternalDataSourceTableType;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.RegisterWriteMode;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.metadata.mdclass.Table;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Wizard generation and purpose-specific default references. Call model operations in a BM transaction. */
public final class FormGenerationSupport
{
    private static final String FORM_TYPE = "formType '"; //$NON-NLS-1$
    private static final String TABLE = "Table"; //$NON-NLS-1$

    private FormGenerationSupport()
    {
    }

    public static FormType resolveType(String requested, String ownerEnglishType)
    {
        if (requested == null)
        {
            return ownerEnglishType.endsWith("Register") ? FormType.LIST : FormType.OBJECT;
        }
        try
        {
            FormType type = FormType.valueOf(requested.toUpperCase(Locale.ROOT));
            switch (type)
            {
                case OBJECT: case LIST: case CHOICE: case RECORD: case RECORD_SET:
                    return type;
                default:
                    break;
            }
        }
        catch (IllegalArgumentException e)
        {
            // Use the same actionable error for unknown and unexposed platform form types.
        }
        throw invalid("Unknown formType '" + requested
            + "'. Use OBJECT, LIST, CHOICE, RECORD or RECORD_SET.");
    }

    public static void validate(MdObject owner, String ownerEnglishType, FormType type,
        boolean generateContent, boolean setAsDefault, List<String> objectFields)
    {
        boolean supported;
        if (type == FormType.OBJECT)
        {
            supported = MetadataTypeObjects.hasObjectFormMainAttribute(ownerEnglishType);
        }
        else if (type == FormType.RECORD_SET)
        {
            supported = ownerEnglishType.endsWith("Register"); //$NON-NLS-1$
        }
        else
        {
            supported = defaultFeature(owner, type) != null;
        }
        if (type == FormType.RECORD && owner instanceof InformationRegister
            && ((InformationRegister)owner).getWriteMode() == RegisterWriteMode.RECORDER_SUBORDINATE)
        {
            supported = false;
        }
        if (!supported && (generateContent || setAsDefault || type != FormType.OBJECT))
        {
            throw invalid(FORM_TYPE + type + "' is not supported for " + ownerEnglishType
                + ". Choose a matching formType (registers: LIST; independent InformationRegister: RECORD),"
                + " or omit formType and set generateContent=false and setAsDefault=false for an empty form.");
        }
        if (objectFields != null && type != FormType.OBJECT)
        {
            throw invalid("objectFields applies only to formType OBJECT. Omit objectFields for " + type
                + " to use the designer's selected fields.");
        }
        if (setAsDefault && type != FormType.OBJECT && defaultFeature(owner, type) == null)
        {
            throw invalid(FORM_TYPE + type + "' has no default-form slot on " + ownerEnglishType
                + ". Set setAsDefault=false or choose LIST.");
        }
    }

    /**
     * The English kind of a nested external data source object that owns managed forms
     * ({@code Table}, {@code Cube} or {@code DimensionTable}), or {@code null} for any other object.
     */
    public static String nestedOwnerKind(Object owner)
    {
        if (owner instanceof Table)
        {
            return TABLE;
        }
        if (owner instanceof Cube)
        {
            return "Cube"; //$NON-NLS-1$
        }
        return owner instanceof DimensionTable ? "DimensionTable" : null; //$NON-NLS-1$
    }

    /**
     * The form kinds the EDT designer offers for a nested external data source owner, judged on the owner's
     * current state exactly as the wizard's {@code FormTypeInfoProvider} does. A Cube: record, record set and
     * list. A cube dimension table: object, list and choice. A Table: list always; object and choice only for
     * a table with exactly one key field whose {@code tableDataType} is not NonobjectData; record only for a
     * table whose {@code tableType} is not Expression and that is not a single-key ObjectData table. Empty for
     * any other owner.
     */
    public static Set<FormType> nestedFormTypes(Object owner)
    {
        String kind = nestedOwnerKind(owner);
        if (TABLE.equals(kind))
        {
            Table table = (Table)owner;
            EnumSet<FormType> offered = EnumSet.of(FormType.LIST);
            if (offersObjectAndChoice(table))
            {
                offered.add(FormType.OBJECT);
                offered.add(FormType.CHOICE);
            }
            if (offersRecord(table))
            {
                offered.add(FormType.RECORD);
            }
            return offered;
        }
        if ("Cube".equals(kind)) //$NON-NLS-1$
        {
            return EnumSet.of(FormType.RECORD, FormType.RECORD_SET, FormType.LIST);
        }
        if ("DimensionTable".equals(kind)) //$NON-NLS-1$
        {
            return EnumSet.of(FormType.OBJECT, FormType.LIST, FormType.CHOICE);
        }
        return EnumSet.noneOf(FormType.class);
    }

    /** Wizard condition for OBJECT and CHOICE: exactly one key field and a data type other than NonobjectData. */
    private static boolean offersObjectAndChoice(Table table)
    {
        return table.getKeyFields().size() == 1
            && table.getTableDataType() != ExternalDataSourceTableDataType.NONOBJECT_DATA;
    }

    /** Wizard condition for RECORD: not an Expression table, and not a single-key ObjectData table. */
    private static boolean offersRecord(Table table)
    {
        return table.getTableType() != ExternalDataSourceTableType.EXPRESSION
            && (table.getKeyFields().size() != 1
                || table.getTableDataType() != ExternalDataSourceTableDataType.OBJECT_DATA);
    }

    /** Why the designer does not offer {@code type} for a Table, naming the property that decides it. */
    private static String tableReason(Table table, FormType type)
    {
        String state = "table '" + table.getName() + "' has " + table.getKeyFields().size() //$NON-NLS-1$ //$NON-NLS-2$
            + " key field(s), tableDataType " + table.getTableDataType() + ", tableType " //$NON-NLS-1$ //$NON-NLS-2$
            + table.getTableType();
        if (type == FormType.OBJECT || type == FormType.CHOICE)
        {
            return type + " needs a Table with exactly one key field (keyFields) and a tableDataType other than " //$NON-NLS-1$
                + "NONOBJECT_DATA; " + state; //$NON-NLS-1$
        }
        if (type == FormType.RECORD)
        {
            return "RECORD needs a Table whose tableType is not EXPRESSION and that is not a single-key " //$NON-NLS-1$
                + "OBJECT_DATA table (an object table with one key field takes OBJECT and CHOICE instead); " //$NON-NLS-1$
                + state;
        }
        return null;
    }

    /** The offered kinds in a stable, designer-like order (not the platform enum's declaration order). */
    private static String offeredNames(Set<FormType> offered)
    {
        return Stream.of(FormType.OBJECT, FormType.RECORD, FormType.RECORD_SET, FormType.LIST, FormType.CHOICE)
            .filter(offered::contains).map(Enum::name).collect(Collectors.joining(", ")); //$NON-NLS-1$
    }

    /**
     * The form kind used when {@code formType} is omitted: RECORD for a Cube, OBJECT for a DimensionTable, and
     * for a Table the first kind the designer offers in the order OBJECT, RECORD, LIST (LIST is always offered).
     */
    public static FormType resolveNestedType(String requested, MdObject owner)
    {
        if (requested != null)
        {
            return resolveType(requested, TABLE);
        }
        if (owner instanceof Cube)
        {
            return FormType.RECORD;
        }
        Set<FormType> offered = nestedFormTypes(owner);
        for (FormType type : new FormType[] {FormType.OBJECT, FormType.RECORD, FormType.LIST})
        {
            if (offered.contains(type))
            {
                return type;
            }
        }
        return FormType.OBJECT;
    }

    /**
     * Refuses, before any write, a form that the designer does not offer for a nested external data
     * source owner: a form kind outside {@link #nestedFormTypes}, {@code setAsDefault} for a kind without
     * a default-form slot, and {@code objectFields} (the wizard generates the fields itself).
     */
    public static void validateNested(MdObject owner, FormType type, boolean setAsDefault,
        List<String> objectFields)
    {
        Set<FormType> offered = nestedFormTypes(owner);
        String kind = nestedOwnerKind(owner);
        if (!offered.contains(type))
        {
            String reason = owner instanceof Table ? tableReason((Table)owner, type) : null;
            throw invalid(FORM_TYPE + type + "' is not offered for an external data source " + kind //$NON-NLS-1$
                + (reason == null ? "" : " (" + reason + ")") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + ". The designer offers for this " + kind + ": " + offeredNames(offered) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Choose one of them."); //$NON-NLS-1$
        }
        if (objectFields != null)
        {
            throw invalid("objectFields is not supported for a form of an external data source " + kind //$NON-NLS-1$
                + ": generateContent=true fills the form with the designer's selected fields. " //$NON-NLS-1$
                + "Omit objectFields."); //$NON-NLS-1$
        }
        if (setAsDefault && type != FormType.OBJECT && defaultFeature(owner, type) == null)
        {
            throw invalid(FORM_TYPE + type + "' has no default-form slot on an external data source " //$NON-NLS-1$
                + kind + ". Set setAsDefault=false."); //$NON-NLS-1$
        }
    }

    static EStructuralFeature defaultFeature(MdObject owner, FormType type)
    {
        // These are MD model properties, also used by the designer wizard's default-form references.
        String property;
        switch (type)
        {
            case LIST: property = "defaultListForm"; break;
            case CHOICE: property = "defaultChoiceForm"; break;
            case RECORD: property = "defaultRecordForm"; break;
            default: return null;
        }
        return owner.eClass().getEStructuralFeature(property);
    }

    static void setDefault(MdObject owner, BasicForm form, FormType type)
    {
        EStructuralFeature feature = defaultFeature(owner, type);
        if (feature == null || !feature.getEType().isInstance(form))
        {
            throw invalid("No matching default-form slot for formType " + type + " on "
                + owner.eClass().getName() + ". Set setAsDefault=false.");
        }
        owner.eSet(feature, form);
    }

    public static EObject generate(MdObject owner, BasicForm form, FormType type, IV8Project project,
        String languageCode)
    {
        IFormGenerator generator = ServiceAccess.get(IFormGenerator.class);
        IFormFieldGenerator fields = ServiceAccess.get(IFormFieldGenerator.class);
        if (generator == null || fields == null)
        {
            throw invalid("EDT form generator is unavailable. Enable EDT form services and retry,"
                + " or set generateContent=false to create an empty form.");
        }
        return generate(owner, form, type, project, languageCode, generator, fields);
    }

    static EObject generate(MdObject owner, BasicForm form, FormType type, IV8Project project,
        String languageCode, IFormGenerator generator, Object fields)
    {
        Version version = project.getVersion();
        Version compatibility = project.getCompatibilityMode() == null
            ? version : Version.parseCompatibilityMode(project.getCompatibilityMode());
        FormFieldInfo root;
        try
        {
            Class<?> api = fields instanceof IFormFieldGenerator ? IFormFieldGenerator.class : fields.getClass();
            Method method = ReflectionUtils.publicMethodOrNull(api, "getFormGeneratorFields",
                MdObject.class, FormType.class, ScriptVariant.class, Version.class, Version.class);
            if (method != null)
            {
                root = (FormFieldInfo)ReflectionUtils.invoke(method, fields, owner, type,
                    project.getScriptVariant(), version, compatibility);
            }
            else
            {
                method = api.getMethod("getFormGeneratorFields", MdObject.class, FormType.class,
                    ScriptVariant.class, Version.class);
                root = (FormFieldInfo)ReflectionUtils.invoke(method, fields, owner, type,
                    project.getScriptVariant(), version);
            }
        }
        catch (Exception | LinkageError e) // NOSONAR preserve the actionable field-generation refusal on incompatible EDT APIs
        {
            Log.error("EDT field generation failed for formType " + type, e);
            FormValidationException failure = invalid("EDT field generation failed for formType " + type
                + ". Check the EDT Error Log and retry, or set generateContent=false to create an empty form.");
            failure.initCause(e);
            throw failure;
        }
        EObject content = generator.generateForm(owner, form, type, project.getScriptVariant(), languageCode,
            version, root, 1, project.getInterfaceCompatibilityMode());
        if (content == null)
        {
            throw invalid("EDT generated no content for formType " + type
                + ". Retry with a supported formType or set generateContent=false.");
        }
        return content;
    }

    private static FormValidationException invalid(String message)
    {
        return new FormValidationException(ToolResult.error(message).toJson());
    }
}
