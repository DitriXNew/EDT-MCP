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
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.form.generator.FormFieldInfo;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.form.generator.IFormFieldGenerator;
import com._1c.g5.v8.dt.form.generator.IFormGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.Cube;
import com._1c.g5.v8.dt.metadata.mdclass.DimensionTable;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.RegisterWriteMode;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.metadata.mdclass.Table;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Wizard generation and purpose-specific default references. Call model operations in a BM transaction. */
public final class FormGenerationSupport
{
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
        boolean supported = type == FormType.OBJECT
            ? MetadataTypeBuilder.hasObjectFormMainAttribute(ownerEnglishType)
            : type == FormType.RECORD_SET ? ownerEnglishType.endsWith("Register")
                : defaultFeature(owner, type) != null;
        if (type == FormType.RECORD && owner instanceof InformationRegister
            && ((InformationRegister)owner).getWriteMode() == RegisterWriteMode.RECORDER_SUBORDINATE)
        {
            supported = false;
        }
        if (!supported && (generateContent || setAsDefault || type != FormType.OBJECT))
        {
            throw invalid("formType '" + type + "' is not supported for " + ownerEnglishType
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
            throw invalid("formType '" + type + "' has no default-form slot on " + ownerEnglishType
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
            return "Table"; //$NON-NLS-1$
        }
        if (owner instanceof Cube)
        {
            return "Cube"; //$NON-NLS-1$
        }
        return owner instanceof DimensionTable ? "DimensionTable" : null; //$NON-NLS-1$
    }

    /**
     * The form kinds the EDT designer offers for a nested external data source owner: a Table takes
     * object, record, list and choice forms; a Cube record, record set and list forms; a cube dimension
     * table object, list and choice forms. Empty for any other owner.
     */
    public static EnumSet<FormType> nestedFormTypes(Object owner)
    {
        String kind = nestedOwnerKind(owner);
        if ("Table".equals(kind)) //$NON-NLS-1$
        {
            return EnumSet.of(FormType.OBJECT, FormType.RECORD, FormType.LIST, FormType.CHOICE);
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

    /** The offered kinds in a stable, designer-like order (not the platform enum's declaration order). */
    private static String offeredNames(EnumSet<FormType> offered)
    {
        return Stream.of(FormType.OBJECT, FormType.RECORD, FormType.RECORD_SET, FormType.LIST, FormType.CHOICE)
            .filter(offered::contains).map(Enum::name).collect(Collectors.joining(", ")); //$NON-NLS-1$
    }

    /** The form kind used when {@code formType} is omitted: RECORD for a Cube, OBJECT otherwise. */
    public static FormType resolveNestedType(String requested, MdObject owner)
    {
        if (requested == null)
        {
            return owner instanceof Cube ? FormType.RECORD : FormType.OBJECT;
        }
        return resolveType(requested, "Table"); //$NON-NLS-1$
    }

    /**
     * Refuses, before any write, a form that the designer does not offer for a nested external data
     * source owner: a form kind outside {@link #nestedFormTypes}, {@code setAsDefault} for a kind without
     * a default-form slot, and {@code objectFields} (the wizard generates the fields itself).
     */
    public static void validateNested(MdObject owner, FormType type, boolean setAsDefault,
        List<String> objectFields)
    {
        EnumSet<FormType> offered = nestedFormTypes(owner);
        String kind = nestedOwnerKind(owner);
        if (!offered.contains(type))
        {
            throw invalid("formType '" + type + "' is not offered for an external data source " + kind //$NON-NLS-1$ //$NON-NLS-2$
                + ". The designer offers: " + offeredNames(offered) //$NON-NLS-1$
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
            throw invalid("formType '" + type + "' has no default-form slot on an external data source " //$NON-NLS-1$ //$NON-NLS-2$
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
            Activator.logError("EDT field generation failed for formType " + type, e);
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
