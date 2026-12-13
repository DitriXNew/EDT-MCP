/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.PredefinedDeleteReferences.findTopContainer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Resolves the canonical target, nested subsystems and their registering container. */
public final class DeleteTarget
{
    private DeleteTarget()
    {
    }

    /** The verifier must compare EDT's canonical registration text, even for Russian requests. */
    public static String deleteTargetFqn(MetadataNodeResolver.MetadataNode node, String requested)
    {
        String canonical = MetadataNodeResolver.resolvableAddressOf(node.object);
        return canonical == null ? requested : canonical;
    }

    /** A resolved nested-subsystem delete, or a refusal with no target. Package-visible for tests. */
    public static final class ChainTarget
    {
        public final Subsystem object;
        public final String fqn;
        public final String containerFqn;
        public final String error;

        private ChainTarget(Subsystem object, String fqn, String containerFqn, String error)
        {
            this.object = object;
            this.fqn = fqn;
            this.containerFqn = containerFqn;
            this.error = error;
        }
    }

    /**
     * Resolves a nested chain through the shared subsystem resolver, with no yo retry. The stored
     * parent links must spell the same address before any object can become a deletion target.
     * Call inside a BM read boundary for attached model objects; null keeps the generic path.
     */
    public static ChainTarget resolveNestedSubsystemTarget(MetadataScope scope, String normFqn)
    {
        String[] chain = SubsystemUtils.parseSubsystemPath(normFqn);
        if (chain == null || chain.length <= 1)
        {
            return null;
        }
        // The early check is the entry gate; this check is a backstop for other callers.
        // The same gate as create_metadata's nested branch, and FIRST: the parsed chain is built from
        // trimmed segments and drops a trailing empty one, so 'Subsystem.A.Subsystem.B.' or a padded
        // name would otherwise delete B and its descendants as if the address were well formed.
        String malformed = SubsystemUtils.malformedSegmentError(normFqn);
        if (malformed != null)
        {
            return new ChainTarget(null, null, null, malformed + " Nothing was deleted."); //$NON-NLS-1$
        }
        Subsystem leaf = SubsystemUtils.resolveInScope(scope, chain);
        if (leaf == null)
        {
            return new ChainTarget(null, null, null, SubsystemUtils.notFoundMessage(normFqn)
                + (scope == null ? "" : scope.addressingHint(normFqn))); //$NON-NLS-1$
        }
        SubsystemUtils.Lineage lineage = SubsystemUtils.lineage(leaf);
        if (!lineage.spells(chain))
        {
            return new ChainTarget(null, null, null, "Cannot delete '" + normFqn //$NON-NLS-1$
                + "': the stored lineage of this subsystem does not spell the address. " //$NON-NLS-1$
                + "Nothing was deleted. Check the parent links in EDT and use list_subsystems " //$NON-NLS-1$
                + "to verify the whole chain before retrying delete_metadata."); //$NON-NLS-1$
        }
        return new ChainTarget(leaf, lineage.chainFqn(), containerExportFqn(leaf.getParentSubsystem()), null);
    }

    /** Actionable not-found text shared by the generic path and its headless contract tests. */
    public static String nodeNotFound(String fqn)
    {
        int dot = fqn == null ? -1 : fqn.indexOf('.');
        if (dot > 0 && SubsystemUtils.isSubsystemTypeToken(fqn.substring(0, dot)))
        {
            return SubsystemUtils.notFoundMessage(fqn);
        }
        return "Node not found: " + fqn + ". " //$NON-NLS-1$ //$NON-NLS-2$
            + "Check the FQN: 'Type.Name' for a top object (e.g. 'Catalog.Products'), " //$NON-NLS-1$
            + "'Type.Name.Kind.Name' for a member (e.g. 'Document.Order.Attribute.Amount'). " //$NON-NLS-1$
            + "A nested subsystem uses 'Subsystem.<Parent>.Subsystem.<Child>' (repeatable to any depth). " //$NON-NLS-1$
            + "External data source members use 'ExternalDataSource.<X>.Table.<T>(.Field.<F>)' " //$NON-NLS-1$
            + "or 'ExternalDataSource.<X>.Function.<F>'. See get_tool_guide('create_metadata') for the kinds. " //$NON-NLS-1$
            + "Use get_metadata_objects to find an object's FQN."; //$NON-NLS-1$
    }

    /**
     * EDT cascades a subsystem delete, but its removal items may name only the parent. Collect the
     * descendants for the tool preview and human consent inside a BM read boundary, using the lineage's
     * spelling. A proxy has no usable name; identity tracking bounds a broken child-list cycle.
     */
    static List<String> nestedSubsystems(Subsystem parent, String fqn)
    {
        List<String> descendants = new ArrayList<>();
        String canonical = SubsystemUtils.lineage(parent).chainFqn();
        List<Map.Entry<Subsystem, String>> pending = new ArrayList<>();
        pending.add(Map.entry(parent, canonical == null ? fqn : canonical));
        Set<Subsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(parent);
        for (int index = 0; index < pending.size(); index++)
        {
            Map.Entry<Subsystem, String> entry = pending.get(index);
            for (Subsystem child : entry.getKey().getSubsystems())
            {
                if (child == null || child.eIsProxy())
                {
                    continue;
                }
                String name = child.getName();
                if (name == null || name.isEmpty() || !seen.add(child))
                {
                    continue;
                }
                String childFqn = entry.getValue() + "." //$NON-NLS-1$
                    + SubsystemUtils.chainFqn(new String[] {name}, 1);
                descendants.add(childFqn);
                pending.add(Map.entry(child, childFqn));
            }
        }
        return descendants;
    }

    /**
     * The FQN of the top object whose {@code .mdo} REGISTERS the node being deleted - the file that
     * has to be rewritten for the deletion to be complete on disk.
     * <p>
     * Taken from the model, never derived from the caller's FQN string:
     * {@link MetadataNodeResolver.MetadataNode#owner} is the {@code Configuration} for a top object
     * and the owning {@code MdObject} for a member, and {@link #findTopContainer} climbs a member's
     * owner to the top object it is serialized into (a WebService operation parameter's owner is the
     * operation, whose file is the web service's). So a top-object delete names
     * {@code Configuration.mdo} and a member delete names the owning object's own {@code .mdo}.
     * <p>
     * Returns {@code null} when the container is not a BM object or its container chain has no top
     * (both mean "nothing here we can name"), and the caller then submits nothing rather than
     * guessing.
     *
     * Package-visible: which file a delete has to rewrite is the whole decision here, and it is not
     * observable from the tool's JSON result.
     *
     * @param owner the resolved node's container
     * @return the container's top-object FQN, or {@code null}
     */
    public static String containerExportFqn(EObject owner)
    {
        if (!(owner instanceof IBmObject))
        {
            return null;
        }
        IBmObject top = findTopContainer((IBmObject)owner);
        return top == null ? null : top.bmGetFqn();
    }
}
