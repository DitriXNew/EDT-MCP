/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.DataPathPlan;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.Kind;
import static com.ditrix.edt.mcp.server.utils.FormTableBindingRules.TableBinding;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.Form;

/** Validates a field or table binding before any write and applies approved path changes. */
public final class FormDataPathPlanner
{
    private FormDataPathPlanner()
    {
    }

    /** The one binding predicate for create and modify; legacy collection/list/object rules stay here. */
    static DataPathPlan planDataPath(EObject formModel, Kind kind, String path)
    {
        if (path == null || path.isBlank())
        {
            return new DataPathPlan(path, null, missingPathError(kind));
        }
        List<String> segments = Arrays.asList(path.split("\\.", -1)); //$NON-NLS-1$
        if (segments.stream().anyMatch(String::isBlank))
        {
            return new DataPathPlan(path, null, "dataPath '" + path //$NON-NLS-1$
                + "' has an empty segment. Supply a dot-separated path from a form attribute."); //$NON-NLS-1$
        }
        TableBinding binding = kind == Kind.TABLE ? FormTableBindingRules.tableBindingOf(formModel, path) : null;
        String error = kind == Kind.TABLE ? FormTableBindingRules.tableBindingError(binding, path)
            : FormFieldWriter.fieldDataPathError(formModel, path);
        if (error != null)
        {
            return new DataPathPlan(path, binding, error);
        }
        if (!needsPlatformPath(formModel, segments))
        {
            return new DataPathPlan(path, binding, null);
        }
        if (!(formModel instanceof Form))
        {
            return new DataPathPlan(path, binding, "Cannot resolve dataPath '" + path //$NON-NLS-1$
                + "': EDT's form model is not ready. A nested path outside a dynamic list, collection " //$NON-NLS-1$
                + "or main object attribute needs EDT's data tree; retry when the model is ready."); //$NON-NLS-1$
        }
        return FormPlatformPath.platformDataPath((Form)formModel, kind, path, segments);
    }

    private static boolean needsPlatformPath(EObject formModel, List<String> segments)
    {
        EObject head = FormItemLookup.findByName(FormModelAccess.referenceList(formModel, FEATURE_ATTRIBUTES), segments.get(0));
        return segments.size() > 1 && head != null && !FormTableBindingRules.hasCollectionValueType(head)
            && !FormDynamicListWriter.isDynamicListAttribute(head) && !FormRootExtInfo.isMainAttribute(head);
    }

    private static String missingPathError(Kind kind)
    {
        return kind == Kind.TABLE
                ? "A table needs a 'dataPath' property naming its row source (e.g. 'Object.Goods')." //$NON-NLS-1$
                : "A form field needs a 'dataPath' property naming the form attribute it shows " //$NON-NLS-1$
                    + "(e.g. {name:'dataPath', value:'Price'})."; //$NON-NLS-1$
    }

    /** Validate a Field/Table rebind inside the same transaction that will apply it. */
    public static DataPathPlan planDataPathChange(EObject formModel, EObject item, String path)
    {
        Kind kind = FormMemberKinds.addressableKind(item);
        if (kind != Kind.FIELD && kind != Kind.TABLE)
        {
            return new DataPathPlan(path, null, "'dataPath' is assignable only on a Field/Table FQN. " //$NON-NLS-1$
                + "Use get_metadata_details to find the field or table to rebind."); //$NON-NLS-1$
        }
        DataPathPlan plan = planDataPath(formModel, kind, path);
        if (plan.error != null || kind != Kind.TABLE
            || FormDataPathWriter.sameDataPath(FormModelAccess.singleReference(item, "dataPath"), Arrays.asList(plan.path.split("\\.")))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return plan;
        }
        if (!FormModelAccess.referenceList(item, FEATURE_ITEMS).isEmpty())
        {
            return new DataPathPlan(path, null, "Table '" + FormStructureReader.nameOf(item) //$NON-NLS-1$
                + "' has existing columns/items. Remove them with delete_metadata first, then set " //$NON-NLS-1$
                + "its dataPath; each old column would otherwise keep its previous binding."); //$NON-NLS-1$
        }
        if (FormModelAccess.singleReference(item, FEATURE_EXT_INFO) != null)
        {
            return new DataPathPlan(path, null, "Table '" + FormStructureReader.nameOf(item) //$NON-NLS-1$
                + "' has binding-specific extInfo. Delete it with delete_metadata and recreate it " //$NON-NLS-1$
                + "with create_metadata using the new dataPath so its binding configuration is rebuilt."); //$NON-NLS-1$
        }
        return plan;
    }

    /** Apply a plan in the write transaction; preserve dynamic-list UseAlways registration. */
    public static void applyDataPathChange(EObject formModel, EObject item, DataPathPlan plan)
    {
        if (plan.error != null)
        {
            throw new IllegalArgumentException(plan.error);
        }
        List<String> previous = new ArrayList<>(FormDataPathWriter.segmentsOf(FormModelAccess.singleReference(item, "dataPath"))); //$NON-NLS-1$
        FormDataPathWriter.buildDataPath(formModel, item, plan.path);
        // Same pruning as removeFormMember: the old path's UseAlways registration goes once no
        // authored item is bound to it any more.
        FormDataPathWriter.removeUnusedDynamicListUseAlwaysPath(formModel, previous);
        if (FormMemberKinds.addressableKind(item) == Kind.TABLE)
        {
            FormItemPairing.syncTableExtInfo(formModel, item);
        }
    }
}
