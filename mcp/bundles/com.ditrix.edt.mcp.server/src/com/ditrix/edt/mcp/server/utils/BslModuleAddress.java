/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.bsl.model.BslPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/**
 * The address of a BSL module: the FQN of the metadata object that owns it plus the module {@link Kind}.
 * The one owner of the kind tokens, the kind-to-file-name mapping, the kinds an owner has (read off its
 * {@link EClass}), the path-to-address reading and the resolution against the model.
 *
 * <p>Owners: {@code Configuration}, a top object ({@code Catalog.Products}), a form ({@code ...Form.F},
 * {@code CommonForm.F}), a command ({@code ...Command.C}, {@code CommonCommand.C}), a recalculation and the
 * tables, cubes and dimension tables of an external data source, in a configuration, an extension or an
 * external-objects project. Type, kind and module tokens are bilingual on input; Names are programmatic
 * Names; every answer is canonical English.</p>
 */
public final class BslModuleAddress
{
    /** The module file extension EDT writes. */
    public static final String BSL_EXTENSION = ".bsl"; //$NON-NLS-1$

    private static final String CONFIGURATION_DIRECTORY = "Configuration"; //$NON-NLS-1$
    private static final String FORM = "Form"; //$NON-NLS-1$
    private static final String FORMS_FEATURE = "forms"; //$NON-NLS-1$
    private static final String BASE_FORM_FOLDER = "BaseForm"; //$NON-NLS-1$
    private static final String EXAMPLES = "e.g. 'CommonModule.Calc', 'Catalog.Products', " //$NON-NLS-1$
        + "'Catalog.Products.Form.ItemForm', 'Catalog.Products.Command.Fill' or 'Configuration'"; //$NON-NLS-1$

    private static final String RU_MODULE = "\u041c\u043e\u0434\u0443\u043b\u044c"; //$NON-NLS-1$
    private static final String RU_MANAGER = "\u041c\u0435\u043d\u0435\u0434\u0436\u0435\u0440\u0430"; //$NON-NLS-1$
    private static final String RU_APPLICATION = "\u041f\u0440\u0438\u043b\u043e\u0436\u0435\u043d\u0438\u044f"; //$NON-NLS-1$

    /** The module kinds: the file stem is the English token, the owner's feature its lowerCamel spelling. */
    public enum Kind
    {
        MODULE("Module", RU_MODULE), //$NON-NLS-1$
        OBJECT_MODULE("ObjectModule", RU_MODULE + "\u041e\u0431\u044a\u0435\u043a\u0442\u0430"), //$NON-NLS-1$ //$NON-NLS-2$
        MANAGER_MODULE("ManagerModule", RU_MODULE + RU_MANAGER), //$NON-NLS-1$
        RECORD_SET_MODULE("RecordSetModule", //$NON-NLS-1$
            RU_MODULE + "\u041d\u0430\u0431\u043e\u0440\u0430\u0417\u0430\u043f\u0438\u0441\u0435\u0439"), //$NON-NLS-1$
        VALUE_MANAGER_MODULE("ValueManagerModule", //$NON-NLS-1$
            RU_MODULE + RU_MANAGER + "\u0417\u043d\u0430\u0447\u0435\u043d\u0438\u044f"), //$NON-NLS-1$
        COMMAND_MODULE("CommandModule", RU_MODULE + "\u041a\u043e\u043c\u0430\u043d\u0434\u044b"), //$NON-NLS-1$ //$NON-NLS-2$
        MANAGED_APPLICATION_MODULE("ManagedApplicationModule", //$NON-NLS-1$
            RU_MODULE + "\u0423\u043f\u0440\u0430\u0432\u043b\u044f\u0435\u043c\u043e\u0433\u043e" + RU_APPLICATION), //$NON-NLS-1$
        ORDINARY_APPLICATION_MODULE("OrdinaryApplicationModule", //$NON-NLS-1$
            RU_MODULE + "\u041e\u0431\u044b\u0447\u043d\u043e\u0433\u043e" + RU_APPLICATION), //$NON-NLS-1$
        SESSION_MODULE("SessionModule", RU_MODULE + "\u0421\u0435\u0430\u043d\u0441\u0430"), //$NON-NLS-1$ //$NON-NLS-2$
        EXTERNAL_CONNECTION_MODULE("ExternalConnectionModule", //$NON-NLS-1$
            RU_MODULE + "\u0412\u043d\u0435\u0448\u043d\u0435\u0433\u043e\u0421\u043e\u0435\u0434\u0438\u043d\u0435\u043d\u0438\u044f"); //$NON-NLS-1$

