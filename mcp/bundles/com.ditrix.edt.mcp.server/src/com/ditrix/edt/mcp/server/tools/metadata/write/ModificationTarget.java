/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

public final class ModificationTarget
{
    private ModificationTarget() { }

    /**
     * The resolved modify target (built by {@link #resolveModifyTarget}): the resolved metadata node
     * plus the FQN to use downstream (the yo-normalized form when the fallback resolved), or a ready
     * JSON {@link #error} when the node was not found. Exactly one of {@code node} / {@code error}
     * is non-null.
     */
    public static final class ResolvedTarget
    {
        /** A ready {@link ToolResult#error} JSON when the node was not found, else {@code null}. */
        public final String error;
        /** The resolved node (with a non-null {@code object}), or {@code null} on error. */
        public final MetadataNodeResolver.MetadataNode node;
        /** The FQN to use downstream, or {@code null} on error. */
        public final String normFqn;

        private ResolvedTarget(String error, MetadataNodeResolver.MetadataNode node, String normFqn)
        {
            this.error = error;
            this.node = node;
            this.normFqn = normFqn;
        }

        public static ResolvedTarget notFound(String error)
        {
            return new ResolvedTarget(error, null, null);
        }

        public static ResolvedTarget of(MetadataNodeResolver.MetadataNode node, String normFqn)
        {
            return new ResolvedTarget(null, node, normFqn);
        }
    }

    /** Ends a refusal that is decided before anything is written. */
    static final String NOTHING_CHANGED = " Nothing was changed."; //$NON-NLS-1$

    /**
     * The shared refusal of a malformed subsystem chain request ({@link SubsystemUtils#malformedChainError}),
     * as this tool words it, or {@code null}. Asked before the project context is resolved, so the
     * tolerant vendor-support lookup never runs on the trimmed reading of such an address, and again
     * by {@link #resolveModifyTarget}. Package-visible for tests.
     */
    public static String malformedChainRefusal(String normFqn)
    {
        String malformed = SubsystemUtils.malformedChainError(normFqn);
        return malformed == null ? null : ToolResult.error(malformed + NOTHING_CHANGED).toJson();
    }

    /**
     * Resolves the modify target with the exact-first / yo-fallback strategy (create_metadata
     * normalizes 'yo'->'ye' in names by default, so the resolver retries the normalized FQN when the
     * exact one misses). Returns a {@link ResolvedTarget} carrying the resolved node + the FQN to
     * use downstream, or a ready JSON {@link ResolvedTarget#error} when the node does not exist.
     * Extracted verbatim from {@link ModifyMetadataService#executeOnUiThread}.
     */
    public static ResolvedTarget resolveModifyTarget(MetadataScope scope, String fqn, String normFqn)
    {
        // A NESTED subsystem is a separate top object its parent only refers to, so the containment
        // grammar below has no step to it (issue #897): it is resolved by its chain, through the same
        // shared descent create / delete / get_metadata_details use, and refused by the subsystem texts.
        // A subsystem chain request that is no well-formed chain is refused by the shared rule, never
        // resolved by its trimmed reading or answered by the generic "not found".
        String malformed = malformedChainRefusal(normFqn);
        if (malformed != null)
        {
            return ResolvedTarget.notFound(malformed);
        }
        boolean nested = SubsystemUtils.nestedChain(normFqn) != null;
        MetadataNodeResolver.ResolvedNode resolved = nested
            ? MetadataNodeResolver.resolveNestedSubsystem(scope, normFqn, true)
            : MetadataNodeResolver.resolveExistingWithYoFallback(scope, normFqn);
        MetadataNodeResolver.MetadataNode node = resolved.node;
        if (node == null || node.object == null)
        {
            return ResolvedTarget.notFound(ToolResult.error(nested
                ? SubsystemUtils.notFoundMessage(fqn) + MetadataNodeResolver.yoNotFoundHint(normFqn)
                    + scope.addressingHint(normFqn)
                : nodeNotFoundMessage(scope, fqn, normFqn)).toJson());
        }
        if (resolved.yoFallback)
        {
            Log.info("modify_metadata: '" + normFqn //$NON-NLS-1$
                + "' did not resolve exactly; proceeding with its yo-normalized form '" //$NON-NLS-1$
                + resolved.fqn + "'"); //$NON-NLS-1$
            normFqn = resolved.fqn;
        }
        // A nested subsystem goes on under its canonical chain, whatever language the tokens were
        // typed in: the reply and the routing downstream name it the way EDT and list_subsystems do.
        return ResolvedTarget.of(node, nested ? resolved.fqn : normFqn);
    }

    /**
     * The refusal of a modify target that resolves to no node: the address forms this tool takes - the
     * configuration root's own among them (issue #741) - and where to find an FQN. Package-visible for
     * tests.
     *
     * @param scope the project's resolution root
     * @param fqn the address as the caller wrote it
     * @param normFqn the normalized address
     * @return the message
     */
    public static String nodeNotFoundMessage(MetadataScope scope, String fqn, String normFqn)
    {
        return "Node not found: " + fqn + ". Use 'Type.Name' for a top object, " //$NON-NLS-1$ //$NON-NLS-2$
            + "'Type.Name.Kind.Name' for a member, or '" + ConfigurationRoot.FQN + "' for the " //$NON-NLS-1$ //$NON-NLS-2$
            + "configuration root. Use get_metadata_objects to find an FQN." //$NON-NLS-1$
            + (normFqn != null && normFqn.startsWith("ExternalDataSource.") //$NON-NLS-1$
                ? " External data source members use 'ExternalDataSource.<X>.Table.<T>(.Field.<F>)' " //$NON-NLS-1$
                    + "or 'ExternalDataSource.<X>.Function.<F>'." : "") //$NON-NLS-1$ //$NON-NLS-2$
            // A short 'Subsystem.<Child>' of a subsystem that exists only nested (issue #929).
            + SubsystemUtils.nestedNamesakesHint(scope, normFqn)
            + MetadataNodeResolver.yoNotFoundHint(normFqn)
            + scope.addressingHint(normFqn);
    }

