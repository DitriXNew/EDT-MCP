/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.details;

import com.ditrix.edt.mcp.server.utils.AdoptedReferenceTargets;
import java.util.List;
import java.util.Objects;

import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com.ditrix.edt.mcp.server.tools.metadata.MetadataFormatterRegistry;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataContent.LazyContent;
import com.ditrix.edt.mcp.server.tools.metadata.details.MetadataDetailsRead.RenderContext;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceAddress;
import com.ditrix.edt.mcp.server.utils.ConfigurationRoot;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.ReferencedTopObjects;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.XdtoStructureReader;

/** Routes a single address to its metadata view inside the read transaction. */
final class MetadataDetailsView
{
    private MetadataDetailsView()
    {
    }

    /** Markdown separator between rendered object sections. */
    static final String SECTION_SEPARATOR = "\n---\n\n"; //$NON-NLS-1$

    /** Which tool reads the configuration root, and what this tool renders of it (issue #741). */
    static final String ROOT_DETAILS_ROUTE = "the configuration root is read with " //$NON-NLS-1$
        + "get_configuration_properties; pass assignable:true for the properties modify_metadata sets on '" //$NON-NLS-1$
        + ConfigurationRoot.FQN + "'"; //$NON-NLS-1$

    static void processFqnReadUnguarded(String fqn, StringBuilder sb, List<String[]> failures,
        RenderContext ctx, LazyContent content)
    {
        // A section's command interface renders its commands by panel group (issue #666). Checked
        // first: it is its own top object, and no other view has anything to say about it.
        CommandInterfaceAddress commandInterface = CommandInterfaceAddress.parse(fqn);
        if (commandInterface != null)
        {
            SectionCommands.appendCommandInterfaceView(commandInterface, fqn, sb, failures, ctx);
            return;
        }
        if (SectionCommands.isMisaddressedCommandInterface(fqn))
        {
            // resolveObject reads only the first two segments, so this would render the owner instead.
            failures.add(new String[] { fqn, "only a subsystem and the configuration have a section " //$NON-NLS-1$
                + "command interface: address it as 'Subsystem.<Name>.CommandInterface' or " //$NON-NLS-1$
                + "'Configuration.MainSectionCommandInterface'" }); //$NON-NLS-1$
            return;
        }

        // Assignable-schema mode: resolve the node (top object OR member) via the shared
        // resolver and render its assignable-property table - what modify_metadata can set.
        if (ctx.assignable)
        {
            AssignableView.appendAssignableView(fqn, sb, failures, ctx);
            return;
        }

        // XDTO content is a lazy external model, rendered before the read boundary; never substitute
        // a package's full details for a member address, even when that member or its package is missing.
        String xdtoPackage = XdtoStructureReader.memberPackageFqn(fqn);
        if (xdtoPackage != null)
        {
            appendXdtoMember(fqn, sb, failures, ctx, xdtoPackage, content);
            return;
        }

        // The configuration ROOT (issue #741) is read with get_configuration_properties, and what
        // modify_metadata sets on it renders with assignable=true; this view does not render it.
        ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(ctx.scope, fqn);
        if (root != null)
        {
            failures.add(new String[] { fqn, root.error != null ? root.error : ROOT_DETAILS_ROUTE });
            return;
        }

        // A FQN that addresses a FORM ITSELF (Type.Object.Form.FormName or CommonForm.FormName)
        // renders the form's STRUCTURE; its members and handlers render from their own FQNs below.
        String formPath = FormMemberAddress.parseFormPath(MetadataTypeUtils.normalizeFqn(fqn));
        if (formPath != null)
        {
            appendForm(fqn, sb, failures, ctx, formPath);
            return;
        }

        if (content.template() != null)
        {
            sb.append(content.template());
            sb.append(SECTION_SEPARATOR);
            return;
        }
        appendMetadata(fqn, sb, failures, ctx, content);
    }

    private static void appendXdtoMember(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String xdtoPackage, LazyContent content)
    {
        if (content.xdto() != null)
        {
            sb.append(content.xdto()).append(SECTION_SEPARATOR);
        }
        else
        {
            String reason = content.xdtoError();
            if (reason == null)
            {
                reason = MetadataNodeResolver.resolveAddress(ctx.scope, xdtoPackage, false) == null
                    ? "XDTO package not found: '" + xdtoPackage //$NON-NLS-1$
                        + "'. Use get_metadata_objects to list XDTO packages in this project." //$NON-NLS-1$
                    : "Cannot read XDTO member '" + fqn //$NON-NLS-1$
                        + "': project model is unavailable; retry when the project is ready."; //$NON-NLS-1$
            }
            failures.add(new String[] { fqn, reason });
        }
    }

    private static void appendForm(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String formPath)
    {
        String formStructure = FormDetails.renderFormStructure(ctx, formPath);
        if (formStructure == null)
        {
            failures.add(new String[] { fqn, unreadableFormReason(ctx, formPath) });
            return;
        }
        sb.append(formStructure);
        sb.append(SECTION_SEPARATOR);
    }

