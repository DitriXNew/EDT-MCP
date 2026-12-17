/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSettingsCommit.copy;
import static com.ditrix.edt.mcp.server.utils.DcsSettingsWriter.*;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Plans detached changes, ordered insertions and removal. */
final class DcsSettingsChanges
{
    private static final String INSERT_POSITION = "insertPosition"; //$NON-NLS-1$

    private DcsSettingsChanges() {}

    static SettingsResult planSettingsScoped(DataCompositionSettings current, List<String> relative,
        String action, String type, JsonObject body, DcsPresentationParser.LanguageContext languages,
        Version version)
    {
        return planAddressedSettings(current, relative, action, type, body, languages, version, null, null);
    }

    static SettingsResult planAddressedSettings(DataCompositionSettings current, List<String> relative,
        String action, String type, JsonObject body, DcsPresentationParser.LanguageContext languages,
        Version version, DcsAddress targetAddress, String settingsRootAddress)
    {
        List<String> path = relative == null ? Collections.emptyList() : relative;
        if (ACTION_REMOVE.equals(action))
        {
            return planRemoval(current, action, type, targetAddress, settingsRootAddress, path);
        }
        // Resolve the default path BEFORE deciding whether to start from a blank settings object.
        // A concrete type addressed at the bare root (action='replace', type='selection') arrives
        // with an empty segment list and only then gains 'selection' from defaultPath - so reading
        // path.isEmpty() first treated it as an authoritative replacement of the WHOLE settings and
        // silently dropped filter, order, conditional appearance and data parameters. Only a type
        // whose default path is itself empty addresses the settings root; that one still resets,
        // which is what replacing a root means.
        if (path.isEmpty())
        {
            path = DcsSettingsPath.defaultPath(type);
        }
        String typeError = DcsSettingsPath.resolvedMutationTypeError(current, path, action, type, targetAddress);
        if (typeError != null)
        {
            return SettingsResult.failure(typeError);
        }
        DataCompositionSettings working = ACTION_REPLACE.equals(action) && path.isEmpty()
            ? DcsFactory.eINSTANCE.createDataCompositionSettings() : copy(current);
        if (working == null)
        {
            if (ACTION_UPDATE.equals(action))
            {
                return SettingsResult.failure("action='update' cannot find settings at the requested " //$NON-NLS-1$
                    + "address. Use action='upsert' to create them first."); //$NON-NLS-1$
            }
            working = DcsFactory.eINSTANCE.createDataCompositionSettings();
        }
        return planSettingsChange(current, action, type, body, languages, version, settingsRootAddress, path, working);
    }

    private static SettingsResult planRemoval(DataCompositionSettings current, String action, String type,
        DcsAddress targetAddress, String settingsRootAddress, List<String> path)
    {
        if (current == null)
        {
            return SettingsResult.failure("action='remove' cannot find settings at the requested " //$NON-NLS-1$
                + "address. Re-run dcs action='get' and copy an existing node address."); //$NON-NLS-1$
        }
        if (path.isEmpty())
        {
            return SettingsResult.failure("action='remove' refuses a settings root. Address exactly " //$NON-NLS-1$
                + "one child node returned by dcs action='get'."); //$NON-NLS-1$
        }
        String typeError = DcsSettingsPath.resolvedMutationTypeError(current, path, action, type,
            targetAddress);
        if (typeError != null) return SettingsResult.failure(typeError);
        DataCompositionSettings working = copy(current);
        String error = DcsSettingsRemoval.removeSettingsPath(working, path, type);
        if (error != null)
        {
            return SettingsResult.failure(error);
        }
        String referenceError = DcsSettingsReferences.omittedUserFieldReferenceError(current, working,
            settingsRootAddress);
        return referenceError == null ? SettingsResult.success(working, true)
            : SettingsResult.failure(referenceError);
    }

