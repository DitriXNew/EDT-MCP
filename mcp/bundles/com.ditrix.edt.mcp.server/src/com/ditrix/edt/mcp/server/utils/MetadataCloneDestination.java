/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/**
 * The other project of a cross-project clone (issue #933 PR-3). EDT pastes a top object into another project with the
 * DESTINATION's copier inside one destination transaction: every reference leaving the copied graph becomes a proxy
 * with the same address in the destination namespace ({@code AttachingModelObjectCopier.createProxy} /
 * {@code copyReferenceTypeDescription}), so a referenced object the destination lacks is a dangling proxy. One BM
 * transaction reads every active namespace by URI, so the source, the destination and an extension destination's base
 * configuration are all read in that same transaction.
 */
public final class MetadataCloneDestination
{
    /** The longest list of missing references a refusal message spells out; the structured list is complete. */
    static final int MESSAGE_LIMIT = 20;

    public final String projectName;
    public final Configuration configuration;
    public final boolean extension;
    /** The extension destination's base configuration; {@code null} for a configuration destination. */
    public final Configuration base;
    public final String baseProjectName;
    /** The BM namespace of {@link #base}; {@code null} for a configuration destination. */
    private final String baseNamespace;
    private final String sourceNamespace;
    /** The BM namespace of the base configuration of the SOURCE project when that is an extension; else null. */
    private final String sourceBaseNamespace;
    private final String namespace;
    private final Function<URI, EObject> resolve;
    private final Predicate<String> folderExists;

    MetadataCloneDestination(Projects projects, Configuration configuration, Configuration base,
        Function<URI, EObject> resolve, Predicate<String> folderExists)
    {
        this.projectName = projects.projectName();
        this.configuration = configuration;
        this.extension = projects.extension();
        this.base = base;
        this.baseProjectName = projects.baseProjectName();
        this.baseNamespace = projects.baseNamespace();
        this.sourceNamespace = projects.sourceNamespace();
        this.sourceBaseNamespace = projects.sourceBaseNamespace();
        this.namespace = projects.namespace();
        this.resolve = resolve;
        this.folderExists = folderExists;
    }

    /**
     * The projects of a cross-project clone, each by name and BM namespace: the destination, whether it is an
     * extension and its base configuration, the source, and the source's base configuration.
     *
     * @param projectName the destination project
     * @param namespace the BM namespace of the destination project
     * @param extension whether the destination is an extension project
     * @param baseProjectName the project of the extension destination's base configuration
     * @param baseNamespace the BM namespace of that base configuration
     * @param sourceNamespace the BM namespace of the source project
     * @param sourceBaseNamespace the namespace of the base configuration of the source project when the source
     *     project is an extension and that base is known; {@code null} otherwise
     */
    public record Projects(String projectName, String namespace, boolean extension, String baseProjectName,
        String baseNamespace, String sourceNamespace, String sourceBaseNamespace)
    {
        /** The same projects without the base namespace: a configuration destination has no base. */
        private Projects withoutBase()
        {
            return new Projects(projectName, namespace, extension, baseProjectName, null, sourceNamespace,
                sourceBaseNamespace);
        }
    }

