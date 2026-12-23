/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.common.StringUtils;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.picture.PictureExtension;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.form.model.FormPicture;
import com._1c.g5.v8.dt.form.pictures.PictureFqnParts;
import com._1c.g5.v8.dt.form.pictures.PictureFqnUtil;
import com._1c.g5.v8.dt.htmldocument.model.HtmlDocumentPage;
import com._1c.g5.v8.dt.mcore.HelpPage;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.RegisterWriteMode;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.rights.model.ObjectRights;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com._1c.g5.v8.dt.rights.model.ObjectRight;
import com._1c.g5.v8.dt.rights.model.Rls;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldDef;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceScanResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Detached preview and native-copy postconditions. Model-taking methods require a BM boundary. */
public final class MetadataClonePlan
{
    private static final String OWNER = "owner"; //$NON-NLS-1$
    private static final String SUBSYSTEM = "subsystem"; //$NON-NLS-1$
    private static final String TRANSFER_SUPPORT = "transferSupport"; //$NON-NLS-1$
    private static final String REPORTED_ONLY = "reportedOnly"; //$NON-NLS-1$
    private static final String SRC = "/src/"; //$NON-NLS-1$

    /** Each kind is enabled only together with its own live acceptance (fixture + e2e). */
    private static final List<String> KINDS = List.of("Catalog", "Document", "Report", "DataProcessor",
        "Constant", "Enum", "InformationRegister", "ScheduledJob", "CommonModule", "Role",
        "CommonForm", "ExchangePlan", "CommonTemplate", "CommonCommand", "FunctionalOption", "CommonPicture");
    public static final Set<String> SUPPORTED = Set.copyOf(KINDS);
    private static final String KIND_LIST = String.join(", ", KINDS.subList(0, KINDS.size() - 1))
        + " or " + KINDS.get(KINDS.size() - 1);
    private static final String EXTERNAL_PROPERTY = "http://www.1c.ru/v8/dt/common/ExternalProperty";

    public final String sourceFqn;
    public final String fingerprint;
    public final JsonArray incoming;
    public final boolean referenceScanComplete;
    public final Map<String, Resource> files;
    public final List<String> topFqns;
    public final String folder;
    public final String sourceFile;
    public final String uuid;
    public final int modelObjects;
    public final List<String> kindWarnings;

    private MetadataClonePlan(String sourceFqn, String fingerprint, JsonArray incoming,
        boolean referenceScanComplete, Footprint footprint, List<String> kindWarnings)
    {
        this.sourceFqn = sourceFqn;
        this.fingerprint = fingerprint;
        this.incoming = incoming;
        this.referenceScanComplete = referenceScanComplete;
        this.files = Collections.unmodifiableMap(new TreeMap<>(footprint.files()));
        this.topFqns = List.copyOf(footprint.topFqns());
        this.folder = footprint.folder();
        this.sourceFile = footprint.sourceFile();
        this.uuid = footprint.uuid();
        this.modelObjects = footprint.modelObjects();
        this.kindWarnings = List.copyOf(kindWarnings);
    }

    /** Raw-byte hash and content policy captured together; neither is inferred again by readers. */
    public record Resource(String hash, MetadataCloneContent content)
    {
    }

    /** What the source occupies: its owned files, top objects, folder, metadata file, UUID and model size. */
    record Footprint(Map<String, Resource> files, List<String> topFqns, String folder, String sourceFile,
        String uuid, int modelObjects)
    {
    }

    /**
     * The source object and the project it lives in: its project, BM model, configuration and filesystem
     * boundary. In a clone into another project all of them are the SOURCE project's.
     */
    public record Origin(IProject project, IBmModel model, Configuration config, MdObject source,
        IProjectFileSystemSupport fs)
    {
    }

    /**
     * Where the clone goes: the destination's project kind, the other project of a cross-project clone or the
     * base configuration of an extension, and the set and prefix policy that decide the final names.
     */
    private record Placement(boolean extensionProject, MetadataCloneDestination destination, Configuration base,
        String baseProjectName, Set<String> setTops, PrefixRename rename)
    {
    }

    public String hash()
    {
        return ContentHash.of(fingerprint);
    }

    /** Validate before entering the workbench, including malformed JSON that JsonUtils would drop. */
    public static String requestError(String fqn, String newName, boolean confirm, String expectedHash,
        String rawTransfer)
    {
        if (!supportedAddress(fqn))
        {
            return "Unsupported source '" + fqn + "'. Pass one top object as Type.Name (e.g. Catalog.Name) "
                + "in a configuration or extension project; Type is one of " + KIND_LIST + "."
                + (ownedTemplate(fqn) ? " An owned template is cloned into another project with clone_metadata_set."
                    : "");
        }
        if (newName != null && (newName.isBlank() || !StringUtils.isValidName(newName)))
        {
            return "Invalid newName '" + newName + "'. Pass a 1C identifier starting with a letter or "
                + "underscore, followed by letters, digits or underscores; omit newName for EDT's free name.";
        }
        if (confirm && (expectedHash == null || expectedHash.isBlank()))
        {
            return "expectedHash is required with confirm=true. Call clone_metadata_object without confirm "
                + "first, then repeat the same newName and transfer selection with its contentHash.";
        }
        return rawTransfer == null ? null : transferError(rawTransfer);
    }

    /** Whether {@code fqn} addresses an owned template: {@code Type.Owner.Template.Name}, either language. */
    public static boolean ownedTemplate(String fqn)
    {
        if (fqn == null)
        {
            return false;
        }
        String[] parts = MetadataTypeUtils.normalizeFqn(fqn).split("\\.", -1);
        MetadataTypeUtils.NestedKindInfo kind = parts.length == 4 ? MetadataTypeUtils.resolveNestedKind(parts[2])
            : null;
        return kind != null && "Template".equals(kind.getEnglish())
            && MetadataTypeUtils.toEnglishSingular(parts[0]) != null && !parts[1].isBlank() && !parts[3].isBlank();
    }

    private static boolean supportedAddress(String fqn)
    {
        String normalized = fqn == null ? "" : MetadataTypeUtils.normalizeFqn(fqn);
        String[] parts = normalized.split("\\.", -1);
        return parts.length == 2 && SUPPORTED.contains(parts[0]) && !parts[1].isBlank();
    }

    private static String transferError(String rawTransfer)
    {
        try
        {
            JsonElement parsed = JsonParser.parseString(rawTransfer);
            if (!parsed.isJsonArray())
            {
                return "transfer must be an array of {kind, owner}; use the owners from a fresh preview.";
            }
            Set<String> selected = new LinkedHashSet<>();
            for (JsonElement element : parsed.getAsJsonArray())
            {
                String error = transferEntryError(element, selected);
                if (error != null)
                {
                    return error;
                }
            }
        }
        catch (RuntimeException e)
        {
            return "Invalid transfer JSON. Pass an array of {kind, owner} from a fresh preview.";
        }
        return null;
    }

    private static String transferEntryError(JsonElement element, Set<String> selected)
    {
        if (!element.isJsonObject())
        {
            return "Each transfer must be {kind, owner}; use the owners from a fresh preview.";
        }
        JsonObject entry = element.getAsJsonObject();
        if (!entry.keySet().equals(Set.of("kind", OWNER)) || !string(entry, "kind")
            || !string(entry, OWNER))
        {
            return "Each transfer requires exactly the string fields kind and owner; use a fresh preview.";
        }
        String kind = entry.get("kind").getAsString();
        if (!Set.of(SUBSYSTEM, "roleRights").contains(kind))
        {
            return "Transfer kind '" + kind + "' is reported only. Select subsystem or roleRights; "
                + "replicate other relations separately in EDT.";
        }
        String key = kind + ":" + MetadataTypeUtils.normalizeFqn(entry.get(OWNER).getAsString())
            .toLowerCase(Locale.ROOT);
        if (!selected.add(key))
        {
            return "Duplicate transfer '" + key + "'. Select each owner once.";
        }
        return null;
    }

