/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.function.Consumer;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.IPath;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.bm.index.emf.IBmEmfIndexManager;
import com._1c.g5.v8.dt.common.FileUtil;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ISymbolicNameService;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IEditingLanguageManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IResourceLookup;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.md.MdPlugin;
import com._1c.g5.v8.dt.md.copy.AttachingModelObjectCopier;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.version.IRuntimeVersionSupport;
import com.google.inject.Injector;
import org.eclipse.xtext.naming.IQualifiedNameProvider;

/** EDT's paste copier with the requested root name chosen BEFORE attachment and file copying. */
public final class NativeMetadataClone extends AttachingModelObjectCopier implements CopyWrites
{
    private final MdObject source;
    private final String newName;
    private final boolean extensionProject;
    private Consumer<MdObject> onRootAttached = object -> { };
    private final Set<String> attachedTopFqns = new LinkedHashSet<>();
    private final PrefixRename rename;
    private final Map<String, String> rewrittenHashes = new LinkedHashMap<>();
    private final List<String> writtenFiles = new ArrayList<>();
    private final List<String> createdFolders = new ArrayList<>();
    private Map<String, FilePlan> filePlans;
    private boolean wsDefinitions;
    private final List<String> uncertainWrites = new ArrayList<>();
    private Set<String> schemasBefore;
    private IContainer schemaFolder;
    /** The BM namespace an object lives in; replaceable by tests. */
    Function<EObject, String> namespaceOf = NativeMetadataClone::engineId;
    /** Test seam: the BM address of a model object. */
    Function<EObject, URI> addressOf = EcoreUtil::getURI;

    /**
     * The captured resource policy and output hash; only text {@code .bsl} files are rewritten. The copier writes
     * only what the preview approved.
     *
     * @param resource source hash and content policy captured by the preview
     * @param outputHash hash of the rewritten bytes at the preview
     */
    public record FilePlan(MetadataClonePlan.Resource resource, String outputHash)
    {
    }

    /**
     * @param destination the configuration the clone is attached to; like EDT's configuration copier, the
     *     copy keeps the {@code extension} block and {@code objectBelonging} exactly when that configuration
     *     belongs to an extension project
     */
    NativeMetadataClone(Injector services, IBmTransaction tx, IBmModel model, Configuration destination,
        MdObject source, String newName)
    {
        this(services, tx, model, destination, source, newName, PrefixRename.NONE);
    }

    /** @param rename the prefix swap of a set clone: member names, model strings and {@code .bsl} text */
    NativeMetadataClone(Injector services, IBmTransaction tx, IBmModel model, Configuration destination,
        MdObject source, String newName, PrefixRename rename)
    {
        super(services.getInstance(IV8ProjectManager.class), services.getInstance(IModelObjectFactory.class),
            services.getInstance(IRuntimeVersionSupport.class), services.getInstance(IEditingLanguageManager.class),
            services.getInstance(ITopObjectFqnGenerator.class), services.getInstance(IQualifiedNameProvider.class),
            services.getInstance(IResourceLookup.class), services.getInstance(IProjectFileSystemSupportProvider.class),
            services.getInstance(IBmModelManager.class), services.getInstance(IBmEmfIndexManager.class),
            services.getInstance(ISymbolicNameService.class), tx, model);
        this.source = source;
        this.newName = newName;
        this.rename = rename == null ? PrefixRename.NONE : rename;
        IV8ProjectManager projects = services.getInstance(IV8ProjectManager.class);
        this.extensionProject = destination != null && projects != null
            && projects.getProject(destination) instanceof IExtensionProject;
    }

    /** The service's private factory cannot select a name or join an existing BM transaction. */
    public static NativeMetadataClone create(IBmTransaction tx, IBmModel model, Configuration destination,
        MdObject source, String newName, Consumer<MdObject> onRootAttached)
    {
        NativeMetadataClone copier = new NativeMetadataClone(MdPlugin.getDefault().getInjector(), tx, model,
            destination, source, newName);
        copier.onRootAttached = onRootAttached;
        return copier;
    }