        private final String token;
        private final String russianToken;

        Kind(String token, String russianToken)
        {
            this.token = token;
            this.russianToken = russianToken;
        }

        /** @return the canonical English token, also the file stem, e.g. {@code ObjectModule} */
        public String token()
        {
            return token;
        }

        /** @return the Russian token */
        public String russianToken()
        {
            return russianToken;
        }

        /** @return the module file name, e.g. {@code ObjectModule.bsl} */
        public String fileName()
        {
            return token + BSL_EXTENSION;
        }

        /** @return the owner's EMF feature name, e.g. {@code objectModule} */
        public String featureName()
        {
            return Character.toLowerCase(token.charAt(0)) + token.substring(1);
        }

        /**
         * The kind a token names, English or Russian, ignoring case.
         *
         * @param token the token, may be {@code null}
         * @return the kind, or {@code null} for an unknown token
         */
        public static Kind ofToken(String token)
        {
            if (token == null)
            {
                return null;
            }
            String t = token.trim();
            for (Kind kind : values())
            {
                if (kind.token.equalsIgnoreCase(t) || kind.russianToken.equalsIgnoreCase(t))
                {
                    return kind;
                }
            }
            return null;
        }

        /**
         * The kind a file stem or a feature name stands for, ignoring case as EDT does. English only: EDT
         * names module files in English whatever the script variant.
         *
         * @param stem the file name without {@code .bsl}, or a feature name; may be {@code null}
         * @return the kind, or {@code null}
         */
        public static Kind ofStem(String stem)
        {
            if (stem == null)
            {
                return null;
            }
            for (Kind kind : values())
            {
                if (kind.token.equalsIgnoreCase(stem))
                {
                    return kind;
                }
            }
            return null;
        }
    }

    /** The argument names a refusal tells the caller to pass: the module's own, or a copy source's. */
    public record Arguments(String fqn, String moduleType)
    {
        /** {@code fqn} + {@code moduleType}. */
        public static final Arguments MODULE = new Arguments("fqn", "moduleType"); //$NON-NLS-1$ //$NON-NLS-2$

