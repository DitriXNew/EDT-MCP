/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsMembers.object;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.missingHolderUpdate;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsSections.removeIndexed;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsScope.parseScratch;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.core.ParameterValues;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionConditionalAppearance;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSelectedFields;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonObject;

/** Edits selection, appearance and output parameters on tables, charts and their groups. */
final class DcsAxisHolders
{
    private DcsAxisHolders() {}

    /** A copy of the holder in {@code name}, or a new one of the feature's own type. */
    @SuppressWarnings("unchecked")
    static <T extends EObject> T workingHolder(EObject owner, String name, boolean fresh)
    {
        EStructuralFeature holderFeature = owner.eClass().getEStructuralFeature(name);
        T existing = fresh ? null : copy((T)owner.eGet(holderFeature));
        return existing != null ? existing
            : (T)EcoreUtil.create(((EReference)holderFeature).getEReferenceType());
    }

    static boolean isAxisHolder(String member)
    {
        return "selection".equals(member) || "conditionalAppearance".equals(member) //$NON-NLS-1$ //$NON-NLS-2$
            || "outputParameters".equals(member); //$NON-NLS-1$
    }

    /** Authors the selection, conditional appearance and output parameters a body names. */
    static String applyAxisHolders(EObject owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path,
        OutputParameterCatalogue catalogue)
    {
        boolean fresh = ACTION_REPLACE.equals(action);
        String error = applyAxisSelection(owner, body, action, languages, path, fresh);
        if (error != null) return error;
        error = applyAxisAppearance(owner, body, action, languages, version, path, fresh);
        if (error != null) return error;
        return applyAxisOutput(owner, body, action, languages, version, path, fresh, catalogue);
    }

    private static String applyAxisAppearance(EObject owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path, boolean fresh)
    {
        if (body.has("conditionalAppearance")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "conditionalAppearance", path); //$NON-NLS-1$
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action,
                (EObject)DcsStructureWriter.feature(owner, "conditionalAppearance"), //$NON-NLS-1$
                path + ".conditionalAppearance"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionConditionalAppearance holder = workingHolder(owner,
                "conditionalAppearance", fresh); //$NON-NLS-1$
            String error = DcsConditionalAppearanceWriter.applyConditionalAppearance(holder, value, action, languages, version,
                path + ".conditionalAppearance"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(owner, "conditionalAppearance", holder); //$NON-NLS-1$
        }
        return null;
    }

    private static String applyAxisOutput(EObject owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, Version version, String path, boolean fresh,
        OutputParameterCatalogue catalogue)
    {
        if (body.has("outputParameters")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "outputParameters", path); //$NON-NLS-1$
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, (EObject)DcsStructureWriter.feature(owner, "outputParameters"), //$NON-NLS-1$
                path + ".outputParameters"); //$NON-NLS-1$
            if (missing != null) return missing;
            ParameterValues holder = workingHolder(owner, "outputParameters", fresh); //$NON-NLS-1$
            String error = DcsParameterWriter.applyParameters(holder, value, action, languages, version, catalogue,
                path + ".outputParameters"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(owner, "outputParameters", holder); //$NON-NLS-1$
        }
        return null;
    }

    private static String applyAxisSelection(EObject owner, JsonObject body, String action,
        DcsPresentationParser.LanguageContext languages, String path, boolean fresh)
    {
        if (body.has("selection")) //$NON-NLS-1$
        {
            JsonObject value = object(body, "selection", path); //$NON-NLS-1$
            if (value == null) return parseScratch().objectError;
            String missing = missingHolderUpdate(action, (EObject)DcsStructureWriter.feature(owner, "selection"), //$NON-NLS-1$
                path + ".selection"); //$NON-NLS-1$
            if (missing != null) return missing;
            DataCompositionSelectedFields holder = workingHolder(owner, "selection", fresh); //$NON-NLS-1$
            String error = DcsSelectionWriter.applySelection(holder, value, action, languages, path + ".selection"); //$NON-NLS-1$
            if (error != null) return error;
            DcsStructureWriter.setFeature(owner, "selection", holder); //$NON-NLS-1$
        }
        return null;
    }

    /** Authors one addressed holder of a table, chart, or axis group, or a descendant of it. */
    static String applyAxisHolderPath(EObject owner, String member, List<String> tail,
        JsonObject body, String action, DcsPresentationParser.LanguageContext languages,
        Version version, String where, OutputParameterCatalogue catalogue)
    {
        String relativeAddress = (where.startsWith("settings.") //$NON-NLS-1$
            ? where.substring("settings.".length()) : where) + "/" + member; //$NON-NLS-1$ //$NON-NLS-2$
        if (ACTION_UPDATE.equals(action) && DcsStructureWriter.feature(owner, member) == null)
        {
            return "action='update' cannot find " + member + " at relative address '" //$NON-NLS-1$ //$NON-NLS-2$
                + relativeAddress + "'. Use action='upsert' to create " //$NON-NLS-1$
                + ("outputParameters".equals(member) ? "them." : "it."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        // A holder is not a collection: it carries viewMode, userSettingID and a presentation of its
        // own, so a replace addressed AT it starts from a new holder rather than from a copy.
        EObject holder = workingHolder(owner, member, ACTION_REPLACE.equals(action) && tail.isEmpty());
        String at = where + "/" + member; //$NON-NLS-1$
        String error;
        if (holder instanceof DataCompositionSelectedFields)
        {
            error = DcsSelectionWriter.applySelectionPath((DataCompositionSelectedFields)holder, tail, body, action,
                languages, at);
        }
        else if (holder instanceof DataCompositionConditionalAppearance)
        {
            error = DcsConditionalAppearanceWriter.applyConditionalAppearancePath((DataCompositionConditionalAppearance)holder, tail,
                body, action, languages, version, at);
        }
        else
        {
            error = DcsParameterWriter.applyParameterValuesPath((ParameterValues)holder, tail, body, action, languages,
                version, catalogue, at);
        }
        if (error == null) DcsStructureWriter.setFeature(owner, member, holder);
        return error;
    }

    static String removeAxisHolder(EObject owner, String member, List<String> tail,
        String where)
    {
        if (tail.isEmpty())
        {
            DcsStructureWriter.setFeature(owner, member, null);
            return null;
        }
        Object holder = DcsStructureWriter.feature(owner, member);
        String at = where + "/" + member; //$NON-NLS-1$
        if ("selection".equals(member)) //$NON-NLS-1$
            return DcsSelectionWriter.removeSelectionPath((DataCompositionSelectedFields)holder, tail, at);
        if ("conditionalAppearance".equals(member)) //$NON-NLS-1$
            return DcsConditionalAppearanceWriter.removeConditionalAppearancePath((DataCompositionConditionalAppearance)holder, tail,
                at);
        return removeIndexed(holder == null ? null : ((ParameterValues)holder).getItems(), tail, at);
    }
}
