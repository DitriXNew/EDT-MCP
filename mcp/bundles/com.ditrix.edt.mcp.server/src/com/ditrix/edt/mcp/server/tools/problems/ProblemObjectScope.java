/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

/** Resolves stored spellings for metadata objects and their members. */
final class ProblemObjectScope
{
    private ProblemObjectScope()
    {
    }

    /**
     * Whether {@code fqn} addresses a family the {@code objectFqns} filter cannot scope, and why.
     *
     * <p>The only such family today is an XDTO MEMBER. The filter can only compare against
     * {@link com._1c.g5.v8.dt.validation.marker.Marker#getObjectPresentation()}, and EDT reports every problem of an XDTO package on
     * the package content ({@code XDTOPackage.<Package>.Package}) - never on an ObjectType or a
     * Property. A member address therefore cannot match anything by construction, which is a
     * different fact from "this member does not exist" and must not be reported as one.</p>
     *
     * @param fqn the requested address, as the caller wrote it
     * @return the reason, or {@code null} when the address belongs to a supported family
     */
    static String unsupportedAddressReason(String fqn)
    {
        if (XdtoWriter.parseMemberRef(MetadataTypeUtils.normalizeFqn(fqn)) != null)
        {
            return "XDTO members cannot scope a problem query: EDT reports every problem of an XDTO" //$NON-NLS-1$
                + " package on the package itself (location 'XDTOPackage.<Package>.Package')," //$NON-NLS-1$
                + " never on an ObjectType or a Property, so this address can never match a" //$NON-NLS-1$
                + " marker. Scope to the package instead ('XDTOPackage.<Package>'), or call" //$NON-NLS-1$
                + " validate_xdto_package."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The parsed form-MEMBER reference of {@code normFqn}, or {@code null} when the address is not a
     * form member. A form OBJECT ({@code Type.Object.Form.Name} / {@code CommonForm.Name}) is NOT a
     * member: it is decided against the mdclass model like any other node.
     *
     * @param normFqn the type-normalized address
     * @return the member reference, or {@code null}
     */
    static FormElementWriter.FormMemberRef formMemberRefOf(String normFqn)
    {
        if (FormMemberAddress.parseFormPath(normFqn) != null)
        {
            return null;
        }
        return FormMemberAddress.parse(normFqn);
    }

    /**
     * The spelling {@code normFqn} really resolved to in {@code metadataScope}, dispatching to the
     * specialized resolver of the address family it belongs to, or {@code null} when it resolves to
     * nothing. Form MEMBERS are NOT decided here (see {@link ProblemFormScope#formMemberScopeSpellings}); every
     * other supported family is.
     *
     * <p>The STORED spelling is returned, not the probed one, because it is what scopes the marker
     * scan. Every family here is asked EXACTLY, so the probe IS the stored spelling (case aside,
     * which the lowercased filter variants already absorb) - except a Subsystem chain, whose own
     * resolver reports the stored names of every level it walked.</p>
     *
     * <p>Yo (U+0451) tolerance belongs to the CALLER, which enumerates the spellings and probes each
     * one exactly. A resolver that retried internally would answer the as-typed probe with a
     * differently spelled node; the caller would stop enumerating on that hit, scope the scan by a
     * name the model does not store, and never look for the other nodes the address can mean.</p>
     *
     * <p>Call inside a BM read transaction bound to this project's model.</p>
     *
     * @param metadataScope the metadata root to resolve against
     * @param normFqn the type-normalized address
     * @return the resolved (stored) spelling, or {@code null} when the address resolves to nothing
     */
    static Set<String> resolvedSpellings(MetadataScope metadataScope, String normFqn)
    {
        if (!ProblemProjects.belongsToProjectKind(metadataScope, normFqn))
        {
            // A linked base configuration belongs to another project, never to this scope.
            return Collections.emptySet();
        }
        // A Subsystem chain nests the same kind token repeatedly, which the generic child-feature
        // navigation does not model - SubsystemUtils owns that grammar. It is also the only family
        // whose depth is UNBOUNDED, so its yo fallback is applied level by level (linear, and it
        // never builds a combination) rather than by probing whole-address spellings.
        if (SubsystemUtils.parseSubsystemPath(normFqn) != null)
        {
            return subsystemSpellings(metadataScope, normFqn);
        }
        // A predefined item is not an mdclass child either: it lives in the owner's predefined tree.
        PredefinedWriter.PredefinedRef predefined = PredefinedWriter.parseRef(normFqn);
        if (predefined != null)
        {
            return predefinedSpellings(metadataScope, normFqn, predefined);
        }
        // A FORM object: the mdclass metamodel deliberately does not lead into the form package, so
        // the shared node resolver cannot navigate the Form kind - the form reader can.
        String formPath = FormMemberAddress.parseFormPath(normFqn);
        if (formPath != null)
        {
            return FormStructureReader.resolveMdForm(metadataScope, formPath) != null
                ? Collections.singleton(normFqn) : Collections.<String> emptySet();
        }
        return MetadataNodeResolver.resolveExisting(metadataScope, normFqn) != null
            ? Collections.singleton(normFqn) : Collections.<String> emptySet();
    }

    /**
     * Rebuilds a subsystem chain address with the STORED names, keeping the caller's own kind tokens
     * (the bilingual expansion translates those later anyway).
     *
     * @param normFqn the requested chain address
     * @param storedNames the names as the model really stores them, one per level
     * @return the address with every name replaced by its stored spelling
     */
    private static String storedSubsystemFqn(String normFqn, String[] storedNames)
    {
        String[] segments = normFqn.split("\\.", -1); //$NON-NLS-1$
        for (int level = 0; level < storedNames.length; level++)
        {
            segments[level * 2 + 1] = storedNames[level];
        }
        return String.join(".", segments); //$NON-NLS-1$
    }

    private static Set<String> subsystemSpellings(MetadataScope metadataScope, String normFqn)
    {
        Configuration config = metadataScope.configuration();
        if (config == null)
        {
            return Collections.emptySet();
        }
        Set<String> chains = new LinkedHashSet<>();
        for (String[] stored : SubsystemUtils.resolveStoredChain(config, normFqn))
        {
            // EVERY real chain the address can mean scopes the scan (see resolveStoredChain).
            chains.add(storedSubsystemFqn(normFqn, stored));
        }
        return chains;
    }

    private static Set<String> predefinedSpellings(MetadataScope metadataScope, String normFqn,
        PredefinedWriter.PredefinedRef predefined)
    {
        Configuration config = metadataScope.configuration();
        if (config == null)
        {
            return Collections.emptySet();
        }
        MetadataNodeResolver.MetadataNode owner =
            MetadataNodeResolver.resolveExisting(config, predefined.ownerFqn());
        if (owner == null)
        {
            return Collections.emptySet();
        }
        // EXACT: the lenient findByName would answer the as-typed probe for an item stored
        // under the other yo spelling, ending the caller's enumeration on the first owner and
        // hiding the problems of every other item that address can mean.
        PredefinedItem item = PredefinedLookup.findByNameExact(owner.object, predefined.itemName);
        return item == null ? Collections.<String> emptySet()
            : Collections.singleton(normFqn);
    }
}