        /** {@code fromFqn} + {@code fromModuleType}. */
        public static final Arguments COPY_SOURCE = new Arguments("fromFqn", "fromModuleType"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static final Map<EClass, List<Kind>> KINDS_BY_CLASS = new ConcurrentHashMap<>();

    private final List<String> segments;
    private final Kind kind;

    private BslModuleAddress(List<String> segments, Kind kind)
    {
        this.segments = Collections.unmodifiableList(new ArrayList<>(segments));
        this.kind = kind;
    }

    /** @return the owner's canonical English FQN, e.g. {@code Catalog.Products.Form.ItemForm} */
    public String fqn()
    {
        return String.join(".", segments); //$NON-NLS-1$
    }

    /** @return the module kind */
    public Kind kind()
    {
        return kind;
    }

    /** @return the owner's FQN segments: {@code Type, Name[, Kind, Name]...}, or {@code [Configuration]} */
    public List<String> ownerSegments()
    {
        return segments;
    }

    /** @return whether the owner is the configuration root */
    public boolean isConfiguration()
    {
        return segments.size() == 1;
    }

    /** @return whether the owner is a form: an object's form or a common form */
    public boolean isFormModule()
    {
        return nestedKind() == null ? MdClassPackage.Literals.COMMON_FORM.getName().equals(segments.get(0))
            : FORM.equals(nestedKind());
    }

    /** @return the last nested kind token ({@code Form}, {@code Command}...), or {@code null} for a top owner */
    public String nestedKind()
    {
        return segments.size() >= 4 ? segments.get(segments.size() - 2) : null;
    }

    /** @return the module file path relative to the {@code src} folder, or {@code null} when the owner names no folder */
    public String sourcePath()
    {
        return isConfiguration() ? CONFIGURATION_DIRECTORY + '/' + kind.fileName()
            : inFolder(MetadataPathResolver.objectFolder(segments), kind);
    }

    /** @return the module file path relative to the project */
    public String projectPath()
    {
        return BslModuleUtils.SOURCE_FOLDER + '/' + sourcePath();
    }

    /** @return the canonical pair as one label, e.g. {@code Catalog.Products ObjectModule} */
    public String describe()
    {
        return fqn() + ' ' + kind.token();
    }

    @Override
    public String toString()
    {
        return describe();
    }

    @Override
    public boolean equals(Object other)
    {
        return other instanceof BslModuleAddress that && segments.equals(that.segments) && kind == that.kind;
    }

    @Override
    public int hashCode()
    {
        return segments.hashCode() * 31 + kind.hashCode();
    }

    // ==================== file names ====================

    /**
     * The {@code src}-relative module file of an owner given by its segments, Names taken as given and not
     * checked: the owner's folder ({@link MetadataPathResolver#objectFolder}) and the kind's file name.
     *
     * @param ownerSegments {@code Type, Name[, Kind, Name]...}; type and kind tokens in either language
     * @param kind the module kind
     * @return the path, or {@code null} when the segments name no folder
     */
    public static String sourcePathOf(List<String> ownerSegments, Kind kind)
    {
        return kind == null ? null : inFolder(MetadataPathResolver.objectFolder(ownerSegments), kind);
    }

    /** @return the kind's file in {@code folder}, or {@code null} when there is no folder */
    private static String inFolder(String folder, Kind kind)
    {
        return folder == null ? null : folder + '/' + kind.fileName();
    }

    // ==================== kinds from the model ====================

    /**
     * The module kinds an owner class has, read off its features in {@link Kind} order. A form holds its
     * module on its content ({@code AbstractForm}), so a form class answers the content's kinds.
     *
     * @param ownerClass the owner's class, may be {@code null}
     * @return the kinds, empty when the class has none
     */
    public static List<Kind> kindsOf(EClass ownerClass)
    {
        if (ownerClass == null)
        {
            return List.of();
        }
        return KINDS_BY_CLASS.computeIfAbsent(ownerClass, BslModuleAddress::readKinds);
    }

    private static List<Kind> readKinds(EClass ownerClass)
    {
        EClass holder = MdClassPackage.Literals.BASIC_FORM.isSuperTypeOf(ownerClass)
            ? MdClassPackage.Literals.ABSTRACT_FORM : ownerClass;
        Set<Kind> kinds = EnumSet.noneOf(Kind.class);
        for (EStructuralFeature feature : holder.getEAllStructuralFeatures())
        {
            Kind kind = isModuleReference(feature) ? Kind.ofStem(feature.getName()) : null;
            if (kind != null)
            {
                kinds.add(kind);
            }
        }
        return List.copyOf(kinds);
    }

    /**
     * The owner's OWN feature for a module kind - a form has none ({@code BasicForm} holds a form, the module
     * is on its content).
     *
     * @param ownerClass the owner's class, may be {@code null}
     * @param kind the kind, may be {@code null}
     * @return the module reference, or {@code null}
     */
    public static EStructuralFeature ownFeature(EClass ownerClass, Kind kind)
    {
        if (ownerClass == null || kind == null)
        {
            return null;
        }
        EStructuralFeature feature = ownerClass.getEStructuralFeature(kind.featureName());
        return isModuleReference(feature) ? feature : null;
    }

    /**
     * Whether a feature is a reference to a BSL module.
     *
     * @param feature the feature, may be {@code null}
     * @return whether it references a {@code Module}
     */
    public static boolean isModuleReference(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference reference))
        {
            return false;
        }
        EClass type = reference.getEReferenceType();
        return type != null && BslPackage.Literals.MODULE.isSuperTypeOf(type);
    }