    /**
     * A form that is not there (never created, or deleted) says so; only a form that exists without a
     * content model gets the content-model reason (#1149).
     */
    private static String unreadableFormReason(RenderContext ctx, String formPath)
    {
        boolean absent = ctx.scope != null && FormStructureReader.resolveMdForm(ctx.scope, formPath) == null;
        return absent ? FormDetails.formRootNotFoundReason(formPath)
            : "the form has no editable content model (it may " //$NON-NLS-1$
                + "be empty, an ordinary/legacy form, or not yet built)"; //$NON-NLS-1$
    }

    /** Renders a form member or a handler; its miss is a failure row, never the owning object's details (#343). */
    private static void appendFormMember(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normFqn, FormElementWriter.FormMemberRef ref)
    {
        String[] refusal = new String[1];
        String rendered = FormDetails.renderFormMember(ctx, normFqn, ref, refusal);
        if (rendered == null)
        {
            failures.add(new String[] { fqn,
                refusal[0] != null ? refusal[0] : unreadableFormReason(ctx, ref.formPath) });
            return;
        }
        sb.append(rendered);
        sb.append(SECTION_SEPARATOR);
    }

    private static void appendMetadata(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        LazyContent content)
    {
        // A FQN addressing a single PREDEFINED item (Catalog/ChartOfCharacteristicTypes.Name.Predefined.
        // Item, issue #293) renders that ONE item's properties. This must run BEFORE resolveObject
        // below: resolveObject only looks at the first two FQN segments, so without this branch a
        // predefined-item FQN would silently render its OWNER's full details instead of the item (or
        // fail outright) - never a silent wrong render.
        String normFqnForPredefined = MetadataTypeUtils.normalizeFqn(fqn);
        PredefinedWriter.PredefinedRef predefinedRef = PredefinedWriter.parseRef(normFqnForPredefined);
        if (predefinedRef != null)
        {
            PredefinedItemView.appendPredefinedItemView(predefinedRef, fqn, normFqnForPredefined, sb, failures, ctx);
            return;
        }

        // A FORM MEMBER FQN must not fall through to resolveObject either: that reads only the first two
        // segments, so it would render the OWNING object for the member's address (issue #343).
        FormElementWriter.FormMemberRef memberRef = FormMemberAddress.parse(normFqnForPredefined);
        if (memberRef != null)
        {
            appendFormMember(fqn, sb, failures, ctx, normFqnForPredefined, memberRef);
            return;
        }
        appendResolvedObject(fqn, sb, failures, ctx, content);
    }

    private static void appendResolvedObject(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        LazyContent content)
    {
        // A NESTED subsystem chain must not fall through to resolveObject either: a nested subsystem is
        // its own top object that its parent only REFERS to, and resolveObject reads only the first two
        // segments - so it rendered the PARENT for the child's address (issue #708). The chain resolves
        // by the shared rule (SubsystemUtils.resolveInScope, the one MetadataNodeResolver.resolveAddress
        // resolves a chain with), and a chain that addresses nothing is a failure row, never one of its
        // parents.
        String[] nestedChain = SubsystemUtils.nestedChain(MetadataTypeUtils.normalizeFqn(fqn));
        // Nor may a subsystem address that goes on past 'Subsystem.<Name>' without being a whole chain
        // (one cut short, or with a foreign segment): resolveObject would render its FIRST level. A chain
        // with a stray or padded segment is refused too, though it parses: the tolerant parse would
        // render the subsystem its trimmed reading names (one rule with the writes, issue #897).
        if (MetadataResolution.isMalformedSubsystemChain(fqn) && !ctx.scope.isExternalObjects())
        {
            String segment = SubsystemUtils.malformedSegmentError(MetadataTypeUtils.normalizeFqn(fqn));
            failures.add(new String[] { fqn, segment != null ? segment : MetadataResolution.MALFORMED_SUBSYSTEM_CHAIN });
            return;
        }
        // Only the special views above may consume a deeper address. The generic resolver reads
        // Type.Name only, so otherwise it would render the owner even for a missing member (#731).
        String normalizedFqn = Objects.requireNonNull(MetadataTypeUtils.normalizeFqn(fqn));
        MetadataNodeResolver.MetadataNode referenced = MetadataNodeResolver.resolveExisting(ctx.scope, normalizedFqn);
        if (nestedChain == null && !isReferencedTop(referenced) && normalizedFqn.split("\\.", -1).length > 2) //$NON-NLS-1$
        {
            appendMemberAddress(fqn, sb, failures, ctx, normalizedFqn, referenced);
            return;
        }
        appendTop(fqn, sb, failures, ctx, content, nestedChain, referenced);
    }

    /** Whether {@code referenced} is a top object its owner only refers to (resolved as a whole object). */
    private static boolean isReferencedTop(MetadataNodeResolver.MetadataNode referenced)
    {
        return referenced != null && ReferencedTopObjects.isReferencedTopCollection(referenced.feature);
    }

