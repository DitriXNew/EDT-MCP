// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonObject;

/** Dispatch one property to a typed preparer after resolving its writable feature. */
public final class MetadataPropertyPreparation
{
    private MetadataPropertyPreparation() { }

    static String prepare(PrepareContext ctx, EObject target, EObject extInfo,
        JsonObject prop, List<PreparedChange> out, MdNameNormalizer.Report normReport,
        boolean isExtensionProject)
    {
        String name = MetadataPropertyValues.asString(prop.get("name")); //$NON-NLS-1$
        if (name == null || name.isEmpty())
        {
            return ToolResult.error("Each entry in 'properties' needs a non-empty 'name'.").toJson(); //$NON-NLS-1$
        }
        if ("name".equalsIgnoreCase(name)) //$NON-NLS-1$
        {
            return ToolResult.error("Renaming via the 'name' property is not allowed here: use " //$NON-NLS-1$
                + "rename_metadata_object, which cascades the rename across BSL code, forms and " //$NON-NLS-1$
                + "metadata. modify_metadata only sets non-identity properties.").toJson(); //$NON-NLS-1$
        }
        String value = MetadataPropertyValues.asString(prop.get(KEY_VALUE));

        // Guard (scoped to exactly two type+property combos - a no-op for everything else, including
        // every property on the form-member path where ctx.project is null): a ScheduledJob's
        // methodName / an EventSubscription's handler must reference an EXISTING, Exported, Server-side
        // CommonModule method BEFORE it is accepted, so binding a job/subscription at a function that
        // does not exist yet fails HERE with an actionable error instead of only at update_database
        // ("no such function"). An empty value is left to the pre-existing generic-STRING policy below
        // (requireValueError: modify_metadata never "clears" a property on an empty value) rather than
        // being reported as a method-reference failure.
        String methodRefErr = validateMethodReference(ctx.project, ctx.config, target, name, value);
        if (methodRefErr != null)
        {
            return methodRefErr;
        }
        // A VALID reference is re-written to its canonical stored form (English CommonModule prefix,
        // resolved module casing) so a tolerated variant like 'Calc.Add' / 'ОбщийМодуль.Calc.Add'
        // never serializes verbatim into the model where the platform's own resolution would miss it.
        value = canonicalMethodReference(ctx.config, target, name, value);

        // findFeature classifies ONLY the matched feature and skips the current-value rendering
        // (eGet + proxy + type rendering) that the full introspect() performs for EVERY assignable
        // feature - prepare() never reads currentValue, and this runs on the UI thread per property.
        // A direct feature of `target` wins; only when it has none does a matching feature on the
        // element's `extInfo` win (info.onExtInfo). On the mdclass path extInfo is null - a no-op.
        PropertyInfo info = MetadataPropertyIntrospector.findFeature(target, extInfo, name);
        if (info == null)
        {
            // The "available properties" hint covers the extInfo layout props too (the now-extended
            // assignable set): its EClass comes from the live extInfo instance, or - when the slot is
            // empty - is derived reflectively; null on the mdclass path (member-only, unchanged).
            EClass extInfoEClass = extInfo != null ? extInfo.eClass()
                : FormItemExtInfo.resolveExtInfoEClass(target);
            return nonAssignablePropertyError(target, name, extInfoEClass, null);
        }

        if (info.valueKind == MetadataPropertyIntrospector.ValueKind.TYPE_DESCRIPTION)
        {
            return MetadataPropertyTypePreparation.prepareTypeDescription(ctx, target, name, prop, info, out, isExtensionProject);
        }
        return new Property(ctx, target, name, value, prop, info, out).prepareScalar(normReport);
    }