    /**
     * The class an owner of these canonical segments has, read from the static metamodel (no project model):
     * the type's class, then the class each {@code .Kind.} collection holds.
     *
     * @param segments canonical segments: English type and kind tokens, or {@code [Configuration]}
     * @return the class, or {@code null} when a token names no class or collection
     */
    public static EClass ownerClass(List<String> segments)
    {
        if (segments == null || segments.isEmpty())
        {
            return null;
        }
        if (segments.size() == 1)
        {
            return ConfigurationRoot.FQN.equals(segments.get(0)) ? MdClassPackage.Literals.CONFIGURATION : null;
        }
        EClassifier top = MdClassPackage.eINSTANCE.getEClassifier(segments.get(0));
        EClass current = top instanceof EClass topClass ? topClass : null;
        for (int i = 2; current != null && i + 1 < segments.size(); i += 2)
        {
            EReference collection = FORM.equals(segments.get(i))
                ? formsOf(current) : MetadataNodeResolver.childFeature(current, segments.get(i));
            current = collection == null ? null : collection.getEReferenceType();
        }
        return current;
    }

    private static EReference formsOf(EClass ownerClass)
    {
        return ownerClass.getEStructuralFeature(FORMS_FEATURE) instanceof EReference forms ? forms : null;
    }

    // ==================== input: fqn + moduleType ====================

    /**
     * Parses and validates an address without the project model: the owner's shape and class, and the kind -
     * which may be omitted when the owner has exactly one.
     *
     * @param fqn the owner's FQN, type and kind tokens in either language
     * @param moduleType the module kind token in either language, or {@code null} / blank
     * @return the canonical address
     * @throws IllegalArgumentException an actionable refusal ({@link Refusals#argument})
     */
    public static BslModuleAddress parse(String fqn, String moduleType)
    {
        return parse(fqn, moduleType, Arguments.MODULE);
    }

    /**
     * {@link #parse(String, String)} whose refusals name the given arguments.
     *
     * @param fqn the owner's FQN
     * @param moduleType the module kind token, or {@code null} / blank
     * @param names the argument names the refusals name
     * @return the canonical address
     * @throws IllegalArgumentException an actionable refusal ({@link Refusals#argument})
     */
    public static BslModuleAddress parse(String fqn, String moduleType, Arguments names)
    {
        List<String> segments = canonicalSegments(fqn, names);
        return new BslModuleAddress(segments, pickKind(String.join(".", segments), //$NON-NLS-1$
            kindsOf(ownerClass(segments)), moduleType, names));
    }

    /**
     * Resolves an address against a project's model: the owner must exist (by its programmatic Name, in this
     * project's own scope); the module file may be missing. Call inside a read transaction.
     *
     * @param scope the project's metadata root
     * @param fqn the owner's FQN, type and kind tokens in either language
     * @param moduleType the module kind token in either language, or {@code null} / blank
     * @return the address with the Names as the model spells them
     * @throws IllegalArgumentException an actionable refusal ({@link Refusals#argument}), also
     *     {@link MetadataNodeResolver.AmbiguousAddressException} when a Name matches several objects
     */
    public static BslModuleAddress resolve(MetadataScope scope, String fqn, String moduleType)
    {
        return resolve(scope, fqn, moduleType, Arguments.MODULE);
    }

