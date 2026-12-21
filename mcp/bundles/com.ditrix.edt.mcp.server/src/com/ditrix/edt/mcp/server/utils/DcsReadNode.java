/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsNodeTypes.TYPE_DYNAMIC_LIST;
import static com.ditrix.edt.mcp.server.utils.DcsNodeTypes.TYPE_SCHEMA;
import static com.ditrix.edt.mcp.server.utils.DcsReadCollections.CollectionRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_ITEMS;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY;
import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.FEATURE_QUERY_TEXT;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadProjection.Result;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/** Selects the renderer for an addressed schema, form, list or settings node. */
final class DcsReadNode
{
    private static final String TYPE = "Type '"; //$NON-NLS-1$

    private DcsReadNode() {}

    /** The caller's page size (or {@code null}), the page offset, and the character budget of one page. */
    record PageWindow(Integer limit, int offset, int maxPageChars)
    {
    }

    static Result renderRoot(TargetKind kind, EObject root, String type, String language, PageWindow page,
        String canonicalRoot)
    {
        Integer limit = page.limit();
        int offset = page.offset();
        int maxPageChars = page.maxPageChars();
        if (kind == TargetKind.FORM)
        {
            if (!DcsSettingsWriter.TYPE_CONDITIONAL_APPEARANCE.equals(type))
            {
                return typeMismatch(type, DcsSettingsWriter.TYPE_CONDITIONAL_APPEARANCE, canonicalRoot);
            }
            return Result.success(renderFormConditionalAppearance(canonicalRoot, root,
                language, DcsReadPages.characterPageLimit(limit, maxPageChars), offset, maxPageChars));
        }
        if (TYPE_SCHEMA.equals(type))
        {
            if (kind == TargetKind.DYNAMIC_LIST)
            {
                return typeMismatch(type, TYPE_DYNAMIC_LIST, canonicalRoot);
            }
            return Result.success(DcsReadSummary.renderSchemaSummary(canonicalRoot,
                root instanceof DataCompositionSchema ? (DataCompositionSchema)root : null,
                language, DcsReadPages.itemPageLimit(limit), offset, maxPageChars));
        }
        if (TYPE_DYNAMIC_LIST.equals(type))
        {
            if (kind != TargetKind.DYNAMIC_LIST)
            {
                return typeMismatch(type, TYPE_SCHEMA, canonicalRoot);
            }
            return Result.success(DcsReadSummary.renderDynamicListSummary(canonicalRoot, root, language,
                DcsReadPages.itemPageLimit(limit), offset, maxPageChars));
        }
        if ("userSettings".equals(type)) //$NON-NLS-1$
        {
            return Result.success(DcsReadPages.renderSettingsPage(canonicalRoot, kind, root, type, language,
                DcsReadPages.characterPageLimit(limit, maxPageChars), offset, maxPageChars));
        }
        return renderRootCollection(canonicalRoot, kind, root, type, language, page);
    }

    static Result renderTypeMismatch(String type, NodeRef node, String actualType)
    {
        if (node.value instanceof DataCompositionSettings && isStructureKind(type))
        {
            return settingsStructureTypeMismatch(type, node.address);
        }
        if (isStructureCollection(node) && isStructureKind(type))
        {
            return structureCollectionTypeMismatch(type, node.address);
        }
        return typeMismatch(type, actualType, node.address);
    }

    static Result renderResolvedNode(String type, String language, Integer limit, int offset,
        int maxPageChars, NodeRef node)
    {
        if (node.value instanceof List<?>)
        {
            return Result.success(DcsCollectionPages.renderCollectionPage(node.address, type, node.items, language,
                DcsReadPages.itemPageLimit(limit), offset, maxPageChars));
        }
        if ((TYPE_DYNAMIC_LIST.equals(type) && FEATURE_QUERY_TEXT.equals(node.collection))
            || ("dataSet".equals(type) && FEATURE_QUERY.equals(node.collection))) //$NON-NLS-1$
        {
            return Result.success(DcsReadPages.renderScalarPage(node.address, type,
                node.value == null ? "" : node.value.toString(), //$NON-NLS-1$
                DcsReadPages.characterPageLimit(limit, maxPageChars), offset, maxPageChars));
        }
        return Result.success(DcsReadPages.renderTextPage(node.address, type, DcsNodeDetails.renderFullNode(node, language),
            DcsReadPages.characterPageLimit(limit, maxPageChars), offset, false, maxPageChars));
    }

    private static String renderFormConditionalAppearance(String address, EObject appearance,
        String language, int limit, int offset, int maxPageChars)
    {
        String full;
        if (appearance == null)
        {
            full = "**Address:** `" + address //$NON-NLS-1$
                + "`\n\n_(conditional appearance is not present)_\n"; //$NON-NLS-1$
        }
        else
        {
            StringBuilder result = new StringBuilder();
            DcsSettingsOutline.appendObjectOutline(result, appearance, address, 0, language);
            full = result.toString();
        }
        return DcsReadPages.renderTextPage(address, DcsSettingsWriter.TYPE_CONDITIONAL_APPEARANCE, full, limit, offset, false,
            maxPageChars);
    }

    private static Result renderRootCollection(String rootFqn, TargetKind kind, EObject root,
        String type, String language, PageWindow page)
    {
        CollectionRef collection = DcsReadCollections.rootCollection(rootFqn, kind, root, type);
        if (collection.error != null)
        {
            return Result.failure(collection.error);
        }
        return Result.success(DcsCollectionPages.renderCollectionPage(collection.address, type, collection.items,
            language, DcsReadPages.itemPageLimit(page.limit()), page.offset(), page.maxPageChars()));
    }

    private static Result typeMismatch(String requested, String actual, String address)
    {
        return Result.failure(TYPE + requested + "' does not match target '" + address //$NON-NLS-1$
            + "' (its type is '" + actual + "'). Pass type='" + actual //$NON-NLS-1$ //$NON-NLS-2$
            + "', or change fqn to the collection/node for type='" + requested + "'."); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean isStructureCollection(NodeRef node)
    {
        return node.value instanceof List<?> && FEATURE_ITEMS.equals(node.collection)
            && node.owner instanceof DataCompositionSettings;
    }

    static boolean isStructureKind(String type)
    {
        return "grouping".equals(type) || "table".equals(type) || "chart".equals(type); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private static Result structureCollectionTypeMismatch(String requested, String address)
    {
        return Result.failure(TYPE + requested + "' does not match structure collection '" //$NON-NLS-1$
            + address + "' for a read. It is polymorphic (groupings, tables and charts), so read this " //$NON-NLS-1$
            + "same address with type='userSettings'; read one structure item by its own type at '" //$NON-NLS-1$
            + address + "/<index>'. For a write, type='" + requested //$NON-NLS-1$
            + "' is accepted at this same address because the write type describes the body, " //$NON-NLS-1$
            + "not the collection target."); //$NON-NLS-1$
    }

    private static Result settingsStructureTypeMismatch(String requested, String address)
    {
        String collection = address + "/items"; //$NON-NLS-1$
        return Result.failure(TYPE + requested + "' does not match settings target '" //$NON-NLS-1$
            + address + "' for a read (its type is 'userSettings'). Its structure collection is '" //$NON-NLS-1$
            + collection + "' and reads with type='userSettings'; read one structure item by its " //$NON-NLS-1$
            + "own type at '" + collection + "/<index>'. For a write, type='" + requested //$NON-NLS-1$ //$NON-NLS-2$
            + "' is accepted at this same settings address because the write type describes the " //$NON-NLS-1$
            + "body, not the settings target."); //$NON-NLS-1$
    }
}