    private static SettingsResult planSettingsChange(DataCompositionSettings current, String action,
        String type, JsonObject body, DcsPresentationParser.LanguageContext languages, Version version,
        String settingsRootAddress, List<String> path, DataCompositionSettings working)
    {
        Insertion insertion = null;
        JsonObject mutation = body;
        if (body.has(INSERT_POSITION))
        {
            insertion = planInsertion(working, path, action, body.get(INSERT_POSITION));
            if (insertion.error() != null) return SettingsResult.failure(insertion.error());
            mutation = body.deepCopy();
            mutation.remove(INSERT_POSITION);
        }
        String error = DcsSettingsBody.applySettingsPath(working, path, mutation, action, type, languages, version);
        if (error != null)
        {
            return SettingsResult.failure(error);
        }
        if (insertion != null)
        {
            String moveError = insertion.moveAddedItems(insertionItems(working, path));
            if (moveError != null) return SettingsResult.failure(moveError);
        }
        String referenceError = DcsSettingsReferences.omittedUserFieldReferenceError(current, working,
            settingsRootAddress);
        return referenceError == null ? SettingsResult.success(working, true)
            : SettingsResult.failure(referenceError);
    }

    private static Insertion planInsertion(DataCompositionSettings working, List<String> path,
        String action, JsonElement raw)
    {
        Integer insertPosition = parseInsertPosition(raw);
        if (!ACTION_UPSERT.equals(action) || insertPosition == null)
            return new Insertion(0, 0, "Invalid insertPosition '" + raw
                + "'. Use a whole 1-based number with upsert on an ordered collection.");
        EList<?> existing = insertionItems(working, path);
        if (!isInsertionPath(path) || existing == null && DcsSettingsPath.resolveSettingsNode(working, path) != null)
            return new Insertion(0, 0, "insertPosition cannot target '" + String.join("/", path)
                + "'. Address a filter, selection, order, conditionalAppearance or items collection; omit it for an existing item.");
        int previousSize = existing == null ? 0 : existing.size();
        try { MetadataOrdering.validateInsertPosition(insertPosition, previousSize); }
        catch (IllegalArgumentException e) { return new Insertion(0, 0, e.getMessage()); }
        return new Insertion(insertPosition, previousSize, null);
    }

    private static Integer parseInsertPosition(JsonElement raw)
    {
        return raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isNumber()
            ? JsonNumbers.parseIntegralInt(raw.toString()) : null;
    }

    private static boolean isInsertionPath(List<String> path)
    {
        if (path.isEmpty()) return false;
        return Set.of("filter", "selection", "order", "conditionalAppearance", KEY_ITEMS)
            .contains(path.get(path.size() - 1));
    }

    private static EList<?> insertionItems(DataCompositionSettings settings, List<String> path)
    {
        if (path.isEmpty()) return null;
        EObject owner = DcsSettingsPath.resolveSettingsNode(settings, path.subList(0, path.size() - 1));
        Object target = owner == null ? null : DcsStructureWriter.feature(owner, path.get(path.size() - 1));
        if (target instanceof EList<?>) return (EList<?>)target;
        Object items = target instanceof EObject ? DcsStructureWriter.feature((EObject)target, KEY_ITEMS) : null;
        return items instanceof EList<?> ? (EList<?>)items : null;
    }

    static SettingsResult withTouched(SettingsResult result)
    {
        return result.isSuccess() ? SettingsResult.success(result.settings(), true) : result;
    }

    private record Insertion(int insertPosition, int previousSize, String error)
    {
        String moveAddedItems(EList<?> items)
        {
            if (items == null || items.size() <= previousSize)
                return "insertPosition '" + insertPosition
                    + "' needs new items. Pass items to append at the addressed collection, or omit insertPosition.";
            int added = items.size() - previousSize;
            for (int i = 0; i < added; i++) items.move(insertPosition - 1 + i, previousSize + i);
            return null;
        }
    }
}
