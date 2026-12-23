/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsReadFeatures.parentAddress;
import static com.ditrix.edt.mcp.server.utils.DcsReadPages.MAX_PAGE_CHARS;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeRef;
import static com.ditrix.edt.mcp.server.utils.DcsReadPointers.NodeResolution;
import static com.ditrix.edt.mcp.server.utils.DcsValueSlots.VALUE_SLOTS;
import static com.ditrix.edt.mcp.server.utils.DcsValueSlots.ValueSlot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaDataSetField;
import com._1c.g5.v8.dt.dcs.model.schema.DataSet;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;

/**
 * Pure Markdown projection and pointer-resolution layer shared by report/template schemas and form
 * dynamic lists/conditional appearance. In particular, schema and dynamic-list roots reach
 * {@link #renderSettingsOutline} for their settings;
 * the tool layer only resolves a transaction-local root and adds the hash header.
 */
public final class DcsReadProjection
{
    private DcsReadProjection()
    {
        // utility class
    }

    /** Counts the model's root collections and concrete fields, including union/folder descendants. */
    public static SchemaCounts schemaCounts(DataCompositionSchema schema)
    {
        if (schema == null) return new SchemaCounts(0, 0, 0, 0, 0);
        int fields = 0;
        for (DataSet dataSet : schema.getDataSets())
        {
            var contents = dataSet.eAllContents();
            while (contents.hasNext())
            {
                if (contents.next() instanceof DataCompositionSchemaDataSetField) fields++;
            }
        }
        return new SchemaCounts(schema.getDataSources().size(), schema.getDataSets().size(), fields,
            schema.getParameters().size(), schema.getSettingsVariants().size());
    }