    /** A set member's copier: the member keeps {@code newName} and everything inside it follows {@code rename}. */
    public static NativeMetadataClone create(IBmTransaction tx, IBmModel model, Configuration destination,
        MdObject source, String newName, Consumer<MdObject> onRootAttached, PrefixRename rename)
    {
        NativeMetadataClone copier = new NativeMetadataClone(MdPlugin.getDefault().getInjector(), tx, model,
            destination, source, newName, rename);
        copier.onRootAttached = onRootAttached;
        return copier;
    }

    /**
     * Binds the copier to the files the preview captured, keyed by the source project-relative path. A {@code .bsl}
     * that is not in the plan, or whose bytes differ from the plan, stops the copy before anything is written.
     */
    public NativeMetadataClone withFilePlans(Map<String, FilePlan> plans)
    {
        this.filePlans = plans == null ? null : Map.copyOf(plans);
        return this;
    }

    /**
     * Puts the synonyms of every object of the source back on its clone. EDT's copier rewrites a synonym that equals
     * the object's name or its presentation to the text of the new name; a set clone leaves synonyms unchanged.
     * Maps are keyed by language code and are replaced as a whole.
     *
     * @return how many objects got their synonyms back
     */
    public static int restoreSynonyms(MdObject source, MdObject copy)
    {
        Map<String, EObject> originals = MetadataClonePlan.graph(source);
        Map<String, EObject> copies = MetadataClonePlan.graph(copy);
        int restored = 0;
        for (Map.Entry<String, EObject> entry : originals.entrySet())
        {
            if (entry.getValue() instanceof MdObject original && copies.get(entry.getKey()) instanceof MdObject target
                && !new LinkedHashMap<>(original.getSynonym().map()).equals(new LinkedHashMap<>(target.getSynonym().map())))
            {
                Map<String, String> saved = new LinkedHashMap<>(original.getSynonym().map());
                target.getSynonym().clear();
                target.getSynonym().putAll(saved);
                restored++;
            }
        }
        return restored;
    }

    /** Hashes of the rewritten {@code .bsl} files by destination project-relative path. */
    public Map<String, String> rewrittenHashes()
    {
        return Collections.unmodifiableMap(rewrittenHashes);
    }

    /** Destination project-relative paths of every file this copier started to write, in order. */
    @Override
    public List<String> writtenFiles()
    {
        return List.copyOf(writtenFiles);
    }

    /** Whether the destination is an extension project (EDT's {@code extensionProject} copier flag). */
    public boolean isExtensionProject()
    {
        return extensionProject;
    }

    @Override
    protected EObject attach(EObject copy, EObject parent, EReference reference)
    {
        EObject attached = super.attach(copy, parent, reference);
        recordAttachedTop(attached);
        if (parent instanceof Configuration && attached instanceof MdObject)
        {
            onRootAttached.accept((MdObject)attached);
        }
        return attached;
    }

    @Override
    protected <T extends IBmObject> T attachExternalProperty(T object, EObject owner, EReference reference)
    {
        T attached = super.attachExternalProperty(object, owner, reference);
        recordAttachedTop(attached);
        return attached;
    }

    @Override
    protected <T extends IBmObject> T attachModelObject(T object, boolean isTop)
    {
        T attached = super.attachModelObject(object, isTop);
        if (isTop)
        {
            recordAttachedTop(attached);
        }
        return attached;
    }

    /** Actual attached roots, including external models absent from the metadata containment tree. */
    public Set<String> attachedTopFqns()
    {
        return Set.copyOf(attachedTopFqns);
    }

    private void recordAttachedTop(EObject object)
    {
        if (object instanceof IBmObject && ((IBmObject)object).bmIsTop())
        {
            attachedTopFqns.add(((IBmObject)object).bmGetFqn());
        }
    }