    /**
     * {@link #resolve(MetadataScope, String, String)} whose refusals name the given arguments.
     *
     * @param scope the project's metadata root
     * @param fqn the owner's FQN
     * @param moduleType the module kind token, or {@code null} / blank
     * @param names the argument names the refusals name
     * @return the address with the Names as the model spells them
     * @throws IllegalArgumentException an actionable refusal
     */
    public static BslModuleAddress resolve(MetadataScope scope, String fqn, String moduleType, Arguments names)
    {
        List<String> segments = canonicalSegments(fqn, names);
        String requested = String.join(".", segments); //$NON-NLS-1$
        if (kindsOf(ownerClass(segments)).isEmpty())
        {
            throw Refusals.argument(noModulesMessage(requested));
        }
        EClass ownerClass;
        List<String> canonical;
        if (segments.size() == 1)
        {
            ConfigurationRoot.Resolution root = ConfigurationRoot.resolve(scope, fqn.trim());
            if (root == null || root.error != null)
            {
                throw Refusals.argument(root == null ? noModulesMessage(requested) : root.error);
            }
            ownerClass = root.node.object.eClass();
            canonical = segments;
        }
        else
        {
            MdObject owner = MetadataNodeResolver.resolveUniqueAddress(scope, requested, false);
            if (owner == null)
            {
                throw Refusals.argument("No metadata object '" + requested + "' in this project" //$NON-NLS-1$ //$NON-NLS-2$
                    + (scope == null ? "" : scope.addressingHint(requested)) //$NON-NLS-1$
                    + ". Names are programmatic Names, not synonyms; get_metadata_objects lists the objects."); //$NON-NLS-1$
            }
            ownerClass = owner.eClass();
            canonical = List.of(MetadataNodeResolver.addressOf(owner).split("\\.")); //$NON-NLS-1$
        }
        return new BslModuleAddress(canonical, pickKind(String.join(".", canonical), kindsOf(ownerClass), //$NON-NLS-1$
            moduleType, names));
    }

    /** The canonical segments of a requested owner FQN, or a refusal naming what is wrong with it. */
    private static List<String> canonicalSegments(String fqn, Arguments names)
    {
        if (fqn == null || fqn.isBlank())
        {
            throw Refusals.argument(names.fqn() + " is required: the metadata object that owns the module, " //$NON-NLS-1$
                + EXAMPLES + '.');
        }
        String trimmed = fqn.trim();
        if (ConfigurationRoot.isAddress(trimmed))
        {
            return List.of(ConfigurationRoot.FQN);
        }
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(trimmed);
        if (unknownType != null)
        {
            throw Refusals.argument(unknownType + '.');
        }
        String[] parts = trimmed.split("\\.", -1); //$NON-NLS-1$
        for (String part : parts)
        {
            if (!isName(part))
            {
                throw Refusals.argument(malformedMessage(trimmed));
            }
        }
        if (parts.length % 2 != 0 || parts.length < 2)
        {
            Kind trailing = Kind.ofToken(parts[parts.length - 1]);
            if (trailing != null && parts.length > 2)
            {
                throw Refusals.argument(trailingKindMessage(trimmed, trailing, names));
            }
            throw Refusals.argument(malformedMessage(trimmed));
        }
        String type = MetadataTypeUtils.toEnglishSingular(parts[0]);
        if (type == null)
        {
            throw Refusals.argument(malformedMessage(trimmed));
        }
        List<String> segments = new ArrayList<>(parts.length);
        segments.add(type);
        segments.add(parts[1]);
        addNestedSegments(parts, trimmed, segments);
        return segments;
    }