    /** Resolved input shared by the scalar, reference and containment preparers. */
    private record Property(PrepareContext ctx, EObject target, String name, String value,
        JsonObject prop, PropertyInfo info, List<PreparedChange> out)
    {
        private String prepareScalar(MdNameNormalizer.Report normReport)
        {
            return switch (info.valueKind)
            {
                case STRING -> MetadataScalarPreparation.prepareString(name, value, info, out, normReport);
                case UUID -> MetadataScalarPreparation.prepareUuid(name, value, info, out);
                case BOOLEAN -> MetadataScalarPreparation.prepareBoolean(name, value, info, out);
                case DOUBLE -> MetadataScalarPreparation.prepareDouble(name, value, info, out);
                case INTEGER -> MetadataScalarPreparation.prepareInteger(name, value, info, out);
                case LONG -> MetadataScalarPreparation.prepareLong(name, value, info, out);
                case ENUM -> prepareEnum();
                case MANY_ENUM -> MetadataEnumPreparation.prepareManyEnum(name, prop, info, out);
                case LOCALIZED_STRING ->
                    MetadataScalarPreparation.prepareLocalized(ctx, name, value, prop, info, out, normReport);
                default -> prepareReferences();
            };
        }

        private String prepareReferences()
        {
            return switch (info.valueKind)
            {
                case SETTINGS_SAVED_DATA -> SettingsSavedData.prepare(target, prop.get(KEY_VALUE), info, out);
                case USE_ALWAYS -> MetadataScalarPreparation.prepareUseAlways(target, prop, info, out);
                case REFERENCE -> MetadataReferencePreparation.prepareReference(ctx, target, name, value, info, out);
                case MANY_REFERENCE -> MetadataReferencePreparation.prepareManyReference(ctx.scope, target, name, prop, info, out);
                case MEMBER_VALUES -> prepareMemberValues();
                case FORM_CHOICE_VALUES -> prepareFormChoiceValues();
                case FIELD_LIST -> MetadataScalarPreparation.prepareFieldList(target, name, prop, info, out);
                case EXCLUDED_COMMANDS -> prepareExcludedCommands();
                case SCHEDULE -> MetadataContainedPreparation.prepareSchedule(target, prop, info, out);
                default -> prepareContained();
            };
        }

        private String prepareContained()
        {
            return switch (info.valueKind)
            {
                case MCORE_VALUE_LIST ->
                    MetadataContainedPreparation.prepareMcoreValueList(ctx.scope, name, prop, info, out);
                case STYLE_VALUE ->
                    MetadataAppearancePreparation.prepareStyleValue(ctx, name, prop, target, info, out);
                case PICTURE -> MetadataAppearancePreparation.preparePicture(ctx, name, prop, info, out);
                case QNAME -> MetadataContainedPreparation.prepareQName(name, prop, info, out);
                case ADJUSTABLE_BOOLEAN ->
                    MetadataFlagPreparation.prepareAdjustableBoolean(ctx.config, name, value, prop, info, out);
                case COLOR, FONT ->
                    MetadataAppearancePreparation.prepareAppearance(ctx, target, name, prop, info, out);
                default -> throw new IllegalStateException("Unsupported value kind " + info.valueKind); //$NON-NLS-1$
            };
        }

        private String prepareEnum()
        {
            if (target instanceof Configuration config
                && info.feature == MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE)
            {
                return MetadataEnumPreparation.prepareCompatibilityMode(config, ctx.version, value, info, out);
            }
            if (target instanceof BasicTemplate
                && info.feature == MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE)
            {
                TemplateType type = TemplateContentSupport.resolveType(value);
                String typeError = TemplateContentSupport.unsupportedRetypeError(type, value);
                if (typeError != null && (type == null || type != ((BasicTemplate)target).getTemplateType()))
                {
                    return typeError;
                }
                out.add(MetadataValueChanges.scalar(info.feature, type));
                return null;
            }
            return MetadataEnumPreparation.prepareEnum(name, value, info, out);
        }

        private String prepareFormChoiceValues()
        {
            try
            {
                FormChoiceParameters.Plan values = FormChoiceParameters.prepare(ctx.scope, target,
                    info.feature.getName(), prop.get(KEY_VALUE));
                out.add(MetadataFormChanges.formChoiceValues(info.feature, values));
                return null;
            }
            catch (IllegalArgumentException e)
            {
                return ToolResult.error(e.getMessage()).toJson();
            }
        }

        private String prepareMemberValues()
        {
            try
            {
                MetadataMemberValues.Plan values = MetadataMemberValues.prepare(ctx.scope, target,
                    info.feature.getName(), prop.get(KEY_VALUE));
                out.add(MetadataValueChanges.memberValues(info.feature, values));
                return null;
            }
            catch (IllegalArgumentException e)
            {
                return ToolResult.error(e.getMessage()).toJson();
            }
        }

        private String prepareExcludedCommands()
        {
            ExcludedCommandsSupport.Plan plan = ExcludedCommandsSupport.plan(target, prop.get(KEY_VALUE));
            if (plan.error() != null)
            {
                return ToolResult.error(plan.error()).toJson();
            }
            out.add(MetadataFormChanges.excludedCommands(info.feature, plan));
            return null;
        }
    }

    public static String nonAssignablePropertyError(EObject target, String name, EClass extInfoEClass,
        String additionalHint)
    {
        if (MetadataFeatureKinds.isReadOnlyUuid(target, name))
        {
            return ToolResult.error("Property '" + name + "' is a read-only identifier on "
                + target.eClass().getName() + ". Remove it from properties; use get_metadata_details with "
                + "assignable:true for writable properties.").toJson();
        }
        String discovery = additionalHint == null
            ? "Use get_metadata_details with assignable:true for kinds + allowed values." //$NON-NLS-1$
            : additionalHint;
        String targetLabel = additionalHint == null ? target.eClass().getName()
            : "the form content root (" + target.eClass().getName() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        String propertiesLabel = additionalHint == null ? "Assignable properties: " //$NON-NLS-1$
            : "Form content root assignable properties: "; //$NON-NLS-1$
        return ToolResult.error("Property '" + name + "' is not assignable on " //$NON-NLS-1$ //$NON-NLS-2$
            + targetLabel + ". " + propertiesLabel //$NON-NLS-1$
            + String.join(", ", MetadataPropertyIntrospector.assignableNames(target, extInfoEClass)) //$NON-NLS-1$
            + ". " + discovery).toJson(); //$NON-NLS-1$
    }

    /** Checks exported server methods for job and subscription bindings before the write. */
    public static String validateMethodReference(IProject project, Configuration config, EObject target, String name,
        String value)
    {
        if (value == null || value.isEmpty())
        {
            return null;
        }
        if (target instanceof ScheduledJob && PROP_METHOD_NAME.equalsIgnoreCase(name))
        {
            return MethodReferenceValidator.validate(project, config, value, PROP_METHOD_NAME,
                "'CommonModule.ModuleName.MethodName'", "CommonModule.Calc.Add"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (target instanceof EventSubscription && PROP_HANDLER.equalsIgnoreCase(name))
        {
            return MethodReferenceValidator.validate(project, config, value, PROP_HANDLER,
                "'CommonModule.ModuleName.MethodName'", "CommonModule.Calc.Add"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    /** Stores a validated method under the exact name of its resolved common module. */
    public static String canonicalMethodReference(Configuration config, EObject target, String name, String value)
    {
        if (value == null || value.isEmpty())
        {
            return value;
        }
        String canonical = null;
        if ((target instanceof ScheduledJob && PROP_METHOD_NAME.equalsIgnoreCase(name))
            || (target instanceof EventSubscription && PROP_HANDLER.equalsIgnoreCase(name)))
        {
            canonical = MethodReferenceValidator.canonicalReference(config, value);
        }
        return canonical != null ? canonical : value;
    }
}