    private static boolean string(JsonObject entry, String key)
    {
        JsonElement value = entry.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
            && !value.getAsString().isBlank();
    }

    public static MdObject source(Configuration config, String fqn)
    {
        MdObject object = MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config),
            MetadataTypeUtils.normalizeFqn(fqn), false);
        if (object == null)
        {
            throw new IllegalArgumentException("Object not found: '" + fqn
                + "'. Use get_metadata_objects; the name must be a programmatic identifier, not a synonym.");
        }
        if (!SUPPORTED.contains(object.eClass().getName()))
        {
            throw new IllegalArgumentException("Unsupported source '" + fqn
                + "'. Use " + KIND_LIST + ".");
        }
        checkCloneableSource(object);
        return object;
    }

    private static void checkCloneableSource(MdObject object)
    {
        if (ExtensionServices.isAdopted(object))
        {
            String address = object.eClass().getName() + "." + object.getName();
            throw new Refusal(address + " is adopted from the base configuration (objectBelonging=Adopted); "
                + "only the extension's own objects can be cloned inside it. Clone the object in the base "
                + "configuration project and adopt the clone with adopt_metadata_object, or create a new own "
                + "object in the extension with create_metadata.");
        }
        if (object instanceof CommonModule && ((CommonModule)object).isGlobal())
        {
            throw new Refusal("CommonModule." + object.getName() + " is global (global=true): "
                + "a clone would publish the same exported methods into the global context, which the configuration "
                + "does not allow. Clone a non-global common module instead, or create a new module and copy only "
                + "the needed methods with write_module_source.");
        }
    }

    /** A source this tool never clones; retrying after a resync cannot change the answer. */
    public static class Refusal extends IllegalArgumentException
    {
        private static final long serialVersionUID = 1L;

        public Refusal(String message)
        {
            super(message);
        }

        /** The refusal in a cause chain (BM boundaries wrap exceptions), or null. */
        public static Refusal in(Throwable error)
        {
            java.util.Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Throwable current = error; current != null && seen.add(current); current = current.getCause())
            {
                if (current instanceof Refusal)
                {
                    return (Refusal)current;
                }
            }
            return null;
        }
    }

    /**
     * The Configuration list that owns objects of the source's kind. Matched by name, not by element type:
     * Configuration declares other Role lists (defaultRoles, standaloneConfigurationRestrictionRoles) before roles.
     */
    public static EReference collection(Configuration config, MdObject source)
    {
        String name = MetadataTypeUtils.getConfigReferenceName(source.eClass().getName());
        for (EReference ref : config.eClass().getEAllReferences())
        {
            if (ref.getName().equals(name) && ref.isMany() && !ref.isDerived()
                && ref.getEReferenceType() == source.eClass())
            {
                return ref;
            }
        }
        throw new IllegalArgumentException("The source has no configuration collection. Use a plain configuration project.");
    }

    /** Kind-specific consequences of a native copy the caller must act on; empty when there are none. */
    public static List<String> kindWarningsFor(MdObject source)
    {
        return kindWarningsFor(source, true);
    }

    /**
     * {@link #kindWarningsFor(MdObject)} for a clone that may not meet its source. The consequences of a
     * CommonCommand placed next to its source and of a FunctionalOption sharing its source's storage exist whenever
     * one configuration, extended or not, holds both objects: a clone into the same project, a clone into an
     * extension from its base configuration (the extension inherits every base object, adopted or not), and a
     * clone of an extension's own object into the base configuration or into another extension of it. Reads the
     * source's own features only.
     *
     * @param sourceVisible whether one configuration holds the clone and the source
     */
    public static List<String> kindWarningsFor(MdObject source, boolean sourceVisible)
    {
        return kindWarningsFor(source, sourceVisible, null);
    }

    /**
     * {@link #kindWarningsFor(MdObject, boolean)} with the place of a source that meets its clone without living
     * in the clone's project.
     *
     * @param sourceNote what such a warning adds about where that source is
     *     ({@link MetadataCloneDestination#sourceNote}); {@code null} for a source of the clone's project
     */
    static List<String> kindWarningsFor(MdObject source, boolean sourceVisible, String sourceNote)
    {
        List<String> warnings = new ArrayList<>();
        String coexistence = sourceVisible ? coexistenceWarning(source) : null;
        if (coexistence != null)
        {
            warnings.add(sourceNote == null ? coexistence : coexistence + " " + sourceNote);
        }
        if (source instanceof ScheduledJob && ((ScheduledJob)source).isUse())
        {
            warnings.add("ScheduledJob." + source.getName() + " is enabled (use=true) and the clone keeps "
                + "methodName '" + ((ScheduledJob)source).getMethodName() + "' and use=true: both jobs will run the "
                + "same method. Set use=false on one of them with modify_metadata.");
        }
        if (source instanceof InformationRegister
            && ((InformationRegister)source).getWriteMode() == RegisterWriteMode.RECORDER_SUBORDINATE)
        {
            warnings.add("InformationRegister." + source.getName() + " is subordinate to a recorder "
                + "(writeMode=RecorderSubordinate), but documents' registerRecords stay on the source (see notCopied), "
                + "so the clone has no recorder. Add the clone to a document's registerRecords with modify_metadata, "
                + "or set the clone's writeMode to Independent.");
        }
        return warnings;
    }

    private static String coexistenceWarning(MdObject source)
    {
        if (source instanceof CommonCommand command)
        {
            return commandWarning(command);
        }
        return source instanceof FunctionalOption option ? optionWarning(option) : null;
    }

    private static String commandWarning(CommonCommand command)
    {
        TypeDescription parameterType = command.getCommandParameterType();
        int types = parameterType == null ? 0 : parameterType.getTypes().size();
        if (types == 0)
        {
            return null;
        }
        return "CommonCommand." + command.getName() + " has commandParameterType " + types + " type(s) and group '"
            + groupName(command) + "': the clone appears next to the source, with the same presentation, in the "
            + "forms of those types. Change the clone's synonym or group with modify_metadata.";
    }

    private static String groupName(CommonCommand command)
    {
        EObject group = command.getGroup();
        if (group == null)
        {
            return "(none)";
        }
        if (group.eIsProxy())
        {
            return "(unresolved)";
        }
        if (group instanceof MdObject)
        {
            return "CommandGroup." + ((MdObject)group).getName();
        }
        String name = group instanceof NamedElement ? ((NamedElement)group).getName() : null;
        return name == null || name.isEmpty() ? "(unnamed)" : name;
    }

    private static String optionWarning(FunctionalOption option)
    {
        MdObject location = option.getLocation();
        int content = option.getContent().size();
        if (location == null && content == 0)
        {
            return null;
        }
        String storage;
        if (location == null)
        {
            storage = null;
        }
        else if (location.eIsProxy())
        {
            storage = "the source's storage"; //$NON-NLS-1$
        }
        else
        {
            storage = MetadataNodeResolver.resolvableAddressOf(location);
        }
        StringBuilder kept = new StringBuilder("the clone keeps ");
        if (location != null)
        {
            kept.append("location ").append(storage == null ? "the source's storage" : storage);
        }
        if (content > 0)
        {
            kept.append(location == null ? "" : " and ").append(content).append(" content item(s)");
        }
        return "FunctionalOption." + option.getName() + ": " + kept + ": both options read the same storage, and an "
            + "object listed in several options is available when any of them is on. Point the clone's location to "
            + "its own storage and edit its content with modify_metadata.";
    }

    /**
     * EDT's {@code extension-md-object-prefix} check: an own object of an extension project whose name does not
     * start with the extension's {@code namePrefix} (compared case-sensitively, skipped for an empty prefix).
     * Without {@code newName} EDT's free name keeps the source name's start, so the source name decides.
     *
     * @return the warning, or {@code null} when the clone name carries the prefix
     */
    public static String prefixWarning(Configuration extension, MdObject source, String newName)
    {
        String prefix = extension.getNamePrefix();
        String name = newName == null ? source.getName() : newName;
        // An empty prefix is a prefix of every name: EDT skips it, and so does startsWith.
        if (prefix == null || name.startsWith(prefix))
        {
            return null;
        }
        return (newName == null ? "EDT's automatic clone name starts with the source name '" + name + "', which"
            : "newName '" + name + "'") + " does not start with the extension's namePrefix '" + prefix
            + "'; EDT's check extension-md-object-prefix flags such an own object. Preview again with a newName "
            + "that starts with '" + prefix + "'.";
    }

    public static void checkName(Configuration config, MdObject source, String newName)
    {
        checkName(config, source, newName, null, null, null);
    }

    /**
     * The name EDT gives a clone of {@code source} in the same project when no {@code newName} is passed: the
     * algorithm of {@code AttachingModelObjectCopier.generateMdCopyName} (read from EDT 2026.2 bytecode). The source
     * name is kept when no object of the kind has it, which a same-project clone never sees; otherwise the name
     * without its digit suffix, then that name followed by 1, 2, ... - the first not used by an object of the same
     * kind (case-insensitive).
     */
    public static String generatedName(Configuration config, MdObject source)
    {
        List<? extends MdObject> siblings = MetadataTypeUtils.getObjects(config, source.eClass().getName());
        String name = source.getName();
        if (MetadataTypeUtils.findByName(siblings, name) == null)
        {
            return name;
        }
        String base = StringUtils.trimDigitSuffix(name);
        String candidate = base;
        for (int number = 1; MetadataTypeUtils.findByName(siblings, candidate) != null; number++)
        {
            candidate = base + number;
        }
        return candidate;
    }

    /** The clone's name in the same project: {@code newName}, or the one EDT generates ({@link #generatedName}). */
    public static String effectiveName(Configuration config, MdObject source, String newName)
    {
        return newName != null ? newName : generatedName(config, source);
    }

    /**
     * {@link #checkName(Configuration, MdObject, String)} on the name the clone will really get: an omitted
     * {@code newName} is replaced by EDT's generated one before the name rules apply. In an extension every rule
     * looks at what the extension inherits from its base configuration as well as at its own and adopted objects.
     *
     * @param projectName the project of {@code config}, {@code null} when unknown
     * @param base the base configuration of an extension project, {@code null} otherwise
     * @param baseProjectName the project of {@code base}
     */
    public static void checkName(Configuration config, MdObject source, String newName, String projectName,
        Configuration base, String baseProjectName)
    {
        if (newName != null && MetadataTypeUtils.findObject(config, source.eClass().getName(), newName) != null)
        {
            throw new IllegalArgumentException("newName '" + newName + "' is already taken in "
                + source.eClass().getName() + " (case-insensitive). Choose an unused identifier or omit newName.");
        }
        String name = effectiveName(config, source, newName);
        String clash = baseNameClash(base, source, name, projectName, baseProjectName, newName == null,
            newName == null ? "Pass a newName that is unused there." : "Choose another newName.");
        if (clash == null)
        {
            clash = sessionParameterClash(config, base, source, name, projectName, baseProjectName, newName == null);
        }
        if (clash != null)
        {
            throw new Refusal(clash);
        }
    }

    /**
     * An own object of an extension must not repeat the name of a base configuration object of its kind that the
     * extension has not adopted: the extension inherits every base object. EDT does not apply that rule to a name
     * (EDT 2026.2 bytecode): the copier's name generator compares with the top objects of the kind that its own
     * transaction iterates ({@code AttachingModelObjectCopier.generateMdCopyName}), the name editor with the
     * parent's collection ({@code UniqueNameValidator}), and {@code MdExtensionValidator} checks adopted objects
     * only; none of them is given the base configuration. So neither the generated name nor a typed one is checked
     * against the base unless the tool does it. The one place of that rule for both clone paths; the caller has
     * already found the name free among the extension's own and adopted objects.
     *
     * @param base the extension's base configuration, {@code null} outside an extension
     * @param name the name the clone will get
     * @param projectName the extension project, {@code null} when unknown
     * @param baseProjectName the project of {@code base}, {@code null} when unknown
     * @param generated whether {@code name} is the one EDT picks because the caller passed no newName
     * @param advice what the caller should do about the name
     * @return the refusal text, or {@code null} when the base has no object of that kind and name
     */
    static String baseNameClash(Configuration base, MdObject source, String name, String projectName,
        String baseProjectName, boolean generated, String advice)
    {
        String kind = source.eClass().getName();
        if (base == null || name == null || MetadataTypeUtils.findObject(base, kind, name) == null)
        {
            return null;
        }
        return kind + "." + name + (generated ? ", the name EDT would pick for the clone," : "") + " exists in "
            + (baseProjectName == null ? "the base configuration" : "'" + baseProjectName
                + "', the base configuration") + " of extension" + (projectName == null ? "" : " '" + projectName
                    + "'") + ", and the extension has not adopted it: an own object of the extension must not "
            + "repeat a base name. " + advice + " To extend that base object instead, adopt it with "
            + "adopt_metadata_object.";
    }

    /**
     * EDT reports a FunctionalOption named like a session parameter of its configuration as an error; in an
     * extension the parameter may come from the extension (own or adopted) or from its base configuration, and both
     * are looked at. The one place of that rule (stand experiment X2): drop this method and its callers if EDT turns
     * out not to report it.
     *
     * @param base the extension's base configuration, {@code null} outside an extension
     * @param name the clone's name, {@code null} when it is not known
     * @param projectName the project of {@code config}, {@code null} when unknown
     * @param baseProjectName the project of {@code base}, {@code null} when unknown
     * @param generated whether {@code name} is the one EDT picks because the caller passed no newName
     * @return the refusal text, or {@code null} when the name is fine
     */
    static String sessionParameterClash(Configuration config, Configuration base, MdObject source, String name,
        String projectName, String baseProjectName, boolean generated)
    {
        if (!(source instanceof FunctionalOption) || name == null)
        {
            return null;
        }
        String where;
        if (MetadataTypeUtils.findObject(config, "SessionParameter", name) != null) //$NON-NLS-1$
        {
            where = projectName == null ? "this project" : "project '" + projectName + "'";
        }
        else if (base != null && MetadataTypeUtils.findObject(base, "SessionParameter", name) != null) //$NON-NLS-1$
        {
            where = (baseProjectName == null ? "the base configuration" : "'" + baseProjectName
                + "', the base configuration") + " of the extension" + (projectName == null ? ""
                    : " '" + projectName + "'");
        }
        else
        {
            return null;
        }
        return sessionParameterWarning(name, where, generated);
    }

    private static String sessionParameterWarning(String name, String where, boolean generated)
    {
        return "FunctionalOption." + name + (generated ? ", the name EDT would pick for the clone," : "")
            + " would repeat the name of SessionParameter." + name + " in " + where
            + "; EDT reports an option named like a session parameter as an error. "
            + (generated ? "Pass a newName that is not a session parameter name." : "Choose another newName.");
    }

    /** {@link #capture(Origin, String, List, boolean, boolean)} in a configuration project. */
    public static MetadataClonePlan capture(Origin origin, String newName, List<JsonObject> transfer,
        boolean scanReferences)
    {
        return capture(origin, newName, transfer, scanReferences, false);
    }

    /**
     * Source, disk bytes, destination names and selected owners are hashed in the same read.
     *
     * @param extensionProject whether {@code origin.config()} belongs to an extension project: the clone name is
     *     then checked against the extension's {@code namePrefix}
     */
    public static MetadataClonePlan capture(Origin origin, String newName, List<JsonObject> transfer,
        boolean scanReferences, boolean extensionProject)
    {
        return capture(origin, newName, transfer, scanReferences, extensionProject, null, null);
    }

    /**
     * {@link #capture(Origin, String, List, boolean, boolean)} in an extension project whose base configuration is
     * known, so that the name rules look at the base as well.
     *
     * @param base the base configuration of the extension, {@code null} when it is not read
     * @param baseProjectName the project of {@code base}
     */
    public static MetadataClonePlan capture(Origin origin, String newName, List<JsonObject> transfer,
        boolean scanReferences, boolean extensionProject, Configuration base, String baseProjectName)
    {
        return capture(origin, newName, transfer, scanReferences,
            new Placement(extensionProject, null, base, baseProjectName, Set.of(), PrefixRename.NONE));
    }

    /**
     * A clone into another project: every part of {@code origin} is the SOURCE project's; the destination decides
     * the name, the folder, the prefix warning and the missing references, and its state joins the fingerprint.
     * Incoming relations stay in the source project, so none is transferable.
     */
    public static MetadataClonePlan captureInto(MetadataCloneDestination destination, Origin origin, String newName,
        boolean scanReferences)
    {
        return captureInto(destination, origin, newName, scanReferences, Set.of());
    }

    /**
     * {@link #captureInto(MetadataCloneDestination, Origin, String, boolean)} for a member of a set cloned together:
     * references to the other objects of the set are not missing.
     *
     * @param setTops the top FQNs ({@code Kind.Name}, source names) of every object of the set
     */
    public static MetadataClonePlan captureInto(MetadataCloneDestination destination, Origin origin, String newName,
        boolean scanReferences, Set<String> setTops)
    {
        return captureInto(destination, origin, newName, scanReferences, setTops, PrefixRename.NONE);
    }

    /** The set's prefix policy determines every final member name checked against the destination. */
    public static MetadataClonePlan captureInto(MetadataCloneDestination destination, Origin origin, String newName,
        boolean scanReferences, Set<String> setTops, PrefixRename rename)
    {
        return capture(origin, newName, List.of(), scanReferences,
            new Placement(destination.extension, destination, null, null, setTops, rename));
    }

    private static MetadataClonePlan capture(Origin origin, String newName, List<JsonObject> transfer,
        boolean scanReferences, Placement placement)
    {
        IProject project = origin.project();
        Configuration config = origin.config();
        MdObject source = origin.source();
        IProjectFileSystemSupport fs = origin.fs();
        boolean extensionProject = placement.extensionProject();
        MetadataCloneDestination destination = placement.destination();
        String fqn = source.eClass().getName() + "." + source.getName();
        // Final field names use the destination's compatibility mode even when no prefix matches.
        Configuration targetConfig = destination == null ? config : destination.configuration;
        MetadataCloneNames.check(fqn, source, placement.rename(), targetConfig.getCompatibilityMode());
        List<String> missing = List.of();
        if (destination == null)
        {
            checkName(config, source, newName, project.getName(), placement.base(), placement.baseProjectName());
        }
        else
        {
            missing = checkDestination(destination, source, newName, placement.setTops(), fqn);
        }
        Map<String, EObject> graph = graph(source);
        StringBuilder content = new StringBuilder(fqn).append('\n').append(newName).append('\n');
        // The destination's project kind decides whether the copy keeps extension properties.
        content.append("extensionProject=").append(extensionProject).append('\n');
        appendModel(content, graph);
        // Autosort may move an object a previous call created between the preview and its confirm.
        appendModel(content, Collections.singletonMap("configuration", config), true);
        IFile rootFile = fs.getFile(source);
        requireFile(rootFile, "source metadata");
        if (destination == null)
        {
            checkLocalFolder(rootFile, config, source, newName);
        }
        else
        {
            checkDestinationFolder(rootFile, destination, source, newName);
            destination.appendFingerprint(content, source, missing);
        }
        Map<String, Resource> files = ownedFileHashes(graph, fs, rootFile);
        content.append(files).append('\n');
        List<String> topFqns = collectTopFqns(graph);
        // Keep the fingerprint order stable. Scanned references are reported only, after transfer selection.
        appendSiblings(content, config, source);
        JsonArray relations = transferRelations(config, source);
        if (destination != null)
        {
            // The owners live in the source project; the clone is never written there.
            relations.forEach(relation -> relation.getAsJsonObject().addProperty(TRANSFER_SUPPORT, REPORTED_ONLY));
        }
        content.append(relations.asList().stream().map(String::valueOf).sorted().toList()).append('\n');
        appendRoles(content, config);
        appendTransfers(content, config, relations, transfer);
        ReferenceScanResult scan = scanReferences
            ? scanIncoming(project, origin.model(), source, fqn, graph, rootFile, relations) : null;
        if (!files.equals(ownedFileHashes(graph, fs, rootFile)))
        {
            throw new IllegalArgumentException("Source files changed while previewing '" + fqn
                + "'. Wait for export to finish, then preview again.");
        }
        JsonArray incoming = groupedRelations(relations);
        List<String> warnings = cloneWarnings(project, targetConfig, source, newName, extensionProject, destination);
        // Outside the fingerprint: the user may switch the checks between the preview and the confirm.
        addSkippedChecksWarning(warnings, scan);
        return new MetadataClonePlan(fqn, content.toString(), incoming, scanComplete(scan), new Footprint(files, topFqns,
            rootFile.getParent().getProjectRelativePath().toPortableString(),
            rootFile.getProjectRelativePath().toPortableString(), String.valueOf(source.getUuid()),
            graph.size()), warnings);
    }

    private static List<String> checkDestination(MetadataCloneDestination destination, MdObject source,
        String newName, Set<String> setTops, String fqn)
    {
        destination.checkName(source, newName);
        List<String> missing = destination.missingReferences(source, setTops);
        if (!missing.isEmpty())
        {
            throw destination.missing(fqn, missing);
        }
        return missing;
    }

    private static void checkLocalFolder(IFile rootFile, Configuration config, MdObject source, String newName)
    {
        // Without newName the folder of EDT's generated name is checked: the native copy would stop on it
        // only after it has started writing.
        String name = effectiveName(config, source, newName);
        if (rootFile.getParent().getParent().getFolder(new org.eclipse.core.runtime.Path(name)).exists())
        {
            throw new IllegalArgumentException("Destination folder for "
                + (newName == null ? "EDT's automatic name" : "newName") + " '" + name + "' already exists. "
                + "Inspect its files and choose an unused " + (newName == null ? "newName" : "name")
                + "; clone never overwrites a folder.");
        }
    }

    private static void checkDestinationFolder(IFile rootFile, MetadataCloneDestination destination,
        MdObject source, String newName)
    {
        String folder = rootFile.getParent().getParent().getProjectRelativePath()
            .append(MetadataCloneDestination.effectiveName(source, newName)).toPortableString();
        if (destination.folderExists(folder))
        {
            throw new IllegalArgumentException("Destination folder '" + folder + "' already exists in project '"
                + destination.projectName + "'. Inspect its files and choose an unused newName; clone never "
                + "overwrites a folder.");
        }
    }

    private static void appendSiblings(StringBuilder content, Configuration config, MdObject source)
    {
        appendSiblings(content, "", MetadataTypeUtils.getObjects(config, source.eClass().getName()));
    }

    /** One line per object, in an order the objects' own list does not decide. */
    static void appendSiblings(StringBuilder content, String prefix, Collection<? extends MdObject> siblings)
    {
        siblings.stream().map(sibling -> prefix + sibling.getName() + ':' + sibling.getUuid() + '\n').sorted()
            .forEach(content::append);
    }

    private static void appendRoles(StringBuilder content, Configuration config)
    {
        List<Role> roles = new ArrayList<>(config.getRoles());
        roles.sort(java.util.Comparator.comparing(role -> String.valueOf(role.getName())));
        for (Role role : roles)
        {
            content.append(role.getName()).append(':').append(role.getUuid());
            if (role.getRights() instanceof RoleDescription)
            {
                RoleDescription rights = (RoleDescription)role.getRights();
                content.append(':').append(rights.isSetForNewObjects()).append(':')
                    .append(rights.isSetForAttributesByDefault()).append(':')
                    .append(rights.isIndependentRightsOfChildObjects());
            }
            content.append('\n');
        }
    }

    private static void appendTransfers(StringBuilder content, Configuration config, JsonArray relations,
        List<JsonObject> transfer)
    {
        List<String> selected = new ArrayList<>();
        for (JsonObject entry : transfer)
        {
            String kind = entry.get("kind").getAsString();
            String ownerFqn = MetadataTypeUtils.normalizeFqn(entry.get(OWNER).getAsString());
            JsonObject relation = findRelation(relations, kind, ownerFqn);
            if (relation == null)
            {
                throw new IllegalArgumentException("Transfer '" + kind + "' owner '" + ownerFqn
                    + "' does not reference the source. Use an eligible owner from a fresh preview.");
            }
            MdObject owner = MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config), ownerFqn, false);
            if (!"supported".equals(relation.get(TRANSFER_SUPPORT).getAsString()))
            {
                throw new Refusal("Transfer '" + kind + "' owner '" + relation.get(OWNER).getAsString()
                    + "' is adopted from the base configuration; the clone is never written into an adopted "
                    + "object's content or rights. Leave it out of transfer (it stays in notCopied) and add the "
                    + "clone with modify_metadata if the extension should extend that owner.");
            }
            String refusal = VendorSupportGuard.refusalFor(owner, MetadataScope.ofConfiguration(config),
                ownerFqn, ownerFqn, "modified");
            if (refusal != null)
            {
                throw new IllegalArgumentException(refusal);
            }
            StringBuilder ownerContent = new StringBuilder();
            appendModel(ownerContent, graph(owner));
            selected.add(kind + ":" + relation.get(OWNER).getAsString() + ":" + ownerContent);
        }
        Collections.sort(selected);
        content.append(selected);
    }

    /** A scan of a project whose checks EDT skips is not complete: the BSL index may lack references. */
    static boolean scanComplete(ReferenceScanResult scan)
    {
        return scan != null && scan.complete && !scan.skippedChecks.any();
    }

    static void addSkippedChecksWarning(List<String> warnings, ReferenceScanResult scan)
    {
        if (scan != null && scan.skippedChecks.any())
        {
            warnings.add(scan.skippedChecks.referencesNote());
        }
    }

    private static ReferenceScanResult scanIncoming(IProject project, IBmModel model, MdObject source, String fqn,
        Map<String, EObject> graph, IFile rootFile, JsonArray relations)
    {
        ReferenceScanResult scan = new MetadataReferenceService().collectReferencesForObjectStrict(
            project, model, (IBmObject)source, Integer.MAX_VALUE / 100);
        for (ReferenceInfo ref : scan.refs)
        {
            if (isOwnedReference(ref, fqn, graph,
                rootFile.getFullPath().removeLastSegments(1).toPortableString()))
            {
                continue;
            }
            relations.add(reportedReference(ref));
        }
        return scan;
    }

    private static JsonObject reportedReference(ReferenceInfo ref)
    {
        JsonObject relation = new JsonObject();
        String kind = "metadata";
        if (ref.sourceObject != null)
        {
            String type = ref.sourceObject.bmGetTopObject().eClass().getName();
            kind = Character.toLowerCase(type.charAt(0)) + type.substring(1);
        }
        relation.addProperty("kind", ref.isBslReference ? "code" : kind);
        relation.addProperty(OWNER, ref.sourcePath);
        relation.addProperty("category", ref.category);
        relation.addProperty("feature", ref.feature);
        relation.addProperty("line", ref.line);
        relation.addProperty(TRANSFER_SUPPORT, REPORTED_ONLY);
        return relation;
    }

    private static JsonArray groupedRelations(JsonArray relations)
    {
        List<JsonElement> grouped = new ArrayList<>();
        relations.forEach(grouped::add);
        grouped.sort(java.util.Comparator.comparing(item -> item.getAsJsonObject().get("kind").getAsString()));
        JsonArray incoming = new JsonArray();
        grouped.forEach(incoming::add);
        return incoming;
    }

    private static List<String> cloneWarnings(IProject project, Configuration targetConfig, MdObject source,
        String newName, boolean extensionProject, MetadataCloneDestination destination)
    {
        // The clone meets its source in the same project, and in another project of the same configuration: an
        // extension and its base either way round, or two extensions of one base.
        String sourceNote = destination == null ? null : destination.sourceNote(project.getName());
        List<String> warnings = new ArrayList<>(kindWarningsFor(source, destination == null || sourceNote != null,
            sourceNote));
        String sameName = destination == null ? null
            : destination.sameNameWarning(source, newName, project.getName());
        if (sameName != null)
        {
            warnings.add(sameName);
        }
        String prefix = !extensionProject ? null
            : prefixWarning(targetConfig, source, newName);
        if (prefix != null)
        {
            warnings.add(prefix);
        }
        return warnings;
    }

    private static boolean sourcePath(String path, String folder)
    {
        if (path == null)
        {
            return false;
        }
        String portable = path.replace('\\', '/').toLowerCase(Locale.ROOT);
        String canonical = folder.toLowerCase(Locale.ROOT);
        if (portable.contains(SRC))
        {
            return portable.contains(canonical + "/");
        }
        String sourceRelative = canonical.substring(canonical.indexOf(SRC) + 5);
        return portable.startsWith("src/" + sourceRelative + "/") || portable.startsWith(sourceRelative + "/");
    }

    /** Incoming relations have owners outside the copied graph, including derived field nodes. */
    static boolean isOwnedReference(ReferenceInfo ref, String sourceFqn, Map<String, EObject> graph, String folder)
    {
        Set<EObject> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (EObject owner = ref.sourceObject; owner != null && visited.add(owner); owner = owner.eContainer())
        {
            if (graph.containsValue(owner))
            {
                return true;
            }
            if (owner instanceof IBmObject && ((IBmObject)owner).bmIsTop()
                && !((IBmObject)owner).bmIsTransient()
                && ownedAddress(((IBmObject)owner).bmGetFqn(), sourceFqn))
            {
                return true;
            }
        }
        return ownedSourcePath(ref, folder, sourceFqn);
    }

    private static boolean ownedSourcePath(ReferenceInfo ref, String folder, String sourceFqn)
    {
        if (ref.isBslReference && ref.identityPath != null && ref.identityPath.replace('\\', '/').contains(SRC))
        {
            return sourcePath(ref.identityPath, folder);
        }
        return sourcePath(ref.sourcePath, folder) || sourcePath(ref.identityPath, folder)
            || (!ref.isBslReference && (ownedAddress(ref.sourcePath, sourceFqn)
                || ownedAddress(ref.identityPath, sourceFqn)));
    }

    private static boolean ownedAddress(String display, String sourceFqn)
    {
        if (display == null)
        {
            return false;
        }
        int separator = display.indexOf(" - ");
        int member = display.indexOf(" / ");
        if (member >= 0 && (separator < 0 || member < separator))
        {
            separator = member;
        }
        String owner = MetadataTypeUtils.normalizeFqn(separator < 0 ? display : display.substring(0, separator));
        return owner.equalsIgnoreCase(sourceFqn)
            || owner.regionMatches(true, 0, sourceFqn + ".", 0, sourceFqn.length() + 1);
    }

    /** Stable serialization used by postconditions and revision checks, never EObject.toString(). */
    public static String modelFingerprint(EObject object)
    {
        StringBuilder text = new StringBuilder();
        appendModel(text, graph(object));
        return text.toString();
    }

    /**
     * As {@link #modelFingerprint(EObject)}, but the order of metadata objects in their lists does not count:
     * EDT's autosort may reorder them right after a write commits, and that loses nothing the write put there.
     */
    public static String postconditionFingerprint(EObject object)
    {
        Map<String, EObject> nodes = new LinkedHashMap<>();
        walk(object, "", nodes, Collections.newSetFromMap(new IdentityHashMap<>()), true);
        StringBuilder text = new StringBuilder();
        appendModel(text, new TreeMap<>(nodes), true);
        return text.toString();
    }

    /** Persisted containment plus EDT-annotated external models; never follows ordinary references. */
    public static Map<String, EObject> graph(EObject root)
    {
        Map<String, EObject> nodes = new LinkedHashMap<>();
        walk(root, "", nodes, Collections.newSetFromMap(new IdentityHashMap<>()), false);
        return nodes;
    }

    private static void walk(EObject object, String path, Map<String, EObject> nodes, Set<EObject> seen,
        boolean byName)
    {
        if (object == null || object.eIsProxy() || !seen.add(object))
        {
            return;
        }
        nodes.put(path, object);
        walkContents(object, path, nodes, seen, byName);
        for (EReference ref : object.eClass().getEAllReferences())
        {
            if (external(ref) && !ref.isContainment() && !ref.isDerived() && modeledExternal(object, ref))
            {
                walkExternal(object.eGet(ref), ref, path, nodes, seen, byName);
            }
        }
    }

    /** With {@code byName} a metadata object's path names it instead of its position in the list. */
    private static void walkContents(EObject object, String path, Map<String, EObject> nodes, Set<EObject> seen,
        boolean byName)
    {
        Map<String, Integer> indexes = new java.util.HashMap<>();
        for (EObject child : PersistedContents.of(object))
        {
            EReference feature = child.eContainmentFeature();
            if (feature == null || "producedTypes".equals(feature.getName()) || "extension".equals(feature.getName()))
            {
                continue;
            }
            String key = feature.getName()
                + (byName && feature.isMany() && child instanceof MdObject named ? "/" + named.getName() : "");
            int index = indexes.merge(key, 1, Integer::sum) - 1;
            walk(child, path + "/" + key + (feature.isMany() ? "/" + index : ""), nodes, seen, byName);
        }
    }

    private static void walkExternal(Object value, EReference ref, String path, Map<String, EObject> nodes,
        Set<EObject> seen, boolean byName)
    {
        if (value instanceof Collection<?>)
        {
            int index = 0;
            for (Object child : (Collection<?>)value)
            {
                if (child instanceof EObject)
                {
                    walk((EObject)child, path + "/" + ref.getName() + "/" + index++, nodes, seen, byName);
                }
            }
        }
        else if (value instanceof EObject)
        {
            walk((EObject)value, path + "/" + ref.getName(), nodes, seen, byName);
        }
    }

    public static boolean external(EReference ref)
    {
        return ref.getEAnnotation(EXTERNAL_PROPERTY) != null;
    }

    /** Native paste clones these models; other external properties (including BSL ASTs) are files. */
    private static boolean modeledExternal(EObject owner, EReference ref)
    {
        if (com._1c.g5.v8.dt.md.MdUtil.isSuppressSettingsFeature(ref))
        {
            return false;
        }
        String type = ref.getEReferenceType().getName();
        return Set.of("AbstractForm", "AbstractStyle", "AbstractRoleDescription", "AbstractAdditionalIndexes")
            .contains(type) || (owner instanceof BasicTemplate && "template".equals(ref.getName())
                && ((BasicTemplate)owner).getTemplateType() == TemplateType.HTML_DOCUMENT);
    }

    static void appendModel(StringBuilder text, Map<String, EObject> graph)
    {
        appendModel(text, graph, false);
    }

    /** With {@code anyObjectOrder} the order of metadata objects in their lists does not count. */
    static void appendModel(StringBuilder text, Map<String, EObject> graph, boolean anyObjectOrder)
    {
        for (Map.Entry<String, EObject> entry : graph.entrySet())
        {
            EObject object = entry.getValue();
            text.append(entry.getKey()).append(':').append(object.eClass().getName()).append('{');
            for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures())
            {
                // External proxies exist even without files; owned models and file hashes cover their content.
                if (feature.isDerived() || feature.isTransient()
                    || (feature instanceof EReference && external((EReference)feature)))
                {
                    continue;
                }
                text.append(feature.getName()).append('=');
                Object value = object.eGet(feature, false);
                appendValue(text, anyObjectOrder ? inStableOrder(value) : value);
                text.append(';');
            }
            text.append("}\n");
        }
    }

    /** A list of metadata objects ordered by their addresses; any other value as it is. */
    private static Object inStableOrder(Object value)
    {
        if (!(value instanceof Collection<?> items) || items.isEmpty()
            || !items.stream().allMatch(MdObject.class::isInstance))
        {
            return value;
        }
        List<Object> ordered = new ArrayList<>(items);
        ordered.sort(java.util.Comparator.comparing(item -> String.valueOf(EcoreUtil.getURI((EObject)item))));
        return ordered;
    }

    private static void appendValue(StringBuilder text, Object value)
    {
        if (value instanceof EObject)
        {
            text.append(EcoreUtil.getURI((EObject)value));
        }
        else if (value instanceof Iterable<?>)
        {
            text.append('[');
            for (Object item : (Iterable<?>)value)
            {
                appendValue(text, item);
                text.append(',');
            }
            text.append(']');
        }
        else
        {
            String scalar = String.valueOf(value);
            text.append(scalar.length()).append(':').append(scalar);
        }
    }

    public static List<String> collectTopFqns(Map<String, EObject> graph)
    {
        Set<String> fqns = new LinkedHashSet<>();
        for (EObject object : graph.values())
        {
            if (object instanceof IBmObject && ((IBmObject)object).bmIsTop()
                && !((IBmObject)object).bmIsTransient())
            {
                fqns.add(((IBmObject)object).bmGetFqn());
            }
        }
        return new ArrayList<>(fqns);
    }

    /**
     * Authored object rows only: role default flags do not mean an authored row exists. An owner an extension
     * adopted from its base configuration is reported only: the clone is never written into an adopted object.
     */
    public static JsonArray transferRelations(Configuration config, MdObject source)
    {
        JsonArray result = new JsonArray();
        for (Subsystem root : config.getSubsystems())
        {
            subsystemRelations(root, source, result);
        }
        for (Role role : config.getRoles())
        {
            if (role.getRights() instanceof RoleDescription)
            {
                for (ObjectRights row : ((RoleDescription)role.getRights()).getRights())
                {
                    if (row.getObject() == source)
                    {
                        result.add(relation("roleRights", "Role." + role.getName(), role));
                        break;
                    }
                }
            }
        }
        return result;
    }

    private static void subsystemRelations(Subsystem subsystem, MdObject source, JsonArray result)
    {
        if (subsystem.getContent().contains(source))
        {
            result.add(relation(SUBSYSTEM, SubsystemUtils.lineage(subsystem).chainFqn(), subsystem));
        }
        for (Subsystem child : subsystem.getSubsystems())
        {
            subsystemRelations(child, source, result);
        }
    }

    private static JsonObject relation(String kind, String owner, MdObject ownerObject)
    {
        JsonObject result = new JsonObject();
        result.addProperty("kind", kind);
        result.addProperty(OWNER, owner);
        result.addProperty(TRANSFER_SUPPORT, ExtensionServices.isAdopted(ownerObject) ? REPORTED_ONLY : "supported");
        return result;
    }

    private static JsonObject findRelation(JsonArray relations, String kind, String owner)
    {
        for (JsonElement item : relations)
        {
            JsonObject relation = item.getAsJsonObject();
            if (kind.equals(relation.get("kind").getAsString())
                && owner.equalsIgnoreCase(relation.get(OWNER).getAsString()))
            {
                return relation;
            }
        }
        return null;
    }

    public static List<String> transfer(Configuration config, MdObject source, MdObject clone,
        List<JsonObject> selections, ITopObjectFqnGenerator generator)
    {
        List<String> dirty = new ArrayList<>();
        Map<String, EObject> originals = graph(source);
        Map<String, EObject> copies = graph(clone);
        for (JsonObject selection : selections)
        {
            String ownerFqn = MetadataTypeUtils.normalizeFqn(selection.get(OWNER).getAsString());
            MdObject owner = MetadataNodeResolver.resolveAddress(MetadataScope.ofConfiguration(config), ownerFqn, false);
            if (SUBSYSTEM.equals(selection.get("kind").getAsString()))
            {
                ((Subsystem)owner).getContent().add(clone);
            }
            else
            {
                RoleDescription description = (RoleDescription)((Role)owner).getRights();
                copyRightsRow(description, source, clone, originals, copies);
                dirty.add(generator.generateExternalPropertyFqn(owner,
                    com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.Literals.ROLE__RIGHTS));
            }
            dirty.add(((IBmObject)owner).bmGetTopObject().bmGetFqn());
        }
        return dirty;
    }

    public static void copyRightsRow(RoleDescription role, EObject source, EObject clone,
        Map<String, EObject> originals, Map<String, EObject> copies)
    {
        for (ObjectRights row : new ArrayList<>(role.getRights()))
        {
            if (row.getObject() == source)
            {
                EcoreUtil.Copier copier = rightsCopier(originals, copies);
                ObjectRights copied = (ObjectRights)copier.copy(row);
                copier.copyReferences();
                copied.setObject(clone);
                for (ObjectRight right : copied.getRights())
                {
                    for (Rls rls : right.getRestrictionsByCondition())
                    {
                        retargetFields(rls, source, clone);
                    }
                }
                role.getRights().removeIf(existing -> existing.getObject() == clone);
                role.getRights().add(copied);
                return;
            }
        }
        throw new IllegalArgumentException("The selected role no longer has a source rights row. Run preview again.");
    }

    private static EcoreUtil.Copier rightsCopier(Map<String, EObject> originals, Map<String, EObject> copies)
    {
        Map<EObject, EObject> remapped = new IdentityHashMap<>();
        for (Map.Entry<String, EObject> entry : originals.entrySet())
        {
            EObject counterpart = copies.get(entry.getKey());
            if (counterpart != null)
            {
                remapped.put(entry.getValue(), counterpart);
            }
        }
        return new EcoreUtil.Copier()
        {
            private static final long serialVersionUID = 1L;

            @Override
            public EObject get(Object key)
            {
                EObject mapped = remapped.get(key);
                return mapped == null ? super.get(key) : mapped;
            }
        };
    }

    private static void retargetFields(Rls rls, EObject source, EObject clone)
    {
        if (rls.getFields().isEmpty())
        {
            return;
        }
        List<DbViewFieldDef> fields = new ArrayList<>();
        for (DbViewFieldDef field : rls.getFields())
        {
            org.eclipse.emf.common.util.URI uri = EcoreUtil.getURI(field);
            DbViewFieldDef proxy = (DbViewFieldDef)EcoreUtil.create(field.eClass());
            org.eclipse.emf.common.util.URI replacement = retargetRlsFieldUri(uri,
                ((IBmObject)source).bmGetFqn(), ((IBmObject)clone).bmGetFqn(),
                ((IBmObject)clone).bmGetEngine().getId());
            ((org.eclipse.emf.ecore.InternalEObject)proxy).eSetProxyURI(replacement);
            fields.add(proxy);
        }
        rls.getFields().clear();
        rls.getFields().addAll(fields);
    }

    /** Like native field copying, keep the generated field path and change its owning top FQN. */
    public static org.eclipse.emf.common.util.URI retargetRlsFieldUri(org.eclipse.emf.common.util.URI uri,
        String sourceFqn, String cloneFqn, String namespace)
    {
        if (!BmUriUtil.isBmUri(uri))
        {
            throw new IllegalArgumentException("Cannot map an unresolved RLS field to the clone. "
                + "Open the source rights in EDT and resolve its fields before previewing again.");
        }
        String owner = BmUriUtil.extractTopObjectFqn(uri);
        if (!(sourceFqn.equals(owner) || owner.startsWith(sourceFqn + ".")))
        {
            throw new IllegalArgumentException("An RLS field belongs to '" + owner
                + "', outside the cloned source. Inspect the selected role in EDT before retrying.");
        }
        return BmUriUtil.createContainedBmObjectUri(namespace, cloneFqn + owner.substring(sourceFqn.length()),
            BmUriUtil.extractContainmentPath(uri));
    }

    /** Native-owned resources keyed by model-node/feature address, independent of physical names. */
    public static Map<String, IFile> ownedResources(Map<String, EObject> graph, IProjectFileSystemSupport fs)
    {
        return resourcePaths(graph, fs, true);
    }

    /** Destination paths are planned before commit/export; existence is checked only after the barrier. */
    public static Map<String, IFile> destinationResources(Map<String, EObject> graph, IProjectFileSystemSupport fs)
    {
        return resourcePaths(graph, fs, false);
    }

    private static Map<String, IFile> resourcePaths(Map<String, EObject> graph, IProjectFileSystemSupport fs,
        boolean source)
    {
        Map<String, IFile> result = new LinkedHashMap<>();
        for (Map.Entry<String, EObject> entry : graph.entrySet())
        {
            EObject node = entry.getValue();
            addModelFiles(result, entry.getKey(), node, fs);
            addPictures(result, entry.getKey(), node, fs, source);
            addExternalFiles(result, entry.getKey(), node, fs, source);
        }
        return result;
    }

    private static void addModelFiles(Map<String, IFile> result, String path, EObject node, IProjectFileSystemSupport fs)
    {
        if (path.isEmpty() || (node instanceof IBmObject && ((IBmObject)node).bmIsTop()))
        {
            addFile(result, path + "@model", fs.getFile(node));
        }
        if (node instanceof HelpPage || node instanceof HtmlDocumentPage)
        {
            addFile(result, path + "@file", fs.getFile(node));
        }
    }

    private static void addPictures(Map<String, IFile> result, String path, EObject node,
        IProjectFileSystemSupport fs, boolean source)
    {
        if (path.isEmpty() && node instanceof CommonPicture)
        {
            addPictureContent(result, fs.getFile(node), source);
        }
        if (node instanceof FormPicture && PictureExtension.getType(node) != null)
        {
            addFile(result, path + "@picture", pictureFile(node, fs));
        }
    }

    private static IFile pictureFile(EObject node, IProjectFileSystemSupport fs)
    {
        IFile file = fs.getFile(node);
        if (file == null)
        {
            String fqn = PictureFqnUtil.buildFormPictureBlobFqn((FormPicture)node);
            if (fqn == null)
            {
                throw new IllegalArgumentException("Cannot identify an owned form picture. "
                    + "Open the source form in EDT and repair its picture before cloning.");
            }
            PictureFqnParts parts = PictureFqnUtil.extractFormPictureBlobFqnParts(fqn);
            IFile form = fs.getFile(((IBmObject)node).bmGetTopObject());
            String items = StringUtils.capitalize(FormPackage.Literals.FORM_ITEM_CONTAINER__ITEMS.getName());
            file = form.getProject().getFile(form.getProjectRelativePath().removeLastSegments(1)
                .append(items).append(parts.getItem()).append(parts.getFeature())
                .addFileExtension(PictureExtension.getType(node)));
        }
        return file;
    }

    private static void addExternalFiles(Map<String, IFile> result, String path, EObject node,
        IProjectFileSystemSupport fs, boolean source)
    {
        for (EReference ref : node.eClass().getEAllReferences())
        {
            if (!external(ref) || ref.isDerived()
                || com._1c.g5.v8.dt.md.MdUtil.isSuppressSettingsFeature(ref))
            {
                continue;
            }
            addFile(result, path + "@" + ref.getName(),
                source ? externalFile(node, ref, fs) : fs.getFile(node, ref));
        }
    }

    /** Marker in a resource key of a picture content file: it is exported by EDT, not copied byte for byte. */
    public static final String PICTURE_CONTENT_KEY = "@pictureContent:"; //$NON-NLS-1$

    /**
     * The files that hold a common picture's content next to its {@code .mdo}: {@code Picture.<ext>} for every
     * extension of EDT's {@code PictureManager.PICTURE_EXTENSIONS} (gif, bmp, png, jpg, jpeg, zip, svg). The
     * exporter writes the blob stream under the extension of the blob's type.
     */
    static List<String> pictureContentFiles()
    {
        List<String> names = new ArrayList<>();
        for (String extension : com._1c.g5.v8.dt.md.resource.PictureManager.PICTURE_EXTENSIONS)
        {
            names.add("Picture." + extension); //$NON-NLS-1$
        }
        return names;
    }

    /**
     * A common picture's content lives in a file beside its {@code .mdo} that is not an external property of the
     * model. EDT's copier moves the blob through the model and the export writes the same bytes, so no copy call is
     * made: the source files that exist are inventoried (their bytes are hashed and verified after the export), and
     * every candidate destination path is planned.
     */
    private static void addPictureContent(Map<String, IFile> files, IFile root, boolean source)
    {
        if (root == null || root.getParent() == null)
        {
            return;
        }
        for (String name : pictureContentFiles())
        {
            IFile file = root.getParent().getFile(new org.eclipse.core.runtime.Path(name));
            if (!source || file.exists())
            {
                files.put(PICTURE_CONTENT_KEY + name, file);
            }
        }
    }

    private static IFile externalFile(EObject owner, EReference ref, IProjectFileSystemSupport fs)
    {
        IFile file = fs.getFile(owner, ref);
        if (file != null && file.exists())
        {
            return file;
        }
        Object value = owner.eGet(ref, false);
        if (value instanceof EObject && hasExternalContent((EObject)value))
        {
            requireFile(file, "external property '" + ref.getName() + "'");
        }
        // Native paste copies ordinary external properties only when their source file exists.
        return null;
    }

    private static boolean hasExternalContent(EObject object)
    {
        if (object.eIsProxy())
        {
            return false;
        }
        if (object instanceof com._1c.g5.v8.dt.bsl.model.Module)
        {
            org.eclipse.xtext.nodemodel.INode node = org.eclipse.xtext.nodemodel.util.NodeModelUtils.getNode(object);
            // ModuleType/owner identify an empty module too; only syntax or authored AST children are content.
            return (node != null && !node.getText().isBlank()) || !PersistedContents.of(object).isEmpty();
        }
        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures())
        {
            if (!feature.isDerived() && !feature.isTransient() && object.eIsSet(feature))
            {
                return true;
            }
        }
        return false;
    }

    private static void addFile(Map<String, IFile> files, String key, IFile file)
    {
        if (file != null)
        {
            files.put(key, file);
        }
    }

    private static Map<String, Resource> ownedFileHashes(Map<String, EObject> graph,
        IProjectFileSystemSupport fs, IFile root)
    {
        Map<String, Resource> result = new TreeMap<>();
        for (Map.Entry<String, IFile> entry : ownedResources(graph, fs).entrySet())
        {
            IFile file = entry.getValue();
            if (!root.getParent().getProjectRelativePath().isPrefixOf(file.getProjectRelativePath()))
            {
                throw new IllegalArgumentException("Owned resource '" + file.getProjectRelativePath()
                    + "' is outside the object's folder. Use EDT native paste for this source.");
            }
            requireFile(file, "owned resource");
            String path = file.getProjectRelativePath().makeRelativeTo(root.getParent().getProjectRelativePath())
                .toPortableString();
            MetadataCloneContent content = MetadataCloneContent.classify(path, entry.getKey());
            Resource previous = result.get(path);
            if (previous != null && previous.content() == MetadataCloneContent.BINARY)
            {
                content = MetadataCloneContent.BINARY;
            }
            try (InputStream input = file.getContents(true))
            {
                result.put(path, new Resource(content.hash(input), content));
            }
            catch (Exception e)
            {
                throw new IllegalStateException("Cannot read '" + file.getProjectRelativePath()
                    + "'. Save and refresh the source, then preview again.", e);
            }
        }
        return result;
    }

    public static String bytesHash(byte[] bytes)
    {
        try
        {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (java.security.NoSuchAlgorithmException e)
        {
            throw new IllegalStateException(e);
        }
    }

    private static void requireFile(IFile file, String what)
    {
        if (file == null || !file.exists())
        {
            throw new IllegalArgumentException("Missing " + what + " file '" + file
                + "'. Save/export and refresh the source before previewing again.");
        }
    }

    /**
     * Explicit textual occurrences only; dynamic names are outside this report's scope. A common module is
     * also called by its bare name ({@code Name.Method(}); that form counts only when the name is not part of a
     * longer identifier and not a member of another expression ({@code Object.Name.Method(}), however much
     * whitespace or how many line breaks separate the qualifying dot from the name.
     */
    public static JsonArray textReferences(String path, String text, String sourceFqn)
    {
        String[] parts = sourceFqn.split("\\.", 2);
        Set<String> aliases = MetadataTypeUtils.typeAliases(parts[0]);
        List<String> tokens = new ArrayList<>();
        for (String alias : aliases)
        {
            tokens.add(Pattern.quote(alias));
        }
        String name = Pattern.quote(parts[1]);
        Pattern reference = Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])(?:" + String.join("|", tokens)
            + ")\\s*\\.\\s*" + name + "(?![\\p{L}\\p{N}_])");
        Pattern call = "CommonModule".equals(parts[0])
            ? Pattern.compile("(?iu)(?<![\\p{L}\\p{N}_])" + name + "\\s*\\.\\s*[\\p{L}_][\\p{L}\\p{N}_]*\\s*\\(")
            : null;
        JsonArray result = new JsonArray();
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++)
        {
            boolean hit = reference.matcher(lines[i]).find();
            if (!hit && call != null)
            {
                java.util.regex.Matcher matcher = call.matcher(lines[i]);
                while (!hit && matcher.find())
                {
                    hit = !qualified(lines, i, matcher.start());
                }
            }
            if (hit)
            {
                JsonObject found = new JsonObject();
                found.addProperty("file", path);
                found.addProperty("line", i + 1);
                result.add(found);
            }
        }
        return result;
    }

    /**
     * Whether the first code character before {@code column}, across earlier lines too, is a dot. On earlier
     * lines a {@code //} comment is skipped, so a comment ending with a full stop does not qualify the next
     * line's call. Best effort, not a lexer: see {@link #codeBeforeComment(String)}.
     */
    private static boolean qualified(String[] lines, int line, int column)
    {
        for (int i = line; i >= 0; i--)
        {
            String code = i == line ? lines[i].substring(0, column) : codeBeforeComment(lines[i]);
            for (int j = code.length() - 1; j >= 0; j--)
            {
                char c = code.charAt(j);
                if (!Character.isWhitespace(c))
                {
                    return c == '.';
                }
            }
        }
        return false;
    }

    /**
     * The part of one BSL line before its {@code //} comment. A {@code //} inside a {@code "..."} literal is not a
     * comment ({@code ""} escapes toggle twice); a line starting with {@code |} continues a multi-line literal.
     * Strings are judged per line only, so an unusual layout can still be misread.
     */
    static String codeBeforeComment(String line)
    {
        boolean inString = line.stripLeading().startsWith("|");
        for (int i = 0; i + 1 < line.length(); i++)
        {
            char c = line.charAt(i);
            if (c == '"')
            {
                inString = !inString;
            }
            else if (!inString && c == '/' && line.charAt(i + 1) == '/')
            {
                return line.substring(0, i);
            }
        }
        return line;
    }
}