    @Override
    protected String generateMdCopyName(MdObject original, MdObject target, EObject parent,
        EReference reference, CopyContext copyContext)
    {
        if (original == source && newName != null)
        {
            copyContext.addCreatedName(target.eClass(), newName);
            return newName;
        }
        if (rename.active() && original != source && original.getName() != null)
        {
            // The planned name of EVERY member, changed or not. EDT's registry of created names is scoped by EClass
            // across the whole copy, so registering "New_Amount" for one tabular section would give the same name in
            // another section a suffix; the preview already refused real collisions inside one owner.
            return rename.name(original.getName());
        }
        return super.generateMdCopyName(original, target, parent, reference, copyContext);
    }

    /**
     * EDT keeps the address of an external-property proxy that is not a BM object (a form attribute's
     * {@code spreadsheetData}), so the copy would still name the source's content; point it at the copy's own.
     */
    @Override
    protected EObject createProxy(IProject sourceProject, EObject sourceParent, EObject source,
        IProject targetProject, EObject targetParent, EReference targetReference, CopyContext context)
    {
        EObject proxy = super.createProxy(sourceProject, sourceParent, source, targetProject, targetParent,
            targetReference, context);
        URI own = ownExternalAddress(sourceParent, proxy, targetParent, targetReference);
        if (own != null)
        {
            ((InternalEObject)proxy).eSetProxyURI(own);
        }
        return proxy;
    }

    /** The copy's own address of an external property still addressed at the source owner's; else null. */
    private URI ownExternalAddress(EObject sourceParent, EObject proxy, EObject targetParent, EReference reference)
    {
        if (!MetadataClonePlan.external(reference) || reference.isMany() || !proxy.eIsProxy())
        {
            return null;
        }
        URI uri = ((InternalEObject)proxy).eProxyURI();
        if (!BmUriUtil.isBmUri(uri) || uri.fragment() == null || !BmUriUtil.isTopObjectUri(uri))
        {
            return null;
        }
        String sourceAddress = topObjectFqnGenerator.generateExternalPropertyFqn(sourceParent, reference);
        // The source's own namespace: the same FQN in another model (e.g. the base) is not the source's property.
        String namespace = namespaceOf.apply(sourceParent);
        if (sourceAddress == null || namespace == null
            || !uri.equals(BmUriUtil.createTopBmObjectUri(namespace, sourceAddress)))
        {
            return null;
        }
        String targetAddress = topObjectFqnGenerator.generateExternalPropertyFqn(targetParent, reference);
        return targetAddress == null ? null
            : BmUriUtil.createTopBmObjectUri(bmModel.getEngine().getId(), targetAddress);
    }

    /**
     * EDT computes some nodes of a form (its standard commands, the global command panel) and never copies them, so
     * inside one project the copy would keep naming the source's node; point it at the copy's own.
     */
    @Override
    protected void copyReference(EObject original, EReference from, EObject target, EReference to,
        CopyContext context, boolean resolveProxies, boolean useOriginalReferences)
    {
        super.copyReference(original, from, target, to, context, resolveProxies, useOriginalReferences);
        if (!to.isDerived() && !to.isTransient() && !to.isContainment())
        {
            retarget(target, to, ownComputedNodes(original, from, context.getCopies()));
        }
    }

    /** The computed source nodes that {@code from} names, by address, each with a proxy of the copy's own one. */
    private Map<URI, EObject> ownComputedNodes(EObject original, EReference from, Map<EObject, EObject> copies)
    {
        Object value = original.eGet(from);
        Map<URI, EObject> own = new LinkedHashMap<>();
        for (Object node : value instanceof List<?> many ? many : Collections.singletonList(value))
        {
            URI address = node instanceof EObject computed ? ownComputedAddress(computed, copies) : null;
            if (address != null)
            {
                EObject proxy = EcoreUtil.create(((EObject)node).eClass());
                ((InternalEObject)proxy).eSetProxyURI(address);
                own.put(addressOf.apply((EObject)node), proxy);
            }
        }
        return own;
    }