    public static MetadataNodeResolver.MetadataNode resolveGenericWriteNode(MetadataScope scope, String fqn)
    {
        var root = ConfigurationRoot.resolve(scope, fqn);
        if (root != null)
        {
            return root.node;
        }
        // An owned form's metadata object, which the child grammar below has no step to (issue #995).
        if (FormMemberAddress.parseFormObjectCreate(fqn) != null)
        {
            return MetadataNodeResolver.formNode(scope, FormMemberAddress.parseFormPath(fqn));
        }
        // The address resolveModifyTarget handed on: a nested subsystem's canonical chain (issue #897).
        return SubsystemUtils.nestedChain(fqn) != null
            ? MetadataNodeResolver.resolveNestedSubsystem(scope, fqn, false).node
            : MetadataNodeResolver.resolveExisting(scope, fqn);
    }

    /**
     * Holds the BM re-fetch strategy resolved for the modify transaction: the {@code topBmId} of the
     * re-fetchable top object plus, for a member node, the owning {@code memberFeature} and the leaf's
     * {@code memberName} to re-navigate by name inside the tx. {@link #error} is non-null (a ready JSON
     * error) when the target / top object is not a BM object.
     */
    static final class BmFetchPlan
    {
        long topBmId;
        EStructuralFeature memberFeature;
        String memberName;
        String error;

        /**
         * Re-navigates to the EObject that the prepared changes must be applied to, INSIDE the write
         * transaction: re-fetches the TOP object by {@code topBmId} and, for a member, re-navigates to
         * the leaf's owner and then to the leaf BY NAME. Read-only resolution (no eSet) - the actual
         * mutation stays in the caller's apply loop. Throws the SAME {@link RuntimeException}s as before
         * (target / owner / member not found), which propagate to the same catch and roll the tx back.
         * Extracted verbatim from {@link ModifyMetadataService#executeOnUiThread}'s transaction body.
         */
        EObject resolveApplyTarget(IBmTransaction tx, String[] parts)
        {
            EObject top = (EObject)tx.getObjectById(topBmId);
            if (top == null)
            {
                throw new RuntimeException("Target not found in transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
            }
            if (memberFeature == null)
            {
                return top;
            }
            EObject owner = MetadataNodeResolver.resolveOwnerInTx(top, parts);
            if (owner == null)
            {
                throw new RuntimeException("Could not re-navigate to the owner inside the transaction"); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
            }
            EObject applyTo = childByName(owner, memberFeature, memberName);
            if (applyTo == null)
            {
                throw new RuntimeException("Member not found in transaction: " + memberName); //$NON-NLS-1$ // NOSONAR propagates checked exceptions across the reflective boundary by design
            }
            return applyTo;
        }

        private static EObject childByName(EObject owner, EStructuralFeature feature, String name)
        {
            Object value = owner.eGet(feature);
            if (value instanceof EList<?>)
            {
                for (Object element : (EList<?>)value)
                {
                    if (element instanceof MdObject child && name.equalsIgnoreCase(child.getName()))
                    {
                        return child;
                    }
                }
            }
            return null;
        }
    }

    /**
     * Resolves the BM re-fetch strategy for the modify transaction (see {@link BmFetchPlan}). Only TOP
     * objects are re-fetchable by bmId; for a member the TOP object's bmId is captured and the leaf is
     * re-navigated by name inside the tx. Side-effect-free: it only reads ids / features. Extracted
     * verbatim from {@link ModifyMetadataService#executeOnUiThread}; the caller re-checks {@link BmFetchPlan#error} and
     * returns it unchanged, preserving the original error cases.
     */
    static BmFetchPlan resolveBmFetchPlan(MetadataScope scope,
        MetadataNodeResolver.MetadataNode node, MdObject target, String[] parts)
    {
        BmFetchPlan plan = new BmFetchPlan();
        if (node.topLevel || ReferencedTopObjects.isReferencedTopCollection(node.feature))
        {
            if (!(target instanceof IBmObject))
            {
                plan.error = ToolResult.error("Target is not a BM object").toJson(); //$NON-NLS-1$
                return plan;
            }
            plan.topBmId = ((IBmObject)target).bmGetId();
            plan.memberFeature = null;
            plan.memberName = null;
        }
        else
        {
            MdObject topObject = scope.findObject(parts[0], parts[1]);
            if (!(topObject instanceof IBmObject))
            {
                plan.error = ToolResult.error("Top object is not a BM object").toJson(); //$NON-NLS-1$
                return plan;
            }
            plan.topBmId = ((IBmObject)topObject).bmGetId();
            plan.memberFeature = node.feature;
            plan.memberName = target.getName();
        }
        return plan;
    }
}