    private static void appendMemberAddress(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        String normalizedFqn, MetadataNodeResolver.MetadataNode referenced)
    {
        if (referenced != null && referenced.object instanceof BasicFeature
            && ExtensionServices.isAdopted(referenced.object))
        {
            sb.append(MetadataFormatterRegistry.format(referenced.object, ctx.full, ctx.effectiveLanguage, ctx.project));
            appendOrigin(sb, referenced.object, ctx);
            sb.append(SECTION_SEPARATOR);
            return;
        }
        failures.add(new String[] { fqn, MetadataResolution.memberAddressReason(ctx.scope, normalizedFqn) });
    }

    private static void appendTop(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        LazyContent content, String[] nestedChain, MetadataNodeResolver.MetadataNode referenced)
    {
        MdObject mdObject;
        if (nestedChain != null)
        {
            mdObject = SubsystemUtils.resolveInScope(ctx.scope, nestedChain);
        }
        else
        {
            mdObject = isReferencedTop(referenced) ? referenced.object : MetadataResolution.resolveObject(ctx.scope, fqn);
        }
        if (mdObject == null)
        {
            failures.add(new String[] { fqn, nestedChain != null && !ctx.scope.isExternalObjects()
                ? MetadataResolution.NESTED_SUBSYSTEM_NOT_FOUND : MetadataResolution.describeResolutionFailure(fqn, ctx.scope) });
            return;
        }
        appendObjectDetails(fqn, sb, failures, ctx, content, mdObject);
    }

    private static void appendObjectDetails(String fqn, StringBuilder sb, List<String[]> failures, RenderContext ctx,
        LazyContent content, MdObject mdObject)
    {
        // A Role FQN renders its ACCESS-RIGHTS matrix (rights values / RLS / templates / role
        // properties) via the cross-model hop into the editable rights model, mirroring the FORM branch.
        // The rights model is a sub-resource of the Role top object, so it is read inside a BM read
        // boundary; the EObjects must not escape the read task.
        if (mdObject instanceof Role)
        {
            RoleRightsView.appendRoleRightsView((Role)mdObject, fqn, sb, failures, ctx);
            return;
        }

        sb.append(MetadataFormatterRegistry.format(mdObject, ctx.full, ctx.effectiveLanguage,
            ctx.isExtensionProject ? ctx.project : null));
        // Type-specific properties the universal reflective formatter's default view omits
        // (issue #288): ScheduledJob / CommonModule / an InformationRegister's dimension Indexing.
        sb.append(TypeSpecificProperties.formatTypeSpecificProperties(mdObject));
        // An XDTOPackage FQN additionally renders its CONTENT (object types with their properties,
        // package-global properties, value types, dependencies - issue #183 stream 1) via the
        // cross-model hop (XdtoStructureReader), APPENDED after the standard property block (unlike
        // the template/DCS branch above, the package's own properties - namespace, comment, synonym -
        // stay useful, so this augments rather than replaces the generic render).
        if (content.xdto() != null) { sb.append(content.xdto()); }
        appendOrigin(sb, mdObject, ctx);
        // Present only for an object vendor support locks, so an agent sees it before writing (#642).
        sb.append(VendorSupportGuard.detailsLine(mdObject, ctx.scope));
        sb.append(SECTION_SEPARATOR);
    }

    /**
     * The note appended to a {@code core (adopted)} Origin line.
     *
     * @param baseProjectName the extension's base project, or {@code null} when it cannot be named
     * @return the note, starting with its separator
     */
    private static String adoptedCopyNote(String baseProjectName)
    {
        return " - an adopted copy: it lists only the members this extension adopted or added; " //$NON-NLS-1$
            + "read the object in the base project " //$NON-NLS-1$
            + (baseProjectName != null ? "'" + baseProjectName + "' " : "") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "for the rest."; //$NON-NLS-1$
    }

    static void appendOrigin(StringBuilder sb, MdObject mdObject, RenderContext ctx)
    {
        String origin = ExtensionOriginUtils.originLabel(mdObject.getObjectBelonging(),
            ctx.isExtensionProject, ctx.scope.isExternalObjects());
        sb.append("\n**Origin:** ").append(origin); //$NON-NLS-1$
        if (ExtensionOriginUtils.ORIGIN_ADOPTED.equals(origin))
        {
            // An adopted copy holds only what the extension adopted or added, yet renders like a whole
            // object: say so, and where the rest is read.
            sb.append(adoptedCopyNote(ExtensionOriginUtils.baseProjectName(ctx.project)));
        }
        sb.append("\n"); //$NON-NLS-1$
        if (ctx.project != null && ExtensionOriginUtils.ORIGIN_CORE.equals(origin)
            && mdObject instanceof com._1c.g5.v8.bm.core.IBmObject target)
        {
            var copies = AdoptedReferenceTargets.resolve(target, ctx.dependencies);
            if (!copies.getAdopters().isEmpty())
            {
                sb.append("**Adopted copies:** Read this object separately in ")
                    .append(String.join(", ", copies.getAdopters())).append(".\n");
            }
            if (!copies.isComplete())
            {
                sb.append("**Extension coverage incomplete:** ").append(copies.getFailureReason()).append(".\n");
            }
        }
    }
}