    /** Where the copy holds its own node for a computed node inside a copied owner; else null. */
    private URI ownComputedAddress(EObject node, Map<EObject, EObject> copies)
    {
        boolean computed = false;
        EObject child = node;
        while (child != null && !copies.containsKey(child))
        {
            EReference feature = child.eContainmentFeature();
            computed |= feature != null && feature.isTransient();
            child = child.eContainer();
        }
        if (child == null || !computed)
        {
            return null;
        }
        URI owner = addressOf.apply(copies.get(child));
        URI nodeAddress = addressOf.apply(node);
        String sourceOwner = path(addressOf.apply(child));
        if (!BmUriUtil.isBmUri(owner) || !BmUriUtil.isBmUri(nodeAddress)
            || !nodeAddress.fragment().startsWith(sourceOwner))
        {
            return null;
        }
        return owner.trimFragment()
            .appendFragment(path(owner) + nodeAddress.fragment().substring(sourceOwner.length()));
    }

    /** The containment path of an address; a top object's is empty, so a child's path can follow it. */
    private static String path(URI address)
    {
        String fragment = address.fragment();
        return fragment == null || BmUriUtil.isTopObjectFragment(fragment) ? "" : fragment;
    }

    private void retarget(EObject target, EReference reference, Map<URI, EObject> own)
    {
        if (own.isEmpty())
        {
            return;
        }
        Object value = target.eGet(reference, false);
        if (value instanceof List<?>)
        {
            @SuppressWarnings("unchecked")
            List<EObject> nodes = (List<EObject>)value;
            for (int i = 0; i < nodes.size(); i++)
            {
                EObject replacement = own.get(addressOf.apply(nodes.get(i)));
                if (replacement != null)
                {
                    nodes.set(i, replacement);
                }
            }
        }
        else if (value instanceof EObject node && own.containsKey(addressOf.apply(node)))
        {
            target.eSet(reference, own.get(addressOf.apply(node)));
        }
    }

    // Match IModelObjectCopySupport's configuration copier, which is private in EDT.
    @Override
    protected void copyAttribute(EObject original, EAttribute from, EObject target, EAttribute to,
        EObject parent, EReference reference, CopyContext copyContext)
    {
        if ("AdditionalIndex".equals(to.getEContainingClass().getName()) && "id".equals(to.getName())
            && original.eContainer() != null)
        {
            EStructuralFeature.Setting setting = getTarget(to, original, target);
            if (setting != null)
            {
                setting.set(UUID.randomUUID());
            }
            return;
        }
        super.copyAttribute(original, from, target, to, parent, reference, copyContext);
    }

    /** String attributes follow the prefix swap; synonyms and titles are map entries and stay as they are. */
    @Override
    protected void copyAttributeValue(EObject original, EAttribute attribute, Object value,
        EStructuralFeature.Setting setting)
    {
        super.copyAttributeValue(original, attribute, renamedValue(attribute, value), setting);
    }

    private Object renamedValue(EAttribute attribute, Object value)
    {
        if (!rename.active() || attribute == null || !renamesStrings(attribute))
        {
            return value;
        }
        if (value instanceof String text)
        {
            return rename.text(text);
        }
        if (value instanceof List<?> items && !items.isEmpty() && items.stream().allMatch(String.class::isInstance))
        {
            List<Object> result = new ArrayList<>(items.size());
            items.forEach(item -> result.add(rename.text((String)item)));
            return result;
        }
        return value;
    }

    /** Whether a string attribute belongs to the set rename: model strings, not names (hooked) or map entries. */
    public static boolean renamesStrings(EAttribute attribute)
    {
        return attribute.getEAttributeType() == EcorePackage.Literals.ESTRING
            && attribute != MdClassPackage.Literals.MD_OBJECT__NAME
            && attribute.getEContainingClass().getInstanceClass() != java.util.Map.Entry.class;
    }

    // EDT's ConfigurationAwareModelObjectCopier drops the extension block and objectBelonging only outside an
    // extension project; inside one it copies both.
    @Override
    protected boolean shouldCopyContainment(EObject original, EReference from, EObject target,
        EReference to, CopyContext copyContext)
    {
        return (extensionProject || from != MdClassPackage.Literals.MD_OBJECT__EXTENSION)
            && super.shouldCopyContainment(original, from, target, to, copyContext);
    }

