/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyValues.asString;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.FormAddress;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.OwnedFormMetadata;
import com.google.gson.JsonObject;

public final class FormModificationRoute
{
    private FormModificationRoute() { }

    /**
     * Builds the actionable not-found error for a syntactically valid form-root address. An owned
     * form names both the missing form and its owner, so it cannot fall back to the generic mdclass
     * "Node not found" message that describes a different address space. Package-visible for the
     * headless dispatch test.
     */
    public static String formRootNotFoundError(String formPath)
    {
        return ToolResult.error(formRootNotFoundMessage(formPath)).toJson();
    }

    /**
     * Resolves only the existing managed-form root address accepted by the dedicated dispatch. The
     * shared parser owns bilingual token recognition and the shared reader owns project-root-aware
     * MD-form resolution. Package-visible so headless tests can exercise the exact dispatch decision
     * without a workbench/BM model.
     */
    public static MdObject resolveFormRootForDispatch(MetadataScope scope, String normFqn)
    {
        String formPath = FormMemberAddress.parseFormPath(normFqn);
        return formPath == null ? null : WriteProject.readPreparation(scope.project(),
            () -> FormStructureReader.resolveMdForm(scope, formPath));
    }

    /**
     * Decides whether a parsed form address belongs to the content-root write path. Before the form is
     * resolved ({@code resolvedTarget == null}) a four-part owned-form address is taken by the form
     * branch (which resolves it, and reports a missing form with its owner) and a common form waits for
     * the mdclass resolution. A resolved form - owned or common, any {@link BasicForm} - goes to the
     * content root only when none of the requested property names is assignable on its metadata object
     * (issue #995); the check is the same lightweight introspector lookup generic write preparation
     * uses. Package-visible for the headless dispatch test.
     */
    public static boolean shouldDispatchFormRoot(String formRootPath, MdObject resolvedTarget,
        List<JsonObject> properties)
    {
        if (formRootPath == null)
        {
            return false;
        }
        if (resolvedTarget == null)
        {
            return FormMemberAddress.parseOwnedFormObject(formRootPath) != null;
        }
        if (!(resolvedTarget instanceof BasicForm))
        {
            return false;
        }
        for (JsonObject property : properties)
        {
            String name = asString(property.get("name")); //$NON-NLS-1$
            if (MetadataPropertyIntrospector.findFeature(resolvedTarget, name) != null)
            {
                return false;
            }
        }
        return true;
    }

    /**
     * Where a call on an owned-form address goes (built by {@link #routeOwnedForm}): {@link #node} is
     * the form's metadata object ({@code null} when the form does not exist); {@link #contentRoot} sends
     * the call to {@code Form.form}; {@link #refusal} is the mixed-batch refusal; otherwise the call
     * writes the metadata object.
     */
    public static final class FormRoute
    {
        public final MetadataNodeResolver.MetadataNode node;
        public final boolean contentRoot;
        public final String refusal;

        private FormRoute(MetadataNodeResolver.MetadataNode node, boolean contentRoot, String refusal)
        {
            this.node = node;
            this.contentRoot = contentRoot;
            this.refusal = refusal;
        }
    }

    /**
     * Routes a call on an owned-form address {@code Type.Object.Form.F} by its property names (issue
     * #995). The address names two objects: the form's metadata object (a {@code BasicForm} in the
     * owner's {@code forms}) and its content root (in {@code Form.form}); their properties share no
     * name. A call with a payload, or with no property of the metadata object, keeps the content-root
     * path it has always had - byte for byte, payload refusals included. Package-visible for tests.
     *
     * @param scope the resolution root
     * @param formRootPath the parsed form path ({@code FormMemberAddress.parseFormPath})
     * @param fqn the address as normalized, for the refusal text
     * @param properties the requested properties
     * @param payload whether a role / content payload accompanies the call
     * @return the route, never {@code null}
     */
    public static FormRoute routeOwnedForm(MetadataScope scope, String formRootPath, String fqn,
        List<JsonObject> properties, boolean payload)
    {
        MetadataNodeResolver.MetadataNode node = MetadataNodeResolver.formNode(scope, formRootPath);
        if (node == null)
        {
            return new FormRoute(null, false, null);
        }
        if (payload || shouldDispatchFormRoot(formRootPath, node.object, properties))
        {
            return new FormRoute(node, true, null);
        }
        String refusal = mixedFormLayersRefusal(fqn, node.object, properties);
        return new FormRoute(node, false, refusal != null ? refusal : formTypeRefusal(fqn, properties));
    }

    /**
     * Refuses a {@code formType} write on an owned form (issue #995): the enum alone would say Managed or
     * Ordinary while the form's content in {@code Form.form} stays of the kind it was created with, and
     * nothing here converts it. {@code null} when the batch does not name {@code formType}. The rule is
     * {@link OwnedFormMetadata#isSettable}, which get_metadata_details' assignable table follows too.
     */
    public static String formTypeRefusal(String fqn, List<JsonObject> properties)
    {
        for (JsonObject property : properties)
        {
            if (!OwnedFormMetadata.isSettable(asString(property.get("name")))) //$NON-NLS-1$
            {
                return ToolResult.error("'" + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) //$NON-NLS-1$
                    + "': formType of an existing form is not changed: the form's content in Form.form " //$NON-NLS-1$
                    + "stays of the kind it was created with, and setting the property would not convert " //$NON-NLS-1$
                    + "it. The other properties of the form's metadata object (synonym, comment, " //$NON-NLS-1$
                    + "usePurposes, ...) are set as usual." + ModificationTarget.NOTHING_CHANGED).toJson(); //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The refusal of a form batch that names properties of the form's metadata object AND properties
     * that object does not have (content-root properties, or misspelt ones): one call writes one of the
     * two, so the whole batch is refused before anything is written, naming the split (issue #995).
     * {@code null} for a target that is no form, or a batch that is not mixed; entries without a name are
     * left to the ordinary validation. Package-visible for tests.
     */
    public static String mixedFormLayersRefusal(String fqn, MdObject target, List<JsonObject> properties)
    {
        if (!(target instanceof BasicForm))
        {
            return null;
        }
        List<String> metadata = new ArrayList<>();
        List<String> other = new ArrayList<>();
        for (JsonObject property : properties)
        {
            String name = asString(property.get("name")); //$NON-NLS-1$
            if (name == null || name.isEmpty())
            {
                continue;
            }
            (MetadataPropertyIntrospector.findFeature(target, name) != null ? metadata : other).add(name);
        }
        if (metadata.isEmpty() || other.isEmpty())
        {
            return null;
        }
        return ToolResult.error("'" + MetadataTypeUtils.toCanonicalEnglishFqn(fqn) //$NON-NLS-1$
            + "' is both the form's metadata object and its content root " //$NON-NLS-1$
            + "(Form.form), and one call writes only one of them. Properties of the metadata object: " //$NON-NLS-1$
            + String.join(", ", metadata) + "; not properties of it: " + String.join(", ", other) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ". Send content-root properties (title, autoTitle, ...) in a separate call on the same FQN, " //$NON-NLS-1$
            + "and check the spelling of a name that is neither; get_metadata_details with assignable:true " //$NON-NLS-1$
            + "lists both." + ModificationTarget.NOTHING_CHANGED).toJson(); //$NON-NLS-1$
    }

    static String formRootNotFoundMessage(String formPath)
    {
        return FormAddress.notFoundMessage(formPath);
    }
}
