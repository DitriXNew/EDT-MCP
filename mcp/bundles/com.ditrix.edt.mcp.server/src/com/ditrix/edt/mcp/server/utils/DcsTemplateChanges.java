/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_REMOVE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_REPLACE;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.ACTION_UPSERT;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com._1c.g5.v8.dt.dcs.model.schema.DcsFactory;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter.State;
import com.google.gson.JsonObject;

/** Stages named template edits on new or copied descriptions without modifying attached objects. */
final class DcsTemplateChanges
{
    private DcsTemplateChanges()
    {
        // Utility class
    }

    static String upsert(State state, JsonObject body, DcsTemplateBody.Context context,
        String path)
    {
        String name = DcsTemplateRequest.stringMember(body, DcsTemplateBody.KEY_NAME);
        if (name == null || name.isEmpty())
        {
            return "'" + path + ".name' is required: a template is created or found by its name."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        List<Integer> exact = state.templatesNamed(name, false);
        if (exact.size() > 1)
        {
            return "Template name '" + name + "' at '" + path + "' is ambiguous: " + exact.size() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + " templates carry it. Address one of them by index (" + state.selectors() + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (exact.size() == 1)
        {
            return changeTemplate(state, exact.get(0).intValue(), body, context, path, false);
        }
        String nameError = newNameError(state, name, -1, path);
        if (nameError != null) return nameError;
        DataCompositionSchemaTemplateDescription created =
            DcsFactory.eINSTANCE.createDataCompositionSchemaTemplateDescription();
        Set<String> references = new LinkedHashSet<>();
        String error = DcsTemplateBody.apply(created, body, context, path, false, references);
        if (error != null) return error;
        state.templates.add(created);
        state.wroteTemplate(created, references);
        if (created.getTemplate() == null)
        {
            state.warnings.add("Template '" + name + "' was created without rows; send rows to give it a body."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }

    static String changeNode(State state, String action, String selector, JsonObject body,
        DcsTemplateBody.Context context, DcsAddress address)
    {
        int index = state.templateIndex(selector);
        if (index < 0)
        {
            List<Integer> namesakes = state.templatesNamed(selector, false);
            return namesakes.size() > 1
                ? "Template name '" + selector + "' at '" + address + "' is ambiguous: " + namesakes.size() //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + " templates carry it, so the read addresses them by index. Address one of: " //$NON-NLS-1$
                    + state.selectors() + "." //$NON-NLS-1$
                : "No template '" + selector + "' exists at '" + address + "'. Existing: " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + state.selectors() + ". Re-run get and copy an address."; //$NON-NLS-1$
        }
        DataCompositionSchemaTemplateDescription stored = state.templates.get(index);
        String path = address.toString();
        if (ACTION_REMOVE.equals(action))
        {
            String referenced = templateReferenceError(state, stored.getName(), index, address);
            if (referenced != null) return referenced;
            state.templates.remove(index);
            state.templateCount++;
            return null;
        }
        if (ACTION_REPLACE.equals(action))
        {
            return replace(state, index, body, context, address);
        }
        if (ACTION_UPSERT.equals(action) && body.has(DcsTemplateBody.KEY_NAME)
            && !java.util.Objects.equals(DcsTemplateRequest.stringMember(body, DcsTemplateBody.KEY_NAME), stored.getName()))
        {
            return "action='upsert' at node '" + address + "' keeps the template's name '" + stored.getName() //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Omit body.name, or rename with action='update'."; //$NON-NLS-1$
        }
        return changeTemplate(state, index, body, context, path, true);
    }

    private static String replace(State state, int index, JsonObject body,
        DcsTemplateBody.Context context, DcsAddress address)
    {
        DataCompositionSchemaTemplateDescription stored = state.templates.get(index);
        String name = DcsTemplateRequest.stringMember(body, DcsTemplateBody.KEY_NAME);
        if (body.has(DcsTemplateBody.KEY_NAME) && !java.util.Objects.equals(name, stored.getName()))
        {
            return "action='replace' at '" + address + "' keeps the template's name '" + stored.getName() //$NON-NLS-1$ //$NON-NLS-2$
                + "'; body.name is '" + name + "'. Omit name, or rename with action='update'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        DataCompositionSchemaTemplateDescription replacement =
            DcsFactory.eINSTANCE.createDataCompositionSchemaTemplateDescription();
        replacement.setName(stored.getName());
        Set<String> references = new LinkedHashSet<>();
        String error = DcsTemplateBody.apply(replacement, body, context, address.toString(), true, references);
        if (error != null) return error;
        state.templates.set(index, replacement);
        state.wroteTemplate(replacement, references);
        return null;
    }

    /** A partial change of a stored template: rename, rows, a cells patch, parameters. */
    private static String changeTemplate(State state, int index, JsonObject body,
        DcsTemplateBody.Context context, String path, boolean renameAllowed)
    {
        DataCompositionSchemaTemplateDescription stored = state.templates.get(index);
        String refusal = discardedPart(stored, context, body, path);
        if (refusal != null) return refusal;
        String newName = DcsTemplateRequest.stringMember(body, DcsTemplateBody.KEY_NAME);
        boolean rename = newName != null && !newName.equals(stored.getName());
        if (rename)
        {
            if (!renameAllowed)
            {
                return "'" + path + "' cannot rename template '" + stored.getName() + "'."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            String nameError = newNameError(state, newName, index, path);
            if (nameError != null) return nameError;
            String referenced = templateReferenceError(state, stored.getName(), index,
                state.templateAddress(index));
            if (referenced != null) return referenced;
        }
        DataCompositionSchemaTemplateDescription changed = EcoreUtil.copy(stored);
        Set<String> references = new LinkedHashSet<>();
        String error = DcsTemplateBody.apply(changed, body, context, path, false, references);
        if (error != null) return error;
        state.templates.set(index, changed);
        state.wroteTemplate(changed, references);
        return null;
    }

    private static String discardedPart(DataCompositionSchemaTemplateDescription stored,
        DcsTemplateBody.Context context, JsonObject body, String path)
    {
        boolean rows = body.has(DcsTemplateBody.KEY_ROWS);
        String discarded = DcsTemplateBody.partRefusal(stored, context, rows, false);
        String part = DcsTemplateBody.KEY_ROWS;
        if (discarded == null && body.has(DcsTemplateBody.KEY_PARAMETERS))
        {
            discarded = DcsTemplateBody.partRefusal(stored, context, false, true);
            part = DcsTemplateBody.KEY_PARAMETERS;
        }
        if (discarded != null)
        {
            return "'" + path + "' would discard stored " + part //$NON-NLS-1$ //$NON-NLS-2$
                + " of template '" + stored.getName() + "' that this writer cannot restate: " + discarded //$NON-NLS-1$ //$NON-NLS-2$
                + ". Nothing was written. Patch single cells with body.cells, or carry the schema " //$NON-NLS-1$
                + "through the lossless XML channel (action='replace', type='schema', body={xml:...})."; //$NON-NLS-1$
        }
        return null;
    }

    private static String newNameError(State state, String name, int self, String path)
    {
        if (name == null || name.isEmpty())
        {
            return "'" + path + ".name' must be a non-empty template name."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (DcsAddress.isZeroBasedIndex(name))
        {
            return "Template name '" + name + "' at '" + path + "' reads as an index, so the read could " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "not address the template by it. Give it a name that is not a number."; //$NON-NLS-1$
        }
        for (int i : state.templatesNamed(name, true))
        {
            if (i != self)
            {
                return "Template name '" + name + "' at '" + path + "' collides with the existing template '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + state.templates.get(i).getName() + "' (names are compared case-insensitively). " //$NON-NLS-1$
                    + "Choose another name, or address that template to change it."; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * Refuses removing or renaming a template that a binding, field template or resource
     * template of the schema still names - unless another template keeps that exact name.
     */
    private static String templateReferenceError(State state, String name, int index, DcsAddress address)
    {
        if (name == null || name.isEmpty()) return null;
        for (int i : state.templatesNamed(name, false))
        {
            if (i != index) return null;
        }
        return DcsMutationGuard.referenceError(state.schema, address, "template", name); //$NON-NLS-1$
    }
}