    @Override
    protected boolean shouldCopyAttribute(EAttribute from, EObject original, EAttribute to,
        EObject target, CopyContext copyContext)
    {
        // Keep the fresh node UUID assigned by EDT's ExchangePlanInitializer.
        return to != MdClassPackage.Literals.EXCHANGE_PLAN__THIS_NODE
            && (extensionProject || from != MdClassPackage.Literals.MD_OBJECT__OBJECT_BELONGING)
            && super.shouldCopyAttribute(from, original, to, target, copyContext);
    }

    @Override
    protected void copyResource(IFile sourceFile, IFile targetFile)
    {
        // Physical too: a file on disk the workspace has not seen yet is still not this call's to replace or remove.
        if (targetFile.exists() || onDisk(targetFile))
        {
            throw new IllegalStateException("Clone would overwrite '" + targetFile.getProjectRelativePath()
                + "'. Inspect the destination files and choose an unused name.");
        }
        if (wsDefinitions && schemasBefore == null)
        {
            // EDT copies the WSDL's .xsd siblings after this write; a before/after listing tracks exactly those.
            schemaFolder = targetFile.getParent();
            schemasBefore = schemaNames(schemaFolder);
        }
        String path = targetFile.getProjectRelativePath().toPortableString();
        recordCreatedFolders(targetFile);
        writtenFiles.add(path);
        if (rename.active() && "bsl".equalsIgnoreCase(targetFile.getFileExtension()) && sourceFile.exists())
        {
            FilePlan plan = plannedFile(sourceFile);
            MetadataCloneContent content = plan == null
                ? MetadataCloneContent.classify(sourceFile.getProjectRelativePath().toPortableString(), null)
                : plan.resource().content();
            if (content != MetadataCloneContent.TEXT)
            {
                super.copyResource(sourceFile, targetFile);
                return;
            }
            rewriteModule(sourceFile, targetFile, plan, path);
            return;
        }
        super.copyResource(sourceFile, targetFile);
    }

    /** Writes the renamed text of a module, checked against the preview; any failure stops the clone. */
    private void rewriteModule(IFile sourceFile, IFile targetFile, FilePlan plan, String path)
    {
        // EDT's own copy only logs a failure; a half-rewritten module must stop the clone instead.
        try (InputStream input = sourceFile.getContents(true))
        {
            byte[] original = input.readAllBytes();
            if (plan != null && !plan.resource().hash().equals(MetadataClonePlan.bytesHash(original)))
            {
                throw new IllegalStateException("the source module '" + sourceFile.getProjectRelativePath()
                    + "' changed after the preview");
            }
            byte[] bytes = rename.rewriteUtf8(original);
            String hash = MetadataClonePlan.bytesHash(bytes);
            if (plan != null && !plan.outputHash().equals(hash))
            {
                throw new IllegalStateException("the rewrite of '" + sourceFile.getProjectRelativePath()
                    + "' differs from the previewed one");
            }
            FileUtil.createParentFolders(targetFile);
            targetFile.create(new ByteArrayInputStream(bytes), true, null);
            rewrittenHashes.put(path, plan == null ? hash : plan.outputHash());
        }
        catch (Exception e)
        {
            throw new IllegalStateException("Cannot rewrite '" + path + "': " + e.getMessage()
                + ". Inspect the destination files before retrying.", e);
        }
    }

    /** EDT copies a WSDL's {@code .xsd} siblings itself after {@link #copyResource}, so they are recorded there. */
    @Override
    protected void copyExternalPropertyResource(CopyContext context, IProject projectFrom, IProject projectTo,
        IProjectFileSystemSupport fsTo, IProjectFileSystemSupport fsFrom, EObject owner, EReference reference,
        EObject externalProperty)
    {
        wsDefinitions = externalProperty != null && "WSDefinitions".equals(externalProperty.eClass().getName());
        schemasBefore = null;
        schemaFolder = null;
        boolean copied = false;
        try
        {
            super.copyExternalPropertyResource(context, projectFrom, projectTo, fsTo, fsFrom, owner, reference,
                externalProperty);
            copied = true;
        }
        finally
        {
            wsDefinitions = false;
            if (schemasBefore != null)
            {
                recordNewSchemas(schemaFolder, schemasBefore, copied);
            }
        }
    }

