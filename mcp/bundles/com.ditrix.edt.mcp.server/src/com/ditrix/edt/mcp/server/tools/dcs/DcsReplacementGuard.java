/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.DcsAddress;
import com.ditrix.edt.mcp.server.utils.DcsMutationGuard;
import com.ditrix.edt.mcp.server.utils.DcsPresentationParser;
import com.ditrix.edt.mcp.server.utils.DcsPlatformParameters;
import com.ditrix.edt.mcp.server.utils.DcsSettingsPath;
import com.ditrix.edt.mcp.server.utils.DcsSettingsWriter;
import com.ditrix.edt.mcp.server.utils.DcsWriterCatalogues;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com.ditrix.edt.mcp.server.utils.StyleValueBuilder;
import com.google.gson.JsonObject;

/** Evaluates whole-root and scoped replacement refusals against live catalogues. */
final class DcsReplacementGuard
{
    private static final String VARIANTS = "variants"; //$NON-NLS-1$

    private DcsReplacementGuard() { }

    /** Uses the root's writer catalogue; the source seam also exercises tool routing headlessly. */
    static DcsWriterCatalogues replaceCatalogues(TargetKind kind, Version version,
        DcsPresentationParser.LanguageContext languages, DcsWriterCatalogues.Source source)
    {
        return replaceCatalogues(kind, version, languages, source, null);
    }

    /** {@link #replaceCatalogues(TargetKind, Version, DcsPresentationParser.LanguageContext, DcsWriterCatalogues.Source)} with the writers' named colors. */
    static DcsWriterCatalogues replaceCatalogues(TargetKind kind, Version version,
        DcsPresentationParser.LanguageContext languages, DcsWriterCatalogues.Source source,
        StyleValueBuilder.NamedColorResolver namedColors)
    {
        DcsSettingsWriter.AppearanceCatalogue appearance;
        if (kind == TargetKind.FORM)
        {
            appearance = DcsSettingsWriter.AppearanceCatalogue.FORM;
        }
        else if (kind == TargetKind.DYNAMIC_LIST)
        {
            appearance = DcsSettingsWriter.AppearanceCatalogue.DYNAMIC_LIST;
        }
        else
        {
            appearance = DcsSettingsWriter.AppearanceCatalogue.SCHEMA;
        }
        if (source == null)
        {
            return DcsPlatformParameters.catalogues(version, languages, appearance, namedColors);
        }
        return new DcsWriterCatalogues(version, appearance,
            languages == null ? "en" : languages.resolvedCode(), languages, namedColors, source); //$NON-NLS-1$
    }

    /** Body-aware scope for natural-key variants and concrete types at explicit settings roots. */
    static String replaceRefusal(EObject whole, EObject settingsRoot, String type,
        DcsAddress address, DcsWriterCatalogues catalogues, JsonObject body)
    {
        List<String> segments = address.segments();
        if ("variant".equals(type) && whole instanceof DataCompositionSchema //$NON-NLS-1$
            && (segments.isEmpty() || segments.size() <= 2 && VARIANTS.equals(segments.get(0))))
        {
            String name = DcsSettingsWriter.variantReplacementName((DataCompositionSchema)whole, address, body);
            if (name == null) return null; // A new variant discards no existing subtree.
            DcsAddress target = DcsAddress.parse(DcsAddress.render(address.rootFqn(),
                List.of(VARIANTS, name))).address();
            return DcsMutationGuard.replaceError(whole, target, catalogues);
        }
        return replaceSettingsRefusal(whole, settingsRoot, type, address, catalogues, segments);
    }

    private static String replaceSettingsRefusal(EObject whole, EObject settingsRoot, String type,
        DcsAddress address, DcsWriterCatalogues catalogues, List<String> segments)
    {
        List<String> defaultPath = DcsSettingsPath.defaultPath(type);
        boolean settingsTarget = whole instanceof DynamicListExtInfo
            ? segments.equals(List.of("listSettings")) //$NON-NLS-1$
            : whole instanceof DataCompositionSchema && (segments.equals(List.of("defaultSettings")) //$NON-NLS-1$
                || segments.size() == 3 && VARIANTS.equals(segments.get(0))
                    && "settings".equals(segments.get(2))); //$NON-NLS-1$
        if (settingsTarget && !defaultPath.isEmpty())
        {
            List<String> scoped = new ArrayList<>(segments);
            scoped.addAll(defaultPath);
            address = DcsAddress.parse(DcsAddress.render(address.rootFqn(), scoped)).address();
        }
        return replaceRefusal(whole, settingsRoot, type, address, catalogues);
    }

