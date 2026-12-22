/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.NAME;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataSetTool.TARGET_PROJECT_NAME;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Request;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.CloneCallEvidence;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate.ConsentDecision;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataCloneEditors;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Owned templates ({@code Type.Owner.Template.Name}) cloned into the same-named owner of another project. EDT's
 * copier moves the template and copies its content file byte for byte; nothing in it is rewritten.
 */
public final class CloneTemplateSet
{
    /** The answer member that routes the post-export verification here; removed once verified. */
    public static final String TEMPLATE_OWNERS = "templateOwners";

    private CloneTemplateSet() { }

    /** Whether {@code fqn} addresses an owned template: {@code Type.Owner.Template.Name}, either language. */
    public static boolean address(String fqn)
    {
        return MetadataClonePlan.ownedTemplate(fqn);
    }

    /** One template of the call, valid only inside the transaction that read it. */
    static final class Member
    {
        final String fqn;
        final BasicTemplate source;
        /** The destination owner; {@code null} for an adopted template whose owner the adoption adds. */
        final MdObject owner;
        final String ownerFqn;
        final EReference feature;
        /** The base template an adopted source extends; {@code null} for an own template. */
        final BasicTemplate base;
        /** Source content files by resource key: project-relative path under the owner folder and hash. */
        final Map<String, MetadataClonePlan.Resource> files = new LinkedHashMap<>();
        final Map<String, String> relative = new LinkedHashMap<>();

        Member(String fqn, BasicTemplate source, MdObject owner, String ownerFqn, EReference feature)
        {
            this(fqn, source, owner, ownerFqn, feature, null);
        }

        Member(String fqn, BasicTemplate source, MdObject owner, String ownerFqn, EReference feature,
            BasicTemplate base)
        {
            this.fqn = fqn;
            this.source = source;
            this.owner = owner;
            this.ownerFqn = ownerFqn;
            this.feature = feature;
            this.base = base;
        }

        boolean adopted()
        {
            return base != null;
        }
    }

    /** What one read of both projects found; only the fingerprint and the answer leave the transaction. */
    static final class Captured
    {
        final List<Member> members = new ArrayList<>();
        final StringBuilder fingerprint = new StringBuilder("templates\n");
        final JsonArray objects = new JsonArray();
        Configuration destination;
    }

    static String run(Setup s, String projectName, String targetName, Request request, CloneCallEvidence evidence)
    {
        MetadataCloneEditors.requireClean(s.source());
        MetadataCloneEditors.requireClean(s.target());
        Captured preview;
        try
        {
            preview = BmTransactions.read(s.model(), NAME + ": preview templates",
                (tx, monitor) -> capture(tx, s, projectName, targetName, request.fqns()));
        }
        catch (RuntimeException e)
        {
            return CloneSetProblems.previewError(e);
        }
        String fingerprint = preview.fingerprint.toString();
        String warning = warning(targetName, preview.members.stream().anyMatch(member -> !member.adopted()),
            preview.members.stream().anyMatch(Member::adopted));
        if (!request.confirm())
        {
            WriteScope.recordNothingQueued();
            return ToolResult.success().put("action", "preview").put(McpKeys.PROJECT_NAME, projectName)
                .put(TARGET_PROJECT_NAME, targetName).put("contentHash", ContentHash.of(fingerprint))
                .put("objects", preview.objects).put("warning", warning).toJson();
        }
        if (!ContentHash.matches(fingerprint, request.expectedHash()))
        {
            return CloneSetProblems.drift();
        }
        List<String> fqns = preview.members.stream().map(member -> member.fqn).toList();
        ConsentDecision decision = DestructiveConsentGate.getInstance().requireConsent(NAME,
            new ConsentPreview("Clone templates", fqns.size() + " templates: " + projectName + " -> " + targetName,
                fqns.size(), fqns));
        if (decision != ConsentDecision.ALLOW)
        {
            return ToolResult.error(DestructiveConsentGate.consentDeniedMessage(decision, NAME)).toJson();
        }
        MetadataCloneEditors.requireClean(s.source());
        MetadataCloneEditors.requireClean(s.target());
        return new CloneTemplateWrite(s, projectName, targetName, request, evidence).run(warning);
    }

    static String warning(String targetName, boolean own, boolean adopted)
    {
        return (own ? "Each own template is added to its owner in project '" + targetName + "'; its content is "
                + "copied byte for byte and nothing in it is rewritten. " : "")
            + (adopted ? "Each adopted template is adopted into project '" + targetName + "' (with its owner when "
                + "needed) and gets the source's content, including the base sheet it extends, verified byte for "
                + "byte. " : "")
            + "Do not retry this non-idempotent operation after a timeout or partial error; inspect the owners in '"
            + targetName + "' first.";
    }