    /**
     * Records the {@code .xsd} files that appeared in {@code folder} since {@code before}. When the folder cannot be
     * listed, its schemas are uncertain writes; that stops the clone unless it is already failing.
     */
    void recordNewSchemas(IContainer folder, Set<String> before, boolean failIfUnlisted)
    {
        Set<String> after;
        try
        {
            after = schemaNames(folder);
        }
        catch (IllegalStateException e)
        {
            uncertainWrites.add(folder.getProjectRelativePath().toPortableString() + "/*.xsd");
            if (failIfUnlisted)
            {
                throw e;
            }
            return;
        }
        for (String name : after)
        {
            String path =
                folder.getFile(new org.eclipse.core.runtime.Path(name)).getProjectRelativePath().toPortableString();
            if (!before.contains(name) && !writtenFiles.contains(path))
            {
                writtenFiles.add(path);
            }
        }
    }

    /** The {@code .xsd} file names physically in {@code folder}, sorted; empty when the folder does not exist yet. */
    static Set<String> schemaNames(IContainer folder)
    {
        IPath location = folder.getLocation();
        if (location == null)
        {
            throw new IllegalStateException("Cannot locate '" + folder.getProjectRelativePath()
                + "' to track the schemas the clone copies. Inspect the destination files before retrying.");
        }
        java.nio.file.Path directory = location.toFile().toPath();
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
        {
            return new TreeSet<>();
        }
        try (Stream<java.nio.file.Path> entries = Files.list(directory))
        {
            Set<String> names = new TreeSet<>();
            entries.map(entry -> entry.getFileName().toString())
                .filter(name -> name.toLowerCase(Locale.ROOT).endsWith(".xsd"))
                .forEach(names::add);
            return names;
        }
        catch (IOException | UncheckedIOException e)
        {
            throw new IllegalStateException("Cannot list '" + folder.getProjectRelativePath()
                + "' to track the schemas the clone copies: " + e.getMessage()
                + ". Inspect the destination files before retrying.", e);
        }
    }

    /** Folder patterns whose content this copier may have written but could not list; never confirmed absent. */
    @Override
    public List<String> uncertainWrites()
    {
        return List.copyOf(uncertainWrites);
    }

    /** The missing folders the write of {@code file} creates, outermost first; checked before anything is written. */
    private void recordCreatedFolders(IFile file)
    {
        List<String> missing = new ArrayList<>();
        // Physical too: a folder on disk the workspace has not seen yet is not this call's to remove.
        for (IContainer parent = file.getParent(); parent instanceof IFolder && !parent.exists() && !onDisk(parent);
            parent = parent.getParent())
        {
            missing.add(0, parent.getProjectRelativePath().toPortableString());
        }
        for (String folder : missing)
        {
            if (!createdFolders.contains(folder))
            {
                createdFolders.add(folder);
            }
        }
    }

    /** Whether {@code resource} exists on disk, seen by the workspace or not. */
    public static boolean onDisk(IResource resource)
    {
        IPath location = resource.getLocation();
        return location != null && Files.exists(location.toFile().toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /** The engine id of the nearest attached object up the containment, or null when none is attached. */
    private static String engineId(EObject object)
    {
        for (EObject current = object; current != null; current = current.eContainer())
        {
            if (current instanceof IBmObject bm && bm.bmGetEngine() != null)
            {
                return bm.bmGetEngine().getId();
            }
        }
        return null;
    }

    /** Project-relative folders this copier's writes created, outermost first. */
    @Override
    public List<String> createdFolders()
    {
        return List.copyOf(createdFolders);
    }

    /** The preview's resource policy; refuses a module the preview did not see before opening its bytes. */
    private FilePlan plannedFile(IFile sourceFile)
    {
        if (filePlans == null)
        {
            return null;
        }
        String key = sourceFile.getProjectRelativePath().toPortableString();
        FilePlan plan = filePlans.get(key);
        if (plan == null)
        {
            throw new IllegalStateException("the module '" + key + "' was not part of the preview");
        }
        return plan;
    }
}
