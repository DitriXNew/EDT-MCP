/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormDataServices.attributeManagementSource;
import static com.ditrix.edt.mcp.server.utils.FormDataServices.dataSourcesSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttributeColumn;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldTableDef;
import com._1c.g5.v8.dt.metadata.mdclass.AccountingRegister;
import com._1c.g5.v8.dt.metadata.mdclass.AccumulationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.CalculationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCalculationTypes;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessorAttribute;
import com.ditrix.edt.mcp.server.host.Log;

/** Resolves a table in EDT's data tree and reports which additional columns it supports. */
final class FormColumnSource
{
    private FormColumnSource()
    {
    }

    /** Canonical path and both-language child names from EDT, or an actionable refusal. */
    static final class AdditionalColumnTable
    {
        final List<String> segments;
        final List<String> childNames;
        final String error;

        AdditionalColumnTable(List<String> segments, List<String> childNames, String error)
        {
            this.segments = segments;
            this.childNames = childNames;
            this.error = error;
        }
    }

    /** A deliberate "EDT's derived data is still being built" signal: refused as retryable, never logged. */
    private static final class ModelNotReady extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        ModelNotReady()
        {
            super(null, null, false, false);
        }
    }

    static AdditionalColumnTable resolveAdditionalColumnTable(EObject formModel, String ownerName,
        List<String> tableSegments)
    {
        String path = ownerName + '.' + String.join(".", tableSegments); //$NON-NLS-1$
        try
        {
            AdditionalColumnTable problem = FormColumnDiagnostics.ownerProblem(formModel, ownerName);
            if (problem != null)
            {
                return problem;
            }
            IDataSourceInfoAssociationService sources = dataSourcesSource.get();
            if (sources == null)
            {
                return FormColumnDiagnostics.serviceUnavailable(path, "data source"); //$NON-NLS-1$
            }
            PropertyInfo owner = sources.findPropertyInfo((Form)formModel,
                (AbstractDataPath)FormDataPathWriter.newDataPath(formModel, List.of(ownerName)));
            // Only a MISSING tree is a readiness delay. A built tree may be empty - an object type with
            // no attributes and no tabular sections has nothing below it - and no retry changes that.
            if (owner == null || owner.getPropertyInfos() == null)
            {
                throw new ModelNotReady();
            }
            return resolveSegments(formModel, ownerName, tableSegments, path, sources, owner);
        }
        catch (ModelNotReady notReady)
        {
            return FormColumnDiagnostics.refusal("Cannot resolve additional-column table '" //$NON-NLS-1$
                + path + "': EDT's form model is not ready; retry when the model is ready."); //$NON-NLS-1$
        }
        catch (RuntimeException e)
        {
            // Not a readiness delay: a platform API change or a defect. Logged, and not worded as a retry.
            Log.error("Failed to resolve the additional-column table " + path, e); //$NON-NLS-1$
            return FormColumnDiagnostics.refusal("Cannot resolve additional-column table '" + path + "': EDT failed (" //$NON-NLS-1$ //$NON-NLS-2$
                + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()) //$NON-NLS-1$ //$NON-NLS-2$
                + "). This is not a model-not-ready delay, so retrying will not help; see the EDT log."); //$NON-NLS-1$
        }
    }

    private static AdditionalColumnTable describeTable(String path, PropertyInfo info, List<String> canonical)
    {
        FormAttributeManagementService management = attributeManagementSource.get();
        if (management == null)
        {
            return FormColumnDiagnostics.serviceUnavailable(path, "form-attribute management"); //$NON-NLS-1$
        }
        if (info == null || !management.isSupportingColumn(info) || !additionalColumnSource(info))
        {
            return FormColumnDiagnostics.refusal("Table path '" + path //$NON-NLS-1$
                + "' does not support additional columns in EDT. Choose a supported object tabular section."); //$NON-NLS-1$
        }
        if (info.getPropertyInfos() == null)
        {
            throw new ModelNotReady();
        }
        List<String> names = new ArrayList<>();
        for (PropertyInfo child : info.getPropertyInfos())
        {
            names.add(child.getName());
            names.add(child.getNameRu());
        }
        return new AdditionalColumnTable(canonical, names, null);
    }

    private static AdditionalColumnTable resolveSegments(EObject formModel, String ownerName,
        List<String> tableSegments, String path, IDataSourceInfoAssociationService sources, PropertyInfo owner)
    {
        // Each table segment is resolved below the one before it, so a nested entry (Rows.Sub.Deep)
        // is reached as well as a tabular section right under the attribute.
        List<String> canonical = new ArrayList<>();
        canonical.add(ownerName);
        PropertyInfo parent = owner;
        PropertyInfo info = null;
        for (int i = 0; i < tableSegments.size(); i++)
        {
            String token = tableSegments.get(i);
            info = resolveSegment(formModel, sources, parent, canonical, token);
            if (info == null)
            {
                return FormColumnDiagnostics.missingTable(parent, token, i, ownerName, canonical);
            }
            if (info.getName() == null)
            {
                throw new ModelNotReady();
            }
            if (!info.getName().equalsIgnoreCase(token))
            {
                // One grammar everywhere: every other tool resolves a table segment by its programmatic
                // name (ignoring case), so an alias accepted here would create a column no later address
                // could reach.
                List<String> corrected = new ArrayList<>(canonical.subList(1, canonical.size()));
                corrected.add(info.getName());
                corrected.addAll(tableSegments.subList(i + 1, tableSegments.size()));
                return FormColumnDiagnostics.refusal("Address the table of form attribute '" + ownerName + "' by its name '" //$NON-NLS-1$ //$NON-NLS-2$
                    + info.getName() + "', not '" + token + "': '...Attribute." + ownerName + ".Column." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + String.join(".", corrected) + ".<Name>'."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            canonical.add(info.getName());
            if (i < tableSegments.size() - 1)
            {
                if (info.getPropertyInfos() == null)
                {
                    throw new ModelNotReady();
                }
                parent = info;
            }
        }
        return describeTable(path, info, canonical);
    }

    private static PropertyInfo resolveSegment(EObject formModel, IDataSourceInfoAssociationService sources,
        PropertyInfo parent, List<String> canonical, String token)
    {
        List<String> lookup = new ArrayList<>(canonical);
        lookup.add(token);
        PropertyInfo info = sources.findPropertyInfo((Form)formModel,
            (AbstractDataPath)FormDataPathWriter.newDataPath(formModel, lookup));
        if (info == null)
        {
            // EDT path keys may be case-sensitive, so a case variant is found here. An alias (the
            // Russian name) is found too, but only so that the refusal below can name the table.
            info = childNamed(parent, token);
        }
        return info;
    }

    /** The child of {@code parent} named {@code token} in any case, by its English or Russian name. */
    private static PropertyInfo childNamed(PropertyInfo parent, String token)
    {
        for (PropertyInfo child : parent.getPropertyInfos())
        {
            if (FormColumnWriter.containsName(Arrays.asList(child.getName(), child.getNameRu()), token))
            {
                return child;
            }
        }
        return null;
    }

    /** Mirrors addAttributeColumn's additional-container arm, after EDT's complete support predicate. */
    private static boolean additionalColumnSource(PropertyInfo info)
    {
        Object source = info.getSource();
        if (source == null || source instanceof FormAttributeColumn || source instanceof BasicTabularSection
            || source instanceof DataProcessorAttribute || source instanceof AccumulationRegister
            || source instanceof AccountingRegister || source instanceof CalculationRegister)
        {
            return true;
        }
        return source instanceof DbViewFieldTableDef
            && ((DbViewFieldTableDef)source).getMdObject() instanceof ChartOfCalculationTypes;
    }
}