    /** Immutable transaction-local model census for XML import verification and confirmation. */
    public record SchemaCounts(int dataSources, int dataSets, int fields, int parameters, int variants)
    {
        @Override
        public String toString()
        {
            return "dataSources=" + dataSources + ", dataSets=" + dataSets //$NON-NLS-1$ //$NON-NLS-2$
                + ", fields=" + fields + ", parameters=" + parameters + ", variants=" + variants; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * What a caller asks to read under a DCS root.
     *
     * @param address parsed caller address
     * @param type requested contract type
     * @param language resolved language code
     */
    public record ReadRequest(DcsAddress address, String type, String language)
    {
    }

    /**
     * Projects a root summary, a paginated collection, or one fully resolved pointer node.
     *
     * @param rootFqn normalized DCS root FQN
     * @param kind resolved root kind
     * @param root transaction-local root object; a schema may be {@code null} when content is absent
     * @param request the caller's address, contract type and language
     * @param limit caller page size, or {@code null} when omitted
     * @param offset non-negative page offset
     * @return Markdown or an actionable failure
     */
    public static Result render(String rootFqn, TargetKind kind, EObject root, ReadRequest request,
        Integer limit, int offset)
    {
        return render(rootFqn, kind, root, request, limit, offset, MAX_PAGE_CHARS);
    }

    static Result render(String rootFqn, TargetKind kind, EObject root, ReadRequest request,
        Integer limit, int offset, int maxPageChars)
    {
        DcsAddress requestedAddress = request.address();
        String type = request.type();
        String language = request.language();
        String canonicalRoot = DcsAddress.render(rootFqn, Collections.<String> emptyList());
        if (requestedAddress == null)
        {
            return Result.failure("DCS address is missing. Pass an existing DCS root FQN."); //$NON-NLS-1$
        }
        if (!requestedAddress.hasPointer())
        {
            return DcsReadNode.renderRoot(kind, root, type, language,
                new DcsReadNode.PageWindow(limit, offset, maxPageChars), canonicalRoot);
        }

        if (root == null)
        {
            return Result.failure("Pointer '" + requestedAddress + "' cannot be resolved because DCS root '" //$NON-NLS-1$ //$NON-NLS-2$
                + rootFqn + "' has no " + (kind == TargetKind.FORM //$NON-NLS-1$
                    ? "conditional appearance" : "schema content") //$NON-NLS-1$ //$NON-NLS-2$
                + ". Create it first, then re-run dcs action='get'."); //$NON-NLS-1$
        }
        NodeResolution resolution = DcsReadPointers.resolvePointer(rootFqn, root, requestedAddress.segments());
        if (!resolution.isSuccess())
        {
            return Result.failure(resolution.error);
        }
        NodeRef node = resolution.node;
        String actualType = DcsNodeTypes.typeOf(node);
        if (actualType == null)
        {
            return Result.failure("DCS collection '" + node.address //$NON-NLS-1$
                + "' is not addressable by any public type. Read its parent '" //$NON-NLS-1$
                + parentAddress(node.address) + "' instead."); //$NON-NLS-1$
        }
        if (!type.equals(actualType))
        {
            return DcsReadNode.renderTypeMismatch(type, node, actualType);
        }
        return DcsReadNode.renderResolvedNode(type, language, limit, offset, maxPageChars, node);
    }

    /**
     * Renders the complete typed settings containment subtree. Report default/variant settings and
     * dynamic-list {@code listSettings} both call this exact method.
     *
     * @param address canonical address of the settings object
     * @param settings settings object, possibly {@code null}
     * @param language presentation language code
     * @return nested Markdown outline with an address on every model node
     */
    public static String renderSettingsOutline(String address, DataCompositionSettings settings,
        String language)
    {
        if (settings == null)
        {
            return "**Address:** `" + address + "`\n\n_(settings are not present)_\n"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        StringBuilder result = new StringBuilder();
        DcsSettingsOutline.appendObjectOutline(result, settings, address, 0, language);
        return result.toString();
    }

    /** Returns canonical addresses of nodes that refer to an identity being removed or renamed. */
    public static List<String> referenceAddresses(EObject root, String rootFqn, String kind,
        String identity)
    {
        return referenceAddressesAt(root,
            DcsAddress.render(rootFqn, Collections.<String>emptyList()), kind, identity);
    }

    static List<String> referenceAddressesAt(EObject root, String rootAddress, String kind,
        String identity)
    {
        if (root == null || identity == null || identity.isEmpty())
        {
            return Collections.emptyList();
        }
        Set<String> result = new LinkedHashSet<>();
        DcsReadReferences.collectReferences(root, rootAddress, kind, identity, result);
        return new ArrayList<>(result);
    }

    /** An unsupported node and its loss reason; toString preserves the historical class/address form. */
    public record Unmodellable(String className, String address, String reason)
    {
        @Override
        public String toString()
        {
            return className + " at " + address; //$NON-NLS-1$
        }
    }

    /** Lists schema/settings subtypes the container writers cannot reproduce, with canonical addresses. */
    public static List<Unmodellable> unmodellableNodes(EObject root, String rootFqn,
        DcsWriterCatalogues catalogues)
    {
        return unmodellableNodes(root, rootFqn, catalogues, Collections.emptySet());
    }

    static List<Unmodellable> unmodellableNodes(EObject root, String rootFqn,
        DcsWriterCatalogues catalogues, Set<EObject> outsideScope)
    {
        java.util.Objects.requireNonNull(catalogues);
        if (root == null) return Collections.emptyList();
        List<Unmodellable> result = new ArrayList<>();
        DcsReadGuard.collectUnmodellable(root, DcsAddress.render(rootFqn, Collections.<String>emptyList()),
            "", catalogues, outsideScope, result); //$NON-NLS-1$
        return result;
    }

    static ValueSlot valueSlot(EReference feature)
    {
        return feature == null ? ValueSlot.UNREGISTERED
            : VALUE_SLOTS.getOrDefault(feature, ValueSlot.UNREGISTERED);
    }

    /** Projection outcome. */
    public static final class Result
    {
        private final String markdown;
        private final String error;

        private Result(String markdown, String error)
        {
            this.markdown = markdown;
            this.error = error;
        }

        static Result success(String markdown)
        {
            return new Result(markdown, null);
        }

        static Result failure(String error)
        {
            return new Result(null, error);
        }

        public boolean isSuccess()
        {
            return error == null;
        }

        public String markdown()
        {
            return markdown;
        }

        public String error()
        {
            return error;
        }
    }

    static String typeOf(EObject object, EObject owner)
    {
        return DcsNodeTypes.typeOf(object, owner);
    }
}