    /**
     * Reads the destination in {@code tx}, which may belong to any of the involved models.
     *
     * @param folderExists whether a project-relative folder exists in the destination project
     */
    public static MetadataCloneDestination read(IBmTransaction tx, Projects projects, Predicate<String> folderExists)
    {
        Function<URI, EObject> resolve = uri -> {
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
        boolean extension = projects.extension();
        Configuration configuration = configuration(resolve, projects.namespace(), projects.projectName());
        Configuration base = extension ? configuration(resolve, projects.baseNamespace(), projects.baseProjectName())
            : null;
        return new MetadataCloneDestination(extension ? projects : projects.withoutBase(), configuration, base,
            resolve, folderExists);
    }

    /**
     * Whether the source lives in the base configuration of this extension destination. The extension inherits
     * every base object, adopted or not, so the source stays visible next to its clone there, as it does in a clone
     * inside one project: what follows from the two living side by side applies to this clone too.
     */
    public boolean inheritsSource()
    {
        return extension && baseNamespace != null && baseNamespace.equals(sourceNamespace);
    }

    /**
     * Whether the source is an own object of an extension of the configuration this destination belongs to: the
     * destination is that configuration itself, or another extension of it. The destination project does not see
     * such a source, but the configuration extended by the source's extension holds the source and the clone
     * together, like the other direction ({@link #inheritsSource}) does.
     */
    public boolean extendedTogetherWithSource()
    {
        String root = extension ? baseNamespace : namespace;
        return root != null && root.equals(sourceBaseNamespace);
    }

    /**
     * Where the source is when one configuration, extended or not, holds it together with the clone although the
     * two are in different projects; {@code null} when no configuration holds both. A side-by-side warning of a
     * clone inside one project applies exactly when this is not {@code null}, and ends with it.
     *
     * @param sourceProjectName the project of the source
     */
    String sourceNote(String sourceProjectName)
    {
        if (inheritsSource())
        {
            return "The source stays in '" + baseProjectName + "', the base configuration that extension '"
                + projectName + "' inherits, so the extended configuration has both.";
        }
        if (!extendedTogetherWithSource())
        {
            return null;
        }
        return extension ? "The source stays in extension '" + sourceProjectName + "', which extends '"
            + baseProjectName + "' like extension '" + projectName + "' does, so the configuration extended by both "
            + "has both."
            : "The source stays in '" + sourceProjectName + "', an extension of '" + projectName
                + "', so the configuration extended by it has both.";
    }

    /**
     * The warning for a clone that keeps its source's name while the source stays an own object of an extension of
     * the same configuration ({@link #extendedTogetherWithSource}): the rule {@link #checkName} refuses on in the
     * other direction is then broken from the source's side. A warning, not a refusal: moving an own object of an
     * extension into its base configuration needs the same name, and the source is removed afterwards.
     *
     * @return the warning, or {@code null} when the names differ or no extended configuration holds both
     */
    String sameNameWarning(MdObject source, String newName, String sourceProjectName)
    {
        String name = effectiveName(source, newName);
        if (!extendedTogetherWithSource() || !name.equalsIgnoreCase(source.getName()))
        {
            return null;
        }
        String address = source.eClass().getName() + "." + name;
        return extension ? address + " keeps the name of its source, an own object of extension '"
            + sourceProjectName + "', which extends '" + baseProjectName + "' like extension '" + projectName
            + "' does: own objects of two extensions with one name collide when both extensions are applied. Pass "
            + "a newName, or remove or rename the source in its extension after the clone."
            : address + " keeps the name of its source, an own object of '" + sourceProjectName
                + "', an extension of '" + projectName + "': an own object of an extension must not repeat a base "
                + "name. Remove or rename the source in the extension after the clone, or pass a newName.";
    }

    /** The source project's configuration, read in the destination's transaction by its namespace. */
    public static Configuration source(IBmTransaction tx, String namespace, String projectName)
    {
        return configuration(tx::getObjectByUri, namespace, projectName);
    }

    private static Configuration configuration(Function<URI, EObject> resolve, String namespace, String projectName)
    {
        EObject root = namespace == null ? null : resolve.apply(BmUriUtil.createTopBmObjectUri(namespace,
            "Configuration")); //$NON-NLS-1$
        if (!(root instanceof Configuration))
        {
            throw new IllegalStateException("The configuration of project '" + projectName + "' is not loaded. "
                + "Wait for list_projects to report it ready, then preview again.");
        }
        return (Configuration)root;
    }

    /** The clone's name in this destination: newName, or the source name EDT keeps when it is free there. */
    public static String effectiveName(MdObject source, String newName)
    {
        return newName == null ? source.getName() : newName;
    }

    /**
     * Refuses a name the destination already uses for this kind, and, in an extension, a name its base configuration
     * uses for an object the extension has not adopted: an own extension object must not repeat a base name.
     */
    public void checkName(MdObject source, String newName)
    {
        String kind = source.eClass().getName();
        String name = effectiveName(source, newName);
        String address = kind + "." + name;
        String advice = newName == null ? "Pass a newName that is unused there." : "Choose another newName.";
        if (MetadataTypeUtils.findObject(configuration, kind, name) != null)
        {
            throw new MetadataClonePlan.Refusal(address + " already exists in project '" + projectName
                + "' (case-insensitive). " + advice);
        }
        String clash = MetadataClonePlan.baseNameClash(base, source, name, projectName, baseProjectName, false,
            advice);
        if (clash == null)
        {
            clash = MetadataClonePlan.sessionParameterClash(configuration, base, source, name, projectName,
                baseProjectName, false);
        }
        if (clash != null)
        {
            throw new MetadataClonePlan.Refusal(clash);
        }
        String dcs = dataCompositionSchemaRefusal(source);
        if (dcs != null)
        {
            throw new MetadataClonePlan.Refusal(dcs);
        }
    }

    /**
     * The data composition schema of a template is a separate model that {@link #missingReferences} does not walk, so
     * its type references could dangle in another project. Until it is checked, such a template is not cloned there.
     */
    static String dataCompositionSchemaRefusal(MdObject source)
    {
        if (!(source instanceof BasicTemplate)
            || ((BasicTemplate)source).getTemplateType() != TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            return null;
        }
        return "CommonTemplate." + source.getName() + " is a data composition schema: references inside a data "
            + "composition schema (field and parameter types) are not checked yet for a clone into another project, "
            + "so the clone is refused to avoid dangling references. Clone it within the same project (omit "
            + "targetProjectName), or move it with export_configuration_to_xml and import_configuration_from_xml.";
    }

    /** Whether the destination already has the clone's object folder (relative to the destination project). */
    public boolean folderExists(String projectRelativeFolder)
    {
        return folderExists.test(projectRelativeFolder);
    }

    /**
     * Objects the copied graph references that the destination lacks, as BM addresses: a top object FQN, or
     * {@code TopFqn#/path} when the top object exists but the referenced member does not. Derived from every ordinary
     * reference of every copied node (types in type descriptions, owners, register records, form and rights targets
     * alike), not from a list of features. A reference the source itself cannot resolve is not this clone's loss
     * and is left out.
     */
    public List<String> missingReferences(MdObject source)
    {
        return missingReferences(source, Set.of());
    }

    /**
     * {@link #missingReferences(MdObject)} for one member of a set that is cloned together: an object of the set
     * (and its members) is not missing, it is copied by the same operation.
     *
     * @param setTops the top FQNs ({@code Kind.Name}, source names) of every object of the set
     */
    public List<String> missingReferences(MdObject source, Set<String> setTops)
    {
        return missingReferences(source, sourceNamespace, namespace, resolve, setTops);
    }

    static List<String> missingReferences(MdObject source, String sourceNamespace, String namespace,
        Function<URI, EObject> resolve)
    {
        return missingReferences(source, sourceNamespace, namespace, resolve, Set.of());
    }

    static List<String> missingReferences(MdObject source, String sourceNamespace, String namespace,
        Function<URI, EObject> resolve, Set<String> setTops)
    {
        String sourceFqn = source.eClass().getName() + "." + source.getName();
        Map<String, EObject> graph = MetadataClonePlan.graph(source);
        Set<EObject> owned = Collections.newSetFromMap(new IdentityHashMap<>());
        owned.addAll(graph.values());
        Set<String> missing = new TreeSet<>();
        Function<EObject, String> labelOf = target -> missingLabel(EcoreUtil.getURI(target), sourceFqn,
            sourceNamespace, namespace, resolve, setTops);
        for (EObject node : graph.values())
        {
            for (EReference reference : node.eClass().getEAllReferences())
            {
                if (reference.isContainment() || reference.isContainer() || reference.isDerived()
                    || reference.isTransient() || MetadataClonePlan.external(reference))
                {
                    continue;
                }
                addMissing(node.eGet(reference, false), owned, labelOf, missing);
            }
        }
        return new ArrayList<>(missing);
    }

    /** Adds the label of every target of {@code value} outside {@code owned} that the destination lacks. */
    private static void addMissing(Object value, Set<EObject> owned, Function<EObject, String> labelOf,
        Set<String> missing)
    {
        Iterable<?> targets = value instanceof Iterable<?> ? (Iterable<?>)value : Collections.singletonList(value);
        for (Object target : targets)
        {
            if (!(target instanceof EObject) || owned.contains(target))
            {
                continue;
            }
            String label = labelOf.apply((EObject)target);
            if (label != null)
            {
                missing.add(label);
            }
        }
    }

    private static String missingLabel(URI uri, String sourceFqn, String sourceNamespace, String namespace,
        Function<URI, EObject> resolve, Set<String> setTops)
    {
        if (uri == null || !BmUriUtil.isBmUri(uri))
        {
            // Platform types, standard command groups and other non-model values exist everywhere.
            return null;
        }
        String top = BmUriUtil.extractTopObjectFqn(uri);
        if (top == null || top.equals(sourceFqn) || top.startsWith(sourceFqn + "."))
        {
            // The source's own members are copied with it.
            return null;
        }
        if (inSet(top, setTops))
        {
            // A member of another object of the set is copied by the same operation, and EDT creates the types
            // that the copy produces.
            return null;
        }
        return describeMissingMember(uri, sourceNamespace, namespace, resolve, top);
    }

    private static String describeMissingMember(URI uri, String sourceNamespace, String namespace,
        Function<URI, EObject> resolve, String top)
    {
        boolean member = !BmUriUtil.isTopObjectUri(uri);
        String path = member ? BmUriUtil.extractContainmentPath(uri) : null;
        if (resolve.apply(retarget(namespace, top, path)) != null)
        {
            return null;
        }
        String origin = BmUriUtil.extractNamespace(uri);
        EObject found = resolve.apply(retarget(origin == null ? sourceNamespace : origin, top, path));
        if (found == null)
        {
            return null;
        }
        if (!member || resolve.apply(retarget(namespace, top, null)) == null)
        {
            return top;
        }
        // A missing member that has a metadata address is named by it: adopt_metadata_object takes that FQN.
        String address = found instanceof MdObject ? MetadataNodeResolver.resolvableAddressOf((MdObject)found) : null;
        return address != null ? address : top + "#" + path;
    }

    private static boolean inSet(String top, Set<String> setTops)
    {
        for (String setTop : setTops)
        {
            if (top.equals(setTop) || top.startsWith(setTop + "."))
            {
                return true;
            }
        }
        return false;
    }

    private static URI retarget(String namespace, String top, String path)
    {
        return path == null ? BmUriUtil.createTopBmObjectUri(namespace, top)
            : BmUriUtil.createContainedBmObjectUri(namespace, top, path);
    }

    /** The refusal for a non-empty {@link #missingReferences(MdObject)} result. */
    public MissingReferences missing(String sourceFqn, List<String> references)
    {
        StringBuilder text = new StringBuilder("the clone of ").append(sourceFqn).append(" would reference ")
            .append(references.size()).append(references.size() == 1 ? " object" : " objects")
            .append(" that project '").append(projectName).append("' does not have: ");
        text.append(String.join(", ", references.subList(0, Math.min(MESSAGE_LIMIT, references.size()))));
        if (references.size() > MESSAGE_LIMIT)
        {
            text.append(", and ").append(references.size() - MESSAGE_LIMIT).append(" more (see missingReferences)");
        }
        text.append(". Nothing was written. ");
        if (extension)
        {
            text.append("Adopt them into the extension first with adopt_metadata_object (projectName '")
                .append(baseProjectName).append("', extensionProjectName '").append(projectName)
                .append("'), or remove the references from the source, then preview again.");
        }
        else
        {
            text.append("Create them in project '").append(projectName).append("' first (create_metadata or "
                + "clone_metadata_object), or remove the references from the source, then preview again.");
        }
        return new MissingReferences(text.toString(), references);
    }

    /** Destination state the copy depends on: its kind, configuration root, same-kind names and the base names. */
    void appendFingerprint(StringBuilder content, MdObject source, List<String> missing)
    {
        String kind = source.eClass().getName();
        content.append("\ntarget=").append(projectName).append(":extension=").append(extension).append('\n');
        MetadataClonePlan.appendModel(content, Collections.singletonMap("targetConfiguration", configuration));
        for (MdObject sibling : MetadataTypeUtils.getObjects(configuration, kind))
        {
            content.append("target:").append(sibling.getName()).append(':').append(sibling.getUuid()).append('\n');
        }
        if (base != null)
        {
            content.append("base=").append(baseProjectName).append('\n');
            for (MdObject sibling : MetadataTypeUtils.getObjects(base, kind))
            {
                content.append("base:").append(sibling.getName()).append(':').append(sibling.getUuid()).append('\n');
            }
        }
        content.append("missing=").append(missing).append('\n');
    }

    /** A final refusal that also carries the complete list of missing references. */
    public static final class MissingReferences extends MetadataClonePlan.Refusal
    {
        private static final long serialVersionUID = 1L;

        public final transient List<String> references;

        public MissingReferences(String message, List<String> references)
        {
            super(message);
            this.references = List.copyOf(references);
        }
    }
}