    /** Reads every template and its destination owner in {@code tx}, refusing what cannot be cloned. */
    static Captured capture(IBmTransaction tx, Setup s, String projectName, String targetName, List<String> fqns)
    {
        Captured captured = new Captured();
        Configuration source = MetadataCloneDestination.source(tx, s.sourceNamespace(), projectName);
        MetadataCloneDestination destination = MetadataCloneDestination.read(tx,
            new MetadataCloneDestination.Projects(targetName, s.targetNamespace(), s.extension(), s.baseName(),
                s.baseNamespace(), s.sourceNamespace(), s.sourceBaseNamespace()),
            folder -> s.target().getFolder(new org.eclipse.core.runtime.Path(folder)).exists());
        captured.destination = destination.configuration;
        captured.fingerprint.append("target=").append(targetName).append(":extension=").append(s.extension())
            .append('\n');
        for (String fqn : fqns)
        {
            Member member;
            try
            {
                BasicTemplate template = sourceTemplate(source, fqn);
                if (ExtensionServices.isAdopted(template))
                {
                    member = CloneAdoptedTemplate.member(tx, s, template, destination, projectName, targetName);
                }
                else
                {
                    member = member(template, destination, targetName);
                    planFiles(s, member);
                }
            }
            catch (RuntimeException e)
            {
                throw CloneSetProblems.memberFailure(fqn, e);
            }
            requireUnique(captured.members, member);
            captured.members.add(member);
            if (member.adopted())
            {
                CloneAdoptedTemplate.append(captured.fingerprint, member);
            }
            else
            {
                append(captured.fingerprint, member);
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("sourceFqn", member.fqn);
            entry.addProperty("fqn", member.fqn);
            entry.addProperty("renamed", false);
            if (member.adopted())
            {
                entry.addProperty("adopted", true);
            }
            captured.objects.add(entry);
        }
        return captured;
    }

    /** Refuses a template that one of the already captured members names again. */
    private static void requireUnique(List<Member> members, Member member)
    {
        for (Member other : members)
        {
            if (other.ownerFqn.equalsIgnoreCase(member.ownerFqn)
                && other.source.getName().equalsIgnoreCase(member.source.getName()))
            {
                throw new MetadataClonePlan.Refusal("fqns names " + member.fqn + " more than once.");
            }
        }
    }

    private static Member member(BasicTemplate template, MetadataCloneDestination destination, String targetName)
    {
        MdObject owner = (MdObject)template.eContainer();
        String ownerFqn = owner.eClass().getName() + "." + owner.getName();
        String address = ownerFqn + ".Template." + template.getName();
        if (template.getTemplateType() == TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            throw new MetadataClonePlan.Refusal(address + " is a data composition schema: references inside it "
                + "(field and parameter types) are not checked for a clone into another project. Recreate it there "
                + "with create_metadata and the dcs tool, or move it with export_configuration_to_xml and "
                + "import_configuration_from_xml.");
        }
        MdObject targetOwner = MetadataNodeResolver.resolveAddress(
            MetadataScope.ofConfiguration(destination.configuration), ownerFqn, false);
        if (targetOwner == null || !targetOwner.eClass().equals(owner.eClass()))
        {
            throw new MetadataClonePlan.Refusal(ownerFqn + " does not exist in project '" + targetName + "', so "
                + "it cannot receive the template. " + (destination.extension
                    ? "Adopt it first with adopt_metadata_object (projectName '" + destination.baseProjectName
                        + "', extensionProjectName '" + targetName + "')"
                    : "Create or clone it there first (create_metadata, clone_metadata_set)")
                + ", then preview again.");
        }
        EStructuralFeature feature = targetOwner.eClass().getEStructuralFeature(
            template.eContainmentFeature().getName());
        if (!(feature instanceof EReference reference) || !reference.isMany())
        {
            throw new MetadataClonePlan.Refusal(ownerFqn + " in project '" + targetName + "' cannot hold templates.");
        }
        if (named(targetOwner, reference, template.getName()))
        {
            throw new MetadataClonePlan.Refusal(address + " already exists in project '" + targetName
                + "' (case-insensitive); clone never overwrites a template. Delete or rename the existing one "
                + "first (delete_metadata, rename_metadata_object), then preview again.");
        }
        MdObject baseOwner = destination.base == null || !ExtensionServices.isAdopted(targetOwner) ? null
            : MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(destination.base), ownerFqn, false);
        if (baseOwner != null && baseOwner.eClass().equals(owner.eClass())
            && named(baseOwner, reference, template.getName()))
        {
            throw new MetadataClonePlan.Refusal(address + " exists in the base configuration '"
                + destination.baseProjectName + "'; an own template of extension '" + targetName + "' must not "
                + "repeat a base name. Adopt the base template with adopt_metadata_object instead.");
        }
        String vendor = VendorSupportGuard.refusalFor(targetOwner, MetadataScope.ofConfiguration(
            destination.configuration), ownerFqn, address, "modified to receive a cloned template");
        if (vendor != null)
        {
            throw new IllegalArgumentException(vendor);
        }
        List<String> missing = destination.missingReferences(template);
        if (!missing.isEmpty())
        {
            throw destination.missing(address, missing);
        }
        return new Member(address, template, targetOwner, ownerFqn, reference);
    }

