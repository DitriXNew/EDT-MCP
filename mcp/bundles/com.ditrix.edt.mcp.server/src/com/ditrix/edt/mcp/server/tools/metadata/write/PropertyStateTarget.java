/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationTarget.ResolvedTarget;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.XdtoWriter;

public final class PropertyStateTarget
{
    private PropertyStateTarget() { }

    /**
     * Resolves the object a property-state call addresses (issues #1063 / #1062) through the resolver the
     * value write of the same kind of address uses, in the order {@link ModifyMetadataService#executeOnUiThread} dispatches them:
     * the configuration root ({@link ConfigurationRoot#resolve}), an owned form's metadata object
     * ({@link MetadataNodeResolver#formNode}, as {@link FormModificationRoute#routeOwnedForm} and {@link ModificationTarget#resolveGenericWriteNode}
     * find it - a state lives in the extension block of that object, never in {@code Form.form}), then
     * everything {@link ModificationTarget#resolveModifyTarget} reaches: a top object, its members at any depth, a common form,
     * a nested subsystem by its chain. The addresses of the other dispatches name no metadata object - a form
     * member and an XDTO package member live in content that has no extension block, a predefined item keeps
     * one state of the whole item ({@code PredefinedItemPropertyState}), not a state per property - and are
     * refused with that reason, not with the generic "Node not found". Package-visible for tests.
     *
     * @param scope the resolution root
     * @param fqn the address as the caller wrote it
     * @param normFqn the normalized address
     * @return the node and the address to go on with, or the refusal
     */
    public static ResolvedTarget resolveStateTarget(MetadataScope scope, String fqn, String normFqn)
    {
        ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(scope, fqn);
        if (root != null)
        {
            return root.error != null ? ResolvedTarget.notFound(ToolResult.error(root.error).toJson())
                : ResolvedTarget.of(root.node, ConfigurationRoot.FQN);
        }
        return resolveObjectStateTarget(scope, fqn, normFqn);
    }

    private static ResolvedTarget resolveObjectStateTarget(MetadataScope scope, String fqn, String normFqn)
    {
        if (FormMemberAddress.parse(normFqn) != null)
        {
            return stateAddressRefusal(fqn, "a member of a form (an item, an attribute, a command or a handler)", //$NON-NLS-1$
                "it lives in the form's content (Form.form), which has no extension block", //$NON-NLS-1$
                "The adopted form itself has states: address 'Type.Name.Form.FormName'."); //$NON-NLS-1$
        }
        String formPath = FormMemberAddress.parseFormPath(normFqn);
        FormAddress stateForm = FormAddress.ofPath(formPath);
        if (stateForm != null && stateForm.isNested())
        {
            return stateAddressRefusal(fqn, "a form of an external data source table, cube or dimension table", //$NON-NLS-1$
                "extension states of such forms are not supported yet", //$NON-NLS-1$
                "Property states are set on top-level objects and their direct members."); //$NON-NLS-1$
        }
        if (FormModificationRoute.shouldDispatchFormRoot(formPath, null, List.of()))
        {
            MetadataNodeResolver.MetadataNode form = MetadataNodeResolver.formNode(scope, formPath);
            return form == null ? ResolvedTarget.notFound(FormModificationRoute.formRootNotFoundError(formPath))
                : ResolvedTarget.of(form, normFqn);
        }
        if (PredefinedWriter.parseRef(normFqn) != null)
        {
            return stateAddressRefusal(fqn, "a predefined item", //$NON-NLS-1$
                "its block keeps one state of the whole item, not a None / Checked / Extended / Notify state " //$NON-NLS-1$
                    + "per property", //$NON-NLS-1$
                "The state of the whole list is the owner's: {name: 'predefined', state} on 'Type.Name'."); //$NON-NLS-1$
        }
        if (XdtoWriter.parseMemberRef(normFqn) != null)
        {
            return stateAddressRefusal(fqn, "a member of an XDTO package (an object type or a property)", //$NON-NLS-1$
                "it lives in the package's content (Package.xdto), which has no extension block", //$NON-NLS-1$
                "The adopted package itself has states: address 'XDTOPackage.Name'."); //$NON-NLS-1$
        }
        return ModificationTarget.resolveModifyTarget(scope, fqn, normFqn);
    }

    /** The refusal of a property-state call on an address that names no metadata object. */
    private static ResolvedTarget stateAddressRefusal(String fqn, String kind, String why, String instead)
    {
        return ResolvedTarget.notFound(ToolResult.error("'" + fqn + "' is " + kind + ": " + why //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ", so it has no control state to set here. " + instead + ModificationTarget.NOTHING_CHANGED).toJson()); //$NON-NLS-1$
    }
}