    /**
     * The unmodellable-content refusal for a replace, scoped to the node the planner will actually
     * rewrite.
     *
     * <p>A concrete settings type addressed at a BARE root (action='replace', type='selection')
     * resolves to that type's default settings path, but the address itself still carries no
     * pointer - so checking it against the whole document treated every unmodellable node anywhere
     * as a descendant. Scope concrete settings types and userSettings to their settings root, and
     * variant to the schema's variants collection, even when the target settings root is absent.
     * A pointer below a dynamic list's non-containment {@code listSettings} reference must likewise
     * be scanned against the actual settings object, with that leading segment removed so the
     * target address and the addresses produced by the subtree scan share the same root.</p>
     *
     * @param whole the whole schema or ext-info used for pointer and collection-scoped checks
     * @param settingsRoot the settings the bare-root form resolves into, possibly {@code null}
     * @param type the requested type token
     * @param address the caller's address
     * @param catalogues the platform catalogue snapshot shared by this mutation
     * @return the refusal message, or {@code null} when nothing blocks the replacement
     */
    static String replaceRefusal(EObject whole, EObject settingsRoot, String type,
        DcsAddress address, DcsWriterCatalogues catalogues)
    {
        if (!address.hasPointer())
        {
            return replaceRootRefusal(whole, settingsRoot, type, address, catalogues);
        }
        else if (whole instanceof DynamicListExtInfo && settingsRoot != null
            && !address.segments().isEmpty()
            && "listSettings".equals(address.segments().get(0))) //$NON-NLS-1$
        {
            // unmodellableNodes(settingsRoot, rootFqn) renders the settings object's children as
            // rootFqn#/items/..., not rootFqn#/listSettings/items/.... Scope with the pointer
            // relative to listSettings or replaceError's prefix comparison will match nothing.
            List<String> relative = address.segments().subList(1, address.segments().size());
            DcsAddress.ParseResult parsed = DcsAddress.parse(
                DcsAddress.render(address.rootFqn(), relative));
            if (parsed.isSuccess())
            {
                return DcsMutationGuard.replaceError(settingsRoot, parsed.address(), catalogues);
            }
        }
        return DcsMutationGuard.replaceError(whole, address, catalogues);
    }

    private static String replaceRootRefusal(EObject whole, EObject settingsRoot, String type,
        DcsAddress address, DcsWriterCatalogues catalogues)
    {
        if ("variant".equals(type)) //$NON-NLS-1$
        {
            DcsAddress.ParseResult parsed = DcsAddress.parse(
                DcsAddress.render(address.rootFqn(), List.of(VARIANTS)));
            if (parsed.isSuccess())
            {
                return DcsMutationGuard.replaceError(whole, parsed.address(), catalogues);
            }
        }
        if ("userSettings".equals(type)) //$NON-NLS-1$
        {
            // DynamicListExtInfo.listSettings is not an EMF containment, so scan the actual
            // settings object rather than trying to reach it by walking the whole ext-info.
            return DcsMutationGuard.replaceError(settingsRoot, address, catalogues);
        }
        List<String> scoped = DcsSettingsPath.defaultPath(type);
        if (!scoped.isEmpty())
        {
            if (settingsRoot == null)
            {
                return null;
            }
            DcsAddress.ParseResult parsed =
                DcsAddress.parse(DcsAddress.render(address.rootFqn(), scoped));
            if (parsed.isSuccess())
            {
                return DcsMutationGuard.replaceError(settingsRoot, parsed.address(), catalogues);
            }
        }
        return DcsMutationGuard.replaceError(whole, address, catalogues);
    }
}