    /**
     * The owned template {@code fqn} addresses in {@code source}. A top object is referenced, not contained, by its
     * Configuration, so the resolver's node (not {@code eContainer}) says that the owner is a top object.
     */
    static BasicTemplate sourceTemplate(Configuration source, String fqn)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        MetadataNodeResolver.MetadataNode node =
            MetadataNodeResolver.resolveExisting(MetadataScope.ofConfiguration(source), normalized);
        if (node == null || !(node.object instanceof BasicTemplate template) || !(node.owner instanceof MdObject owner)
            || template.eContainer() != owner || normalized.split("\\.").length != 4)
        {
            String[] parts = normalized.split("\\.");
            String ownerFqn = parts.length > 1 ? parts[0] + "." + parts[1] : normalized;
            throw new IllegalArgumentException("Template not found: '" + fqn + "'. List the owner's templates with "
                + "get_metadata_details on '" + ownerFqn + "'; the names are programmatic identifiers, not "
                + "synonyms.");
        }
        return template;
    }

    static boolean named(MdObject owner, EReference reference, String name)
    {
        for (Object existing : (List<?>)owner.eGet(reference))
        {
            if (existing instanceof MdObject other && name.equalsIgnoreCase(other.getName()))
            {
                return true;
            }
        }
        return false;
    }

    /** Hashes the source content files and refuses a destination path that already holds a file. */
    private static void planFiles(Setup s, Member member)
    {
        IFile sourceRoot = s.sourceFs().getFile(member.source.eContainer());
        IFile targetRoot = s.targetFs().getFile(member.owner);
        if (sourceRoot == null || targetRoot == null)
        {
            throw new IllegalStateException("Cannot locate the files of " + member.ownerFqn + ". Refresh both "
                + "projects, then preview again.");
        }
        IPath sourceFolder = sourceRoot.getParent().getProjectRelativePath();
        for (Map.Entry<String, IFile> entry : MetadataClonePlan.ownedResources(MetadataClonePlan.graph(member.source),
            s.sourceFs()).entrySet())
        {
            IFile file = entry.getValue();
            if (entry.getKey().endsWith("@model"))
            {
                // The template itself lives in its owner's model file, which the export writes.
                continue;
            }
            if (!file.exists() || !sourceFolder.isPrefixOf(file.getProjectRelativePath()))
            {
                throw new IllegalStateException("Template content '" + file.getProjectRelativePath()
                    + "' is missing or outside its owner's folder. Save and refresh the source, then preview again.");
            }
            String path = file.getProjectRelativePath().makeRelativeTo(sourceFolder).toPortableString();
            MetadataCloneContent content = MetadataCloneContent.classify(path, entry.getKey());
            try (InputStream input = file.getContents(true))
            {
                member.files.put(entry.getKey(), new MetadataClonePlan.Resource(content.hash(input), content));
            }
            catch (Exception e)
            {
                throw new IllegalStateException("Cannot read '" + file.getProjectRelativePath()
                    + "'. Save and refresh the source, then preview again.", e);
            }
            member.relative.put(entry.getKey(), path);
            IFile target = targetRoot.getParent().getFile(new org.eclipse.core.runtime.Path(path));
            if (target.exists() || NativeMetadataClone.onDisk(target))
            {
                throw new MetadataClonePlan.Refusal("'" + target.getProjectRelativePath() + "' already exists in "
                    + "project '" + s.target().getName() + "' without a template in the model; clone never "
                    + "overwrites a file. Remove the stray file, then preview again.");
            }
        }
    }

    private static void append(StringBuilder text, Member member)
    {
        text.append(member.fqn).append('\n').append(MetadataClonePlan.modelFingerprint(member.source)).append('\n')
            .append("owner=").append(member.owner.getUuid()).append(':')
            .append(member.owner.getObjectBelonging()).append('\n');
        for (Object existing : (List<?>)member.owner.eGet(member.feature))
        {
            if (existing instanceof MdObject other)
            {
                text.append("target:").append(other.getName().toLowerCase(Locale.ROOT)).append(':')
                    .append(other.getUuid()).append('\n');
            }
        }
        member.files.forEach((key, resource) -> text.append(key).append('=').append(member.relative.get(key))
            .append(':').append(resource.hash()).append('\n'));
    }
}
