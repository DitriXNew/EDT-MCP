/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com.ditrix.edt.mcp.server.tools.metadata.adopt.AdoptionTransaction;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneSetPlan.Setup;
import com.ditrix.edt.mcp.server.tools.metadata.clone.CloneTemplateSet.Member;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ExtensionServices;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDestination;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.NativeMetadataClone;
import com.google.gson.JsonObject;

/**
 * An adopted template whose content its extension replaced, cloned into another extension of the same base: EDT's
 * adopter adopts the base template there (and its owner when needed) inside the clone's transaction, then the
 * adopted content is replaced by the source's. A template the destination already has is never overwritten.
 */
final class CloneAdoptedTemplate
{
    private static final String CONTENT = "content";

    private CloneAdoptedTemplate() { }

    /** Reads and checks one adopted source template and its destination in {@code tx}. */
    static Member member(IBmTransaction tx, Setup s, BasicTemplate template, MetadataCloneDestination destination,
        String projectName, String targetName)
    {
        MdObject owner = (MdObject)template.eContainer();
        String ownerFqn = owner.eClass().getName() + "." + owner.getName();
        String address = ownerFqn + ".Template." + template.getName();
        IProject sourceBase = ExtensionOriginUtils.resolveBaseProject(s.source());
        String refusal = baseRefusal(address, projectName, sourceBase == null ? null : sourceBase.getName(),
            targetName, destination.extension, destination.baseProjectName);
        if (refusal == null)
        {
            refusal = typeRefusal(address, template.getTemplateType(), targetName);
        }
        if (refusal != null)
        {
            throw new MetadataClonePlan.Refusal(refusal);
        }
        EObject content = template.getTemplate();
        if (!(content instanceof SpreadsheetDocument) || content.eIsProxy())
        {
            throw new MetadataClonePlan.Refusal(address + " has no spreadsheet content of its own in extension '"
                + projectName + "', so there is nothing to carry. Adopt it into '" + targetName
                + "' with adopt_metadata_object instead.");
        }
        EObject base = MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(destination.base), address,
            false);
        if (!(base instanceof BasicTemplate baseTemplate))
        {
            throw new MetadataClonePlan.Refusal(address + " no longer exists in the base configuration '"
                + destination.baseProjectName + "', so it cannot be adopted into '" + targetName + "'. Update "
                + "extension '" + projectName + "' from its base first.");
        }
        EReference feature = template.eContainmentFeature();
        MdObject targetOwner = MetadataNodeResolver.resolveAddress(
            MetadataScope.ofConfiguration(destination.configuration), ownerFqn, false);
        if (targetOwner != null && CloneTemplateSet.named(targetOwner, feature, template.getName()))
        {
            throw new MetadataClonePlan.Refusal(presentRefusal(address, targetName));
        }
        if (ExtensionServices.modelObjectAdopter() == null)
        {
            throw new IllegalStateException("EDT's model object adopter is unavailable (the md.extension bundle may "
                + "be inactive). Wait for EDT to finish starting, then preview again.");
        }
        MdObject baseOwner = (MdObject)baseTemplate.eContainer();
        Function<URI, EObject> resolve = resolver(tx);
        List<String> missing = CloneTemplateContent.missing(content, s.sourceNamespace(), s.targetNamespace(),
            resolve).stream().filter(reference -> targetOwner != null
                || !suppliedByAdoption(reference, ownerFqn, baseOwner, s.baseNamespace(), resolve)).toList();
        if (!missing.isEmpty())
        {
            throw destination.missing(address, missing);
        }
        Member member = new Member(address, template, targetOwner, ownerFqn, feature, baseTemplate);
        planContent(s, member, content);
        return member;
    }

    /**
     * Hashes the source content file, which the destination's export must reproduce byte for byte at the same
     * project-relative path, and refuses a file already there without a template in the model.
     */
    private static void planContent(Setup s, Member member, EObject content)
    {
        IFile file = s.sourceFs().getFile(content);
        if (file == null || !file.exists())
        {
            throw new IllegalStateException("The content file of " + member.fqn + " is missing in '"
                + s.source().getName() + "'. Save and refresh the source, then preview again.");
        }
        String path = file.getProjectRelativePath().toPortableString();
        MetadataCloneContent kind = MetadataCloneContent.classify(path, null);
        try (InputStream input = file.getContents(true))
        {
            member.files.put(CONTENT, new MetadataClonePlan.Resource(kind.hash(input), kind));
        }
        catch (Exception e)
        {
            throw new IllegalStateException("Cannot read '" + path + "'. Save and refresh the source, then preview "
                + "again.", e);
        }
        member.relative.put(CONTENT, path);
        IFile target = s.target().getFile(path);
        if (target.exists() || NativeMetadataClone.onDisk(target))
        {
            throw new MetadataClonePlan.Refusal("'" + path + "' already exists in project '" + s.target().getName()
                + "' without a template in the model; clone never overwrites a file. Remove the stray file, then "
                + "preview again.");
        }
    }

    /** The resource the post-export verification checks: the destination file holds the source's bytes. */
    static JsonObject resource(Setup s, Member member, EObject content)
    {
        IFile written = s.targetFs().getFile(content);
        String expected = member.relative.get(CONTENT);
        if (written == null || !expected.equals(written.getProjectRelativePath().toPortableString()))
        {
            throw new IllegalStateException("EDT placed the adopted content of " + member.fqn + " elsewhere than "
                + "planned ('" + expected + "'); nothing was written.");
        }
        MetadataClonePlan.Resource planned = member.files.get(CONTENT);
        JsonObject resource = new JsonObject();
        resource.addProperty("file", expected);
        resource.addProperty("sourceHash", planned.hash());
        planned.content().put(resource);
        resource.addProperty("copied", true);
        resource.addProperty("modeled", false);
        return resource;
    }

    /**
     * Refuses a destination that is not another extension of the source's base: only there is the same base
     * template adoptable.
     *
     * @return the refusal, or {@code null} when both extend {@code sourceBase}
     */
    static String baseRefusal(String address, String projectName, String sourceBase, String targetName,
        boolean targetExtension, String targetBase)
    {
        if (sourceBase == null)
        {
            return address + " is adopted, but the base configuration of extension '" + projectName + "' is not "
                + "loaded. Import or open it, wait for list_projects to report it ready, then preview again.";
        }
        if (targetExtension && sourceBase.equals(targetBase))
        {
            return null;
        }
        return address + " is adopted from the base configuration '" + sourceBase + "' and its content can only be "
            + "cloned into another extension of '" + sourceBase + "'; '" + targetName + "' "
            + (targetExtension ? "extends '" + targetBase + "'" : "is not an extension") + ". Pass an extension of '"
            + sourceBase + "' as targetProjectName (list_projects), or adopt the template there with "
            + "adopt_metadata_object and edit it with template_content.";
    }

    /** Only a SpreadsheetDocument content is a model EDT's adopter extends and this clone can replace. */
    static String typeRefusal(String address, TemplateType type, String targetName)
    {
        if (type == TemplateType.SPREADSHEET_DOCUMENT)
        {
            return null;
        }
        return address + " is a " + (type == null ? "template without a type" : type.getName()) + " template; "
            + "only an adopted SpreadsheetDocument template's content is cloned. Adopt it into '" + targetName
            + "' with adopt_metadata_object and edit its content there with template_content.";
    }

    /** Clone never overwrites: the destination's own adoption keeps its content. */
    static String presentRefusal(String address, String targetName)
    {
        return address + " is already in extension '" + targetName + "' (adopted or own); clone never overwrites a "
            + "template's content. Remove it there first with delete_metadata, then preview again, or edit it with "
            + "template_content.";
    }

    /**
     * Whether adopting the base owner supplies {@code reference} ({@code Top} or {@code Top#path}): the owner itself
     * or what the base owner holds directly, such as its produced types. EDT adopts the owner without its members, so
     * a member reference (and one only the source extension has) stays missing.
     */
    static boolean suppliedByAdoption(String reference, String ownerFqn, MdObject baseOwner, String baseNamespace,
        Function<URI, EObject> resolve)
    {
        int hash = reference.indexOf('#');
        String top = hash < 0 ? reference : reference.substring(0, hash);
        if (!top.equalsIgnoreCase(ownerFqn))
        {
            return false;
        }
        if (hash < 0)
        {
            return true;
        }
        EObject holder = resolve.apply(
            BmUriUtil.createContainedBmObjectUri(baseNamespace, top, reference.substring(hash + 1)));
        while (holder != null && !(holder instanceof MdObject))
        {
            holder = holder.eContainer();
        }
        return holder instanceof MdObject md && md.getUuid() != null && md.getUuid().equals(baseOwner.getUuid());
    }

    static void append(StringBuilder text, Member member)
    {
        text.append(member.fqn).append(":adopted\n").append(MetadataClonePlan.modelFingerprint(member.source))
            .append('\n').append(MetadataClonePlan.modelFingerprint(member.source.getTemplate())).append('\n')
            .append("base=").append(member.base.getUuid()).append('\n');
        member.files.forEach((key, resource) -> text.append(key).append('=').append(member.relative.get(key))
            .append(':').append(resource.hash()).append('\n'));
        if (member.owner == null)
        {
            text.append("owner=absent\n");
            return;
        }
        text.append("owner=").append(member.owner.getUuid()).append(':').append(member.owner.getObjectBelonging())
            .append('\n');
        for (Object existing : (List<?>)member.owner.eGet(member.feature))
        {
            if (existing instanceof MdObject other)
            {
                text.append("target:").append(other.getName().toLowerCase(Locale.ROOT)).append(':')
                    .append(other.getUuid()).append('\n');
            }
        }
    }

    /**
     * Adopts the member's base template into the destination inside {@code tx} and replaces the adopted content
     * by the source's.
     *
     * @param requested receives the top FQNs the adoption changed, Configuration last
     * @return the adopted template, whose content is attached in {@code tx}
     */
    static BasicTemplate write(IBmTransaction tx, Setup s, Member member, List<String> requested)
    {
        IModelObjectAdopter adopter = ExtensionServices.modelObjectAdopter();
        IV8Project project = EdtAccess.projects().getV8ProjectManager().getProject(s.target());
        if (adopter == null || !(project instanceof IExtensionProject extension))
        {
            throw new IllegalStateException("EDT's adopter or extension '" + s.target().getName() + "' became "
                + "unavailable; nothing was written. Preview again.");
        }
        EObject adopted = AdoptionTransaction.adoptInTransaction(tx, adopter, member.base, extension, requested);
        if (!(adopted instanceof BasicTemplate copy) || copy.eContainer() == null
            || !member.source.getName().equals(copy.getName()))
        {
            throw new IllegalStateException("EDT's adopter did not add " + member.fqn + " to extension '"
                + s.target().getName() + "' in this transaction; nothing was written.");
        }
        EObject content = copy.getTemplate();
        if (!(content instanceof SpreadsheetDocument) || content.eIsProxy() || !(content instanceof IBmObject bm)
            || !bm.bmIsTop())
        {
            throw new IllegalStateException("EDT adopted " + member.fqn + " into '" + s.target().getName() + "' "
                + "without spreadsheet content of its own, so the source content has nowhere to go; nothing was "
                + "written. Adopt the template in the EDT UI and compare/merge its content instead.");
        }
        CloneTemplateContent.replace(member.source.getTemplate(), content, outside(tx, s, member.fqn));
        return copy;
    }

    /** A reference into the source project moves to the destination; one the destination lacks stops the write. */
    private static UnaryOperator<EObject> outside(IBmTransaction tx, Setup s, String address)
    {
        Function<URI, EObject> resolve = resolver(tx);
        return value -> {
            URI moved = CloneTemplateContent.moved(CloneTemplateContent.uriOf(value), s.sourceNamespace(),
                s.targetNamespace());
            if (moved == null)
            {
                return value;
            }
            EObject found = resolve.apply(moved);
            if (found == null)
            {
                throw new MetadataClonePlan.Refusal("the content of " + address + " references "
                    + moved.toString() + ", which extension '" + s.target().getName() + "' does not have. Nothing "
                    + "was written. Adopt it there first with adopt_metadata_object, then preview again.");
            }
            return found;
        };
    }

    private static Function<URI, EObject> resolver(IBmTransaction tx)
    {
        return uri -> {
            try
            {
                return tx.getObjectByUri(uri);
            }
            catch (RuntimeException e)
            {
                // An address that cannot be resolved there is reported, not thrown: the caller decides.
                return null;
            }
        };
    }
}