    /** Appends the canonical Kind.Name pairs after Type.Name, or refuses an unknown kind. */
    private static void addNestedSegments(String[] parts, String trimmed, List<String> segments)
    {
        for (int i = 2; i + 1 < parts.length; i += 2)
        {
            MetadataTypeUtils.NestedKindInfo nested = MetadataTypeUtils.resolveNestedKind(parts[i]);
            if (nested == null)
            {
                throw Refusals.argument("Unknown kind '" + parts[i] + "' in '" + trimmed + "'. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "A module owner is " + EXAMPLES + '.'); //$NON-NLS-1$
            }
            segments.add(nested.getEnglish());
            segments.add(parts[i + 1]);
        }
    }

    /** A Name as an address carries it: no separator, no dot, no surrounding blanks. */
    private static boolean isName(String part)
    {
        return PathSpelling.isNameSegment(part) && part.equals(part.trim()) && part.indexOf('.') < 0;
    }

    /** An FQN with a kind appended: name the owner and the kinds it really has. */
    private static String trailingKindMessage(String fqn, Kind trailing, Arguments names)
    {
        String owner = fqn.substring(0, fqn.lastIndexOf('.'));
        List<Kind> kinds = kindsOf(ownerClass(canonicalSegments(owner, names)));
        if (kinds.isEmpty())
        {
            return malformedMessage(fqn);
        }
        String head = "'" + fqn + "' ends with a module kind. The kind is a separate value: pass " + names.fqn() //$NON-NLS-1$ //$NON-NLS-2$
            + " '" + owner; //$NON-NLS-1$
        return kinds.contains(trailing) ? head + "' and " + names.moduleType() + " '" + trailing.token() + "'." //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            : head + "' and its " + names.moduleType() + ": " + tokens(kinds) + '.'; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String malformedMessage(String fqn)
    {
        return "'" + PathSpelling.display(fqn) + "' is not a metadata object address. Pass the object that owns " //$NON-NLS-1$ //$NON-NLS-2$
            + "the module as Type.Name, optionally followed by .Kind.Name pairs, " + EXAMPLES //$NON-NLS-1$
            + "; Names are programmatic Names."; //$NON-NLS-1$
    }

    private static String noModulesMessage(String fqn)
    {
        return "'" + fqn + "' has no BSL modules. Address the object that owns the module, " + EXAMPLES + '.'; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The requested kind, or the owner's only one when none was named; a refusal lists the owner's kinds. */
    private static Kind pickKind(String fqn, List<Kind> kinds, String moduleType, Arguments names)
    {
        if (kinds.isEmpty())
        {
            throw Refusals.argument(noModulesMessage(fqn));
        }
        if (moduleType == null || moduleType.isBlank())
        {
            if (kinds.size() == 1)
            {
                return kinds.get(0);
            }
            throw Refusals.argument("'" + fqn + "' has several modules: " + tokens(kinds) //$NON-NLS-1$ //$NON-NLS-2$
                + ". Pass " + names.moduleType() + '.'); //$NON-NLS-1$
        }
        Kind kind = Kind.ofToken(moduleType);
        if (kind == null)
        {
            throw Refusals.argument("Unknown " + names.moduleType() + " '" + PathSpelling.display(moduleType.trim()) //$NON-NLS-1$ //$NON-NLS-2$
                + "'. '" //$NON-NLS-1$
                + fqn + "' has: " + tokens(kinds) + '.'); //$NON-NLS-1$
        }
        if (!kinds.contains(kind))
        {
            throw Refusals.argument("'" + fqn + "' has no " + kind.token() + "; its modules: " + tokens(kinds) + '.'); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return kind;
    }

    private static String tokens(List<Kind> kinds)
    {
        List<String> tokens = new ArrayList<>(kinds.size());
        for (Kind kind : kinds)
        {
            tokens.add(kind.token());
        }
        return String.join(", ", tokens); //$NON-NLS-1$
    }

    // ==================== path to address ====================

    /**
     * Reads a module file path as an address, by its spelling alone - no project model, for search hits and
     * markers at scale. The layout is EDT's: {@code Configuration/<Kind>.bsl},
     * {@code <TypeDir>/<Name>[/<Kind>s/<Name>]/<Kind>.bsl}. The file stem is matched ignoring case, as EDT
     * does; folders and the extension exactly.
     *
     * @param path the path relative to the project ({@code src/...}) or to {@code src}; either separator
     * @return the address, or {@code null} for a file that is not a module of its owner's kinds or lies
     *     outside the metadata tree; an address returned is one {@link #parse} accepts
     */
    public static BslModuleAddress ofPath(String path)
    {
        String[] parts = treeParts(path);
        if (parts.length == 0)
        {
            return null;
        }
        String file = parts[parts.length - 1];
        Kind kind = file.endsWith(BSL_EXTENSION)
            ? Kind.ofStem(file.substring(0, file.length() - BSL_EXTENSION.length())) : null;
        List<String> segments = kind == null ? List.of() : ownerOfFolder(parts, 0);
        return !segments.isEmpty() && kindsOf(ownerClass(segments)).contains(kind)
            ? new BslModuleAddress(segments, kind) : null;
    }

    /**
     * The FQN of the metadata object a file of the tree belongs to, read off its folders by the layout {@link #ofPath}
     * reads: {@code Configuration/<file>} names {@code Configuration}, {@code <TypeDir>/<Name>[/<Kind>s/<Name>]/<file>}
     * names {@code Type.Name[.Kind.Name]} - a nested owner too, such as an external data source table's form.
     *
     * @param path the path relative to the project ({@code src/...}) or to {@code src}; either separator
     * @return the owner FQN, or {@code null} when the folders are not that layout
     */
    public static String ownerFqnOfFile(String path)
    {
        String[] parts = treeParts(path);
        List<String> segments = parts.length == 0 ? List.of() : ownerOfFolder(parts, 0);
        return segments.isEmpty() ? null : String.join(".", segments); //$NON-NLS-1$
    }

    /** The segments below {@code src}: at least a folder and a file, none empty; empty otherwise. */
    private static String[] treeParts(String path)
    {
        if (path == null)
        {
            return new String[0];
        }
        String[] parts = path.replace('\\', '/').split("/", -1); //$NON-NLS-1$
        int start = parts.length > 0 && BslModuleUtils.SOURCE_FOLDER.equals(parts[0]) ? 1 : 0;
        if (parts.length - start < 2)
        {
            return new String[0];
        }
        for (int i = start; i < parts.length; i++)
        {
            if (parts[i].isEmpty())
            {
                return new String[0];
            }
        }
        return Arrays.copyOfRange(parts, start, parts.length);
    }

    /**
     * Whether a path is the module of an adopted form's base form, {@code <form folder>/BaseForm/Module.bsl}:
     * a form module EDT keeps in an extension that no {@code fqn} + {@code moduleType} pair addresses.
     *
     * @param path the path relative to the project or to {@code src}; either separator
     * @return whether it is a base form's module
     */
    public static boolean isBaseFormModule(String path)
    {
        if (path == null)
        {
            return false;
        }
        String normal = path.replace('\\', '/');
        int file = normal.lastIndexOf('/');
        int folder = file <= 0 ? -1 : normal.lastIndexOf('/', file - 1);
        if (folder < 0 || !BASE_FORM_FOLDER.equals(normal.substring(folder + 1, file)))
        {
            return false;
        }
        BslModuleAddress form = ofPath(normal.substring(0, folder) + normal.substring(file));
        return form != null && form.isFormModule();
    }

    /** The owner segments of the folders above a module file, or empty for no metadata folder. */
    private static List<String> ownerOfFolder(String[] parts, int start)
    {
        int count = parts.length - start;
        if (count == 2)
        {
            return CONFIGURATION_DIRECTORY.equals(parts[start]) ? List.of(ConfigurationRoot.FQN) : List.of();
        }
        String type = count % 2 == 1 ? MetadataTypeUtils.getTypeByDirectoryName(parts[start]) : null;
        if (type == null || !isName(parts[start + 1]))
        {
            return List.of();
        }
        List<String> segments = new ArrayList<>(count - 1);
        segments.add(type);
        segments.add(parts[start + 1]);
        for (int i = start + 2; i + 1 < parts.length - 1; i += 2)
        {
            MetadataTypeUtils.NestedKindInfo nested = MetadataTypeUtils.resolveNestedKind(parts[i]);
            if (nested == null || !parts[i].equals(nested.getEnglish() + 's') || !isName(parts[i + 1]))
            {
                return List.of();
            }
            segments.add(nested.getEnglish());
            segments.add(parts[i + 1]);
        }
        return segments;
    }
}
