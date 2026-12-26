/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Locale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;

/**
 * Resolves a 1C "full name" FQN to a metadata node anywhere in the mdclass tree,
 * for the unified metadata-CRUD tools (create / modify / delete / get_properties).
 *
 * <p>A full name addresses a node by its metadata path (containments and the registered EDS
 * Table/Cube reference collections), where each level adds a
 * {@code .KindToken.Name} pair: {@code Catalog.Products} (a top object),
 * {@code Catalog.Products.Attribute.Weight} (an attribute),
 * {@code Catalog.Products.TabularSection.Goods.Attribute.Price} (a tabular-section
 * attribute), {@code InformationRegister.Prices.Dimension.Product} / {@code .Resource.Price},
 * {@code Enum.Colors.EnumValue.Red}. The leading TYPE token and every child KIND token may
 * be English or Russian (Russian type and kind tokens are accepted too).
 * The Name parts are the programmatic Names, never the synonym.</p>
 *
 * <p>This generalizes the per-tool FQN navigation that previously lived (duplicated) in the
 * delete / rename tools: instead of a reflective {@code getAttributes()} call it resolves the
 * EMF containment {@link EReference} by the kind token, so the same map serves both
 * navigation (find an existing child) and creation (instantiate the reference's element type).</p>
 *
 * <p><b>Bilingual:</b> kind tokens are matched case-insensitively in English and Russian,
 * singular and plural. The Russian tokens are built from Unicode code points (see cp),
 * not raw Cyrillic, to stay safe under a non-UTF-8 Tycho build.</p>
 */
public final class MetadataNodeResolver
{
    private static final String TABLE_FIELDS = "tableFields"; //$NON-NLS-1$

    /** A lookup result that can be carried to a later transaction without retaining a live object. */
    public record ObjectIdentity(long bmId, String fqn, String kind) { }

    /** Detached Name/UUID/containment identity for APIs that compare an origin without reading its content. */
    public static MdObject detachedIdentity(MdObject source)
    {
        MdObject copy = (MdObject)org.eclipse.emf.ecore.util.EcoreUtil.create(source.eClass());
        copy.setName(source.getName());
        copy.setUuid(source.getUuid());
        if (source.eContainer() instanceof MdObject owner && !(owner instanceof Configuration)
            && source.eContainingFeature() instanceof org.eclipse.emf.ecore.EReference feature && feature.isMany())
        {
            MdObject parent = detachedIdentity(owner);
            @SuppressWarnings("unchecked")
            java.util.List<Object> children = (java.util.List<Object>)parent.eGet(feature);
            children.add(copy);
        }
        return copy;
    }

    /** Call inside a read; consumers must re-fetch the object by id in their own transaction. */
    public static ObjectIdentity resolveIdentity(MetadataScope scope, String fqn)
    {
        MetadataNode node = resolveExistingWithYoFallback(scope, fqn).node;
        if (node == null || !(node.object instanceof com._1c.g5.v8.bm.core.IBmObject object)) return null;
        String canonical = resolvableAddressOf(node.object);
        return new ObjectIdentity(object.bmGetId(), canonical, node.object.eClass().getName());
    }
    /**
     * Bilingual child KIND token (lower-cased) &rarr; EMF containment feature name on the owner.
     * The feature name is the standard EMF accessor name (e.g. {@code getAttributes()} &rarr;
     * {@code "attributes"}), resolved on the owner's {@link EClass} at run time so it works for
     * every owner type that declares the collection.
     */
    private static final Map<String, String> CHILD_FEATURE_BY_TOKEN;
    /** The one collection whose EMF name differs from its metamodel code (the FQN token). */
    private static final Map<String, String> KIND_TOKEN_BY_FEATURE = Map.of(TABLE_FIELDS, "Field"); //$NON-NLS-1$
    /** Table and DimensionTable expose the same Field kind under different EMF names. */
    private static final Map<String, String> ALTERNATE_CHILD_FEATURE = Map.of(TABLE_FIELDS, "fields"); //$NON-NLS-1$
    static
    {
        Map<String, String> m = new LinkedHashMap<>();
        // Russian kind tokens are built from Unicode code points via cp(...) so this source stays
        // pure ASCII: no raw Cyrillic and no reliance on the compiler source encoding (the same
        // non-UTF-8 Tycho-build risk the project guards against by avoiding raw Cyrillic literals).
        // The token map keys must be lower case (featureNameForKind lower-cases its input).
        // Attribute (ru: rekvizit / rekvizity)
        putTokens(m, "attributes", "attribute", "attributes", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442),
            cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442, 0x044b));
        // TabularSection (ru: tablichnaya chast / tablichnye chasti)
        putTokens(m, "tabularSections", "tabularsection", "tabularsections", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0447, 0x043d, 0x0430, 0x044f, 0x0447, 0x0430, 0x0441, 0x0442, 0x044c),
            cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0447, 0x043d, 0x044b, 0x0435, 0x0447, 0x0430, 0x0441, 0x0442, 0x0438));
        // Dimension (ru: izmerenie / izmereniya)
        putTokens(m, "dimensions", "dimension", "dimensions", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0438, 0x0437, 0x043c, 0x0435, 0x0440, 0x0435, 0x043d, 0x0438, 0x0435),
            cp(0x0438, 0x0437, 0x043c, 0x0435, 0x0440, 0x0435, 0x043d, 0x0438, 0x044f));
        // Resource (ru: resurs / resursy)
        putTokens(m, "resources", "resource", "resources", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0440, 0x0435, 0x0441, 0x0443, 0x0440, 0x0441),
            cp(0x0440, 0x0435, 0x0441, 0x0443, 0x0440, 0x0441, 0x044b));
        // EnumValue (ru: znachenie perechisleniya / znacheniya perechisleniya)
        putTokens(m, "enumValues", "enumvalue", "enumvalues", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0437, 0x043d, 0x0430, 0x0447, 0x0435, 0x043d, 0x0438, 0x0435, 0x043f, 0x0435, 0x0440, 0x0435, 0x0447, 0x0438, 0x0441, 0x043b, 0x0435, 0x043d, 0x0438, 0x044f),
            cp(0x0437, 0x043d, 0x0430, 0x0447, 0x0435, 0x043d, 0x0438, 0x044f, 0x043f, 0x0435, 0x0440, 0x0435, 0x0447, 0x0438, 0x0441, 0x043b, 0x0435, 0x043d, 0x0438, 0x044f));
        // Command (ru: komanda / komandy)
        putTokens(m, "commands", "command", "commands", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x0430),
            cp(0x043a, 0x043e, 0x043c, 0x0430, 0x043d, 0x0434, 0x044b));
        // AccountingFlag on a ChartOfAccounts (ru: priznak ucheta / priznaki ucheta).
        // The EMF model carries no English code for this collection, so the English tokens are the
        // natural CamelCased element name (singular/plural).
        putTokens(m, "accountingFlags", "accountingflag", "accountingflags", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043f, 0x0440, 0x0438, 0x0437, 0x043d, 0x0430, 0x043a, 0x0443, 0x0447, 0x0435, 0x0442, 0x0430),
            cp(0x043f, 0x0440, 0x0438, 0x0437, 0x043d, 0x0430, 0x043a, 0x0438, 0x0443, 0x0447, 0x0435, 0x0442, 0x0430));
        // ExtDimensionAccountingFlag on a ChartOfAccounts (ru: priznak ucheta subkonto / priznaki ...).
        putTokens(m, "extDimensionAccountingFlags", //$NON-NLS-1$
            "extdimensionaccountingflag", "extdimensionaccountingflags", //$NON-NLS-1$ //$NON-NLS-2$
            cp(0x043f, 0x0440, 0x0438, 0x0437, 0x043d, 0x0430, 0x043a, 0x0443, 0x0447, 0x0435, 0x0442, 0x0430,
                0x0441, 0x0443, 0x0431, 0x043a, 0x043e, 0x043d, 0x0442, 0x043e),
            cp(0x043f, 0x0440, 0x0438, 0x0437, 0x043d, 0x0430, 0x043a, 0x0438, 0x0443, 0x0447, 0x0435, 0x0442, 0x0430,
                0x0441, 0x0443, 0x0431, 0x043a, 0x043e, 0x043d, 0x0442, 0x043e));
        // AddressingAttribute on a Task (ru: rekvizit adresacii / rekvizity adresacii)
        putTokens(m, "addressingAttributes", "addressingattribute", "addressingattributes", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442,
                0x0430, 0x0434, 0x0440, 0x0435, 0x0441, 0x0430, 0x0446, 0x0438, 0x0438),
            cp(0x0440, 0x0435, 0x043a, 0x0432, 0x0438, 0x0437, 0x0438, 0x0442, 0x044b,
                0x0430, 0x0434, 0x0440, 0x0435, 0x0441, 0x0430, 0x0446, 0x0438, 0x0438));
        // Column on a DocumentJournal (ru: kolonka / kolonki). The EMF model carries no English
        // code for this collection, so the English tokens are the natural CamelCased element name.
        putTokens(m, "columns", "column", "columns", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0430),
            cp(0x043a, 0x043e, 0x043b, 0x043e, 0x043d, 0x043a, 0x0438));
        // Template - needs factory-wired default content; serialized inline in the owner's .mdo
        // (ru: maket / makety).
        putTokens(m, "templates", "template", "templates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043c, 0x0430, 0x043a, 0x0435, 0x0442),
            cp(0x043c, 0x0430, 0x043a, 0x0435, 0x0442, 0x044b));
        // Recalculation on a CalculationRegister - needs the factory (produced types); inline in
        // the register .mdo (ru: pereraschet / pereraschety).
        putTokens(m, "recalculations", "recalculation", "recalculations", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043f, 0x0435, 0x0440, 0x0435, 0x0440, 0x0430, 0x0441, 0x0447, 0x0435, 0x0442),
            cp(0x043f, 0x0435, 0x0440, 0x0435, 0x0440, 0x0430, 0x0441, 0x0447, 0x0435, 0x0442, 0x044b));
        // URLTemplate on an HTTPService (ru token is Cyrillic "Shablon" + ASCII "URL": shablonurl).
        putTokens(m, "urlTemplates", "urltemplate", "urltemplates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0448, 0x0430, 0x0431, 0x043b, 0x043e, 0x043d) + "url", //$NON-NLS-1$
            cp(0x0448, 0x0430, 0x0431, 0x043b, 0x043e, 0x043d, 0x044b) + "url"); //$NON-NLS-1$
        // Method on an HTTPService URLTemplate (ru: metod / metody)
        putTokens(m, "methods", "method", "methods", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043c, 0x0435, 0x0442, 0x043e, 0x0434),
            cp(0x043c, 0x0435, 0x0442, 0x043e, 0x0434, 0x044b));
        // Operation on a WebService (ru: operaciya / operacii)
        putTokens(m, "operations", "operation", "operations", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043e, 0x043f, 0x0435, 0x0440, 0x0430, 0x0446, 0x0438, 0x044f),
            cp(0x043e, 0x043f, 0x0435, 0x0440, 0x0430, 0x0446, 0x0438, 0x0438));
        // Parameter on a WebService Operation (ru: parametr / parametry)
        putTokens(m, "parameters", "parameter", "parameters", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440),
            cp(0x043f, 0x0430, 0x0440, 0x0430, 0x043c, 0x0435, 0x0442, 0x0440, 0x044b));
        putTokens(m, "tables", "table", "tables", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430), cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x044b));
        putTokens(m, "cubes", "cube", "cubes", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x043a, 0x0443, 0x0431), cp(0x043a, 0x0443, 0x0431, 0x044b));
        putTokens(m, "functions", "function", "functions", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0444, 0x0443, 0x043d, 0x043a, 0x0446, 0x0438, 0x044f), cp(0x0444, 0x0443, 0x043d, 0x043a, 0x0446, 0x0438, 0x0438));
        putTokens(m, TABLE_FIELDS, "field", "fields", //$NON-NLS-1$ //$NON-NLS-2$
            cp(0x043f, 0x043e, 0x043b, 0x0435), cp(0x043f, 0x043e, 0x043b, 0x044f));
        putTokens(m, "dimensionTables", "dimensiontable", "dimensiontables", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x0430, 0x0438, 0x0437, 0x043c, 0x0435,
                0x0440, 0x0435, 0x043d, 0x0438, 0x044f),
            cp(0x0442, 0x0430, 0x0431, 0x043b, 0x0438, 0x0446, 0x044b, 0x0438, 0x0437, 0x043c, 0x0435,
                0x0440, 0x0435, 0x043d, 0x0438, 0x0439));
        CHILD_FEATURE_BY_TOKEN = Collections.unmodifiableMap(m);
    }

    private static void putTokens(Map<String, String> m, String featureName, String... tokens)
    {
        for (String t : tokens)
        {
            m.put(t, featureName);
        }
    }

    /**
     * Builds a string from Unicode code points. Used for the Russian kind tokens so the source
     * stays pure ASCII (encoding-independent) rather than carrying raw Cyrillic literals.
     * Delegates to the shared {@link MetadataLanguageUtils#cp}.
     *
     * @param codePoints the BMP code points of the token characters
     * @return the assembled token string
     */
    private static String cp(int... codePoints)
    {
        return MetadataLanguageUtils.cp(codePoints);
    }

    private MetadataNodeResolver()
    {
        // utility class
    }

    /**
     * A resolved EXISTING metadata node (a top-level object or a subordinate member).
     */
    public static final class MetadataNode
    {
        /** The resolved node. */
        public final MdObject object;
        /** The container: the {@link Configuration} for a top object, the owner {@link MdObject} for a child. */
        public final EObject owner;
        /** The collection in {@link #owner} containing or registering {@link #object}. */
        public final EReference feature;
        /** {@code true} when the node is a top-level configuration object. */
        public final boolean topLevel;

        MetadataNode(MdObject object, EObject owner, EReference feature, boolean topLevel)
        {
            this.object = object;
            this.owner = owner;
            this.feature = feature;
            this.topLevel = topLevel;
        }
    }

    /**
     * A resolved target for CREATING a new node: where the new node goes and what to instantiate.
     * For a top-level object it carries the canonical type and the Configuration collection name
     * (the create path uses the EDT model-object factory); for a child it carries the resolved owner,
     * the containment feature and the concrete element {@link EClass} to instantiate.
     */
    public static final class CreateTarget
    {
        /** {@code true} when creating a top-level configuration object. */
        public final boolean topLevel;
        /** Programmatic name of the node to create. */
        public final String childName;
        /** Canonical English singular type (e.g. {@code "Catalog"}); {@code null} for a child. */
        public final String topLevelType;
        /** Configuration collection feature name (e.g. {@code "catalogs"}); {@code null} for a child. */
        public final String configFeatureName;
        /** Resolved direct parent of the leaf; {@code null} for a top-level create. */
        public final EObject owner;
        /** The re-fetchable TOP object where the in-transaction walk starts. The leaf's FILE owner
         * is read inside that transaction; it may be a referenced Table rather than this root.
         * {@code null} for a top-level create. */
        public final MdObject topObject;
        /** Child collection on {@link #owner}; {@code null} for a configuration-level create. */
        public final EReference feature;
        /** Concrete element type to instantiate; {@code null} for a top-level create. */
        public final EClass elementType;

        /**
         * Top-level create target: {@link #topLevel} is {@code true} and only the top-level
         * fields are set; the child-navigation fields stay {@code null}. Matches the field
         * values the former 8-arg constructor produced for {@link #forTopLevel}.
         */
        private CreateTarget(String topLevelType, String configFeatureName, String childName)
        {
            this.topLevel = true;
            this.childName = childName;
            this.topLevelType = topLevelType;
            this.configFeatureName = configFeatureName;
            this.owner = null;
            this.topObject = null;
            this.feature = null;
            this.elementType = null;
        }

        /**
         * Child create target: {@link #topLevel} is {@code false} and only the child-navigation
         * fields are set; the top-level fields stay {@code null}. Matches the field values the
         * former 8-arg constructor produced for {@link #forChild}.
         */
        private CreateTarget(EObject owner, MdObject topObject, EReference feature,
            EClass elementType, String childName)
        {
            this.topLevel = false;
            this.childName = childName;
            this.topLevelType = null;
            this.configFeatureName = null;
            this.owner = owner;
            this.topObject = topObject;
            this.feature = feature;
            this.elementType = elementType;
        }

        static CreateTarget forTopLevel(String topLevelType, String configFeatureName, String childName)
        {
            return new CreateTarget(topLevelType, configFeatureName, childName);
        }

        static CreateTarget forChild(EObject owner, MdObject topObject, EReference feature,
            EClass elementType, String childName)
        {
            return new CreateTarget(owner, topObject, feature, elementType, childName);
        }
    }

    /**
     * The child-kind grammar itself: an unmodifiable {@code lowercase token -> EMF feature name}
     * view of THE map {@link #featureNameForKind} answers from.
     *
     * <p>Exposed so a regression check can walk the SOURCE of the first-step grammar rather than a
     * catalogue that mirrors it. A pin taken from a mirror is vacuous: a token added here alone is
     * live in address resolution while the mirror - and therefore the check - knows nothing about
     * it.</p>
     *
     * @return the token to feature map, unmodifiable
     */
    public static Map<String, String> childFeatureByToken()
    {
        return CHILD_FEATURE_BY_TOKEN;
    }

    /**
     * The child KINDS {@code owner} really has - one canonical English token per containment
     * collection its {@link EClass} declares, in catalogue order.
     *
     * <p>Answers "what CAN be created here" from the model itself rather than from a hand-written
     * per-type list, so a "Kind = ..." error names the kinds of the object in front of the caller.
     * An {@code ExternalDataProcessor} has no {@code commands} collection at all, for instance, so
     * a {@code ...Command.X} address there is not a typo to re-check but a kind the type does not
     * have - and the error can say so (issue #309).</p>
     *
     * @param owner the owner object (may be {@code null})
     * @return the canonical kind tokens, never {@code null}
     */
    public static List<String> childKindsFor(MdObject owner)
    {
        return owner == null ? new ArrayList<>() : childKindsOfType(owner.eClass());
    }

    /** {@link #childKindsFor(MdObject)} for a type, when no object is at hand. */
    static List<String> childKindsOfType(EClass owner)
    {
        List<String> kinds = new ArrayList<>();
        for (String featureName : new LinkedHashSet<>(CHILD_FEATURE_BY_TOKEN.values()))
        {
            if (childFeature(owner, kindTokenForFeature(featureName)) != null)
            {
                kinds.add(kindTokenForFeature(featureName));
            }
        }
        return kinds;
    }

    /**
     * The canonical FQN kind token for a child collection. Usually its singular, capitalized name
     * ({@code "tabularSections"} &rarr; {@code "TabularSection"}); {@code tableFields} is the one
     * collection whose EMF name is not its token, so it uses the metamodel's {@code code}, Field.
     * {@link #featureNameForKind} accepts the result case-insensitively.
     *
     * @param featureName the containment feature name
     * @return the kind token
     */
    public static String kindTokenForFeature(String featureName)
    {
        String override = KIND_TOKEN_BY_FEATURE.get(featureName);
        if (override != null)
        {
            return override;
        }
        String singular = featureName.endsWith("s") //$NON-NLS-1$
            ? featureName.substring(0, featureName.length() - 1) : featureName;
        return singular.isEmpty() ? singular
            : Character.toUpperCase(singular.charAt(0)) + singular.substring(1);
    }

    /**
     * The full-name address of a metadata node, built from its containment: the outermost object's
     * {@code Type.Name} (its EClass name, which is how EDT names a top object), then
     * {@code .Kind.Name} per level ({@link #kindTokenForFeature}), e.g.
     * {@code Catalog.Goods.TabularSection.Lines.Attribute.Price}. The walk stops at a container that
     * is not an {@link MdObject} or is the {@link Configuration}.
     *
     * <p>A LABEL: every level is printed whatever its kind, so a kind this resolver has no token for
     * (a form, an integration service channel) still yields a readable path that
     * {@link #resolveExisting} may not accept. Use {@link #resolvableAddressOf} for an address that
     * has to be fed back.</p>
     *
     * @param object the node (not {@code null})
     * @return the address, never {@code null}
     */
    public static String addressOf(MdObject object)
    {
        return address(object, AddressUse.LABEL);
    }

    /**
     * The address {@link #resolveExisting} resolves back to {@code object} itself - the same
     * {@code Type.Name(.Kind.Name)*} form {@link #addressOf} prints, and the form the metadata tools
     * accept for that node (e.g. {@code rights[].object} of {@code modify_metadata}).
     *
     * <p>Answers only when every part of the path is addressable: the outermost object is a
     * top-level configuration type, each level below it sits in a containment collection this
     * resolver has a kind token for, and every level has a programmatic Name (never the synonym).
     * Anything else - a form, an integration service channel, an unnamed
     * level, a non-metadata container - answers {@code null}, so the caller keeps whatever it used
     * before rather than printing an address that would not resolve.</p>
     *
     * @param object the node (may be {@code null})
     * @return the address, or {@code null} when the node has none
     */
    public static String resolvableAddressOf(MdObject object)
    {
        return object == null ? null : address(object, AddressUse.NODE);
    }

    /**
     * The address a reference property of {@code modify_metadata} takes for {@code object}:
     * {@link #resolvableAddressOf} plus the targets only the reference lookup resolves - an owned
     * form, and a member of an external data processor or report.
     *
     * @param object the reference target (may be {@code null})
     * @return the address, or {@code null} when the target has none
     */
    public static String referenceAddressOf(MdObject object)
    {
        return object == null ? null : address(object, AddressUse.REFERENCE);
    }

    /** What an address is for, which decides the levels the shared walk admits. */
    private enum AddressUse
    {
        /** Readable text: every level is printed. */
        LABEL,
        /** Only levels {@link #resolveExisting} resolves in a configuration. */
        NODE,
        /** {@link #NODE} plus owned forms and external roots. */
        REFERENCE
    }

    /** Shared walk of {@link #addressOf}, {@link #resolvableAddressOf} and {@link #referenceAddressOf}. */
    private static String address(MdObject object, AddressUse use)
    {
        if (use != AddressUse.LABEL && (object instanceof Configuration || isBlank(object.getName())))
        {
            return null;
        }
        EObject container = object.eContainer();
        EStructuralFeature feature = object.eContainingFeature();
        if (container instanceof MdObject && !(container instanceof Configuration) && feature != null)
        {
            return containedAddress(object, (MdObject)container, feature, use);
        }
        if (container == null)
        {
            MdObject parent = referencingParent(object);
            if (parent != null)
            {
                String owner = address(parent, use);
                return owner == null ? null : ReferencedTopObjects.attachFqn(owner, object.eClass(),
                    object.getName());
            }
        }
        return topLevelAddress(object, container, use);
    }

    /** The {@code Type.Name} address of a top-level object; except for a label, only for an addressable type. */
    private static String topLevelAddress(MdObject object, EObject container, AddressUse use)
    {
        if (use != AddressUse.LABEL && container != null && !(container instanceof Configuration))
        {
            return null;
        }
        if (use != AddressUse.LABEL && !isConfigurationType(object)
            && !(use == AddressUse.REFERENCE && isExternalRoot(object)))
        {
            return null;
        }
        return object.eClass().getName() + '.' + object.getName();
    }

    /** The address of a node held in a containment collection of a non-configuration metadata object. */
    private static String containedAddress(MdObject object, MdObject container, EStructuralFeature feature,
        AddressUse use)
    {
        if (use != AddressUse.LABEL && !(use == AddressUse.REFERENCE && object instanceof BasicForm)
            && childFeature(container, kindTokenForFeature(feature.getName())) != feature)
        {
            return null;
        }
        String owner = address(container, use);
        if (owner == null)
        {
            return null;
        }
        return owner + '.' + kindTokenForFeature(feature.getName()) + '.' + object.getName();
    }

    /**
     * The first parent that references the uncontained {@code object} through a known back reference
     * whose collection accepts its EClass, or {@code null} when none does.
     */
    private static MdObject referencingParent(MdObject object)
    {
        for (Map.Entry<String, String> entry : ReferencedTopObjects.BACK_REFERENCE_BY_COLLECTION.entrySet())
        {
            EStructuralFeature back = object.eClass().getEStructuralFeature(entry.getValue());
            if (back != null && object.eGet(back) instanceof MdObject)
            {
                MdObject parent = (MdObject)object.eGet(back);
                EReference collection = childFeature(parent, kindTokenForFeature(entry.getKey()));
                if (collection != null && collection.getEReferenceType().isSuperTypeOf(object.eClass()))
                {
                    return parent;
                }
            }
        }
        return null;
    }

    /** Whether {@code object}'s EClass names a top-level configuration collection. */
    private static boolean isConfigurationType(MdObject object)
    {
        return MetadataTypeUtils.getConfigReferenceName(object.eClass().getName()) != null;
    }

    /** Whether {@code object} is an external data processor or report, the root of its own project. */
    private static boolean isExternalRoot(MdObject object)
    {
        MetadataTypeUtils.MetadataTypeInfo info = MetadataTypeUtils.resolve(object.eClass().getName());
        return info != null && info.isStandalone();
    }

    private static boolean isBlank(String value)
    {
        return value == null || value.isEmpty();
    }

    private static boolean malformedEdsAddress(String fqn)
    {
        String[] parts = fqn.split("\\.", -1); //$NON-NLS-1$
        if (!"ExternalDataSource".equals(MetadataTypeUtils.toEnglishSingular(parts[0]))) //$NON-NLS-1$
        {
            return false;
        }
        for (String part : parts)
        {
            if (part.isEmpty() || !part.equals(part.trim()))
            {
                return true;
            }
        }
        return !isValidArity(parts.length);
    }

    /**
     * Maps a child KIND token (English/Russian, singular/plural, any case) to the EMF containment
     * feature name on the owner.
     *
     * @param kindToken the kind token from a full-name FQN segment
     * @return the EMF feature name (e.g. {@code "attributes"}), or {@code null} if unrecognized
     */
    public static String featureNameForKind(String kindToken)
    {
        if (kindToken == null)
        {
            return null;
        }
        return CHILD_FEATURE_BY_TOKEN.get(kindToken.toLowerCase(Locale.ROOT));
    }

    /**
     * Checks that an FQN's dot-separated part count is a valid arity: a leading {@code Type.Name}
     * pair (2 parts) plus zero or more {@code .ChildType.ChildName} pairs. An odd trailing token is
     * malformed and must be rejected so a nested address can never silently fall back to a parent.
     *
     * @param partCount number of dot-separated tokens
     * @return {@code true} for 2, 4, 6, ... parts; {@code false} otherwise
     */
    public static boolean isValidArity(int partCount)
    {
        return partCount >= 2 && (partCount - 2) % 2 == 0;
    }

    /**
     * Resolves an existing node from its full-name FQN.
     *
     * @param config the configuration to resolve in
     * @param fqn the full-name FQN (e.g. {@code "Catalog.Products.Attribute.Weight"})
     * @return the resolved node, or {@code null} if any segment does not resolve / the FQN is malformed
     */
    public static MetadataNode resolveExisting(Configuration config, String fqn)
    {
        return resolveExisting(MetadataScope.ofConfiguration(config), fqn);
    }

    /**
     * Resolves an existing node from its full-name FQN, against whichever ROOT the project has -
     * the {@link Configuration} of a configuration / extension project, or the standalone root
     * objects of an external-objects project (issue #309).
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the full-name FQN (e.g. {@code "Catalog.Products.Attribute.Weight"})
     * @return the resolved node, or {@code null} if any segment does not resolve / the FQN is malformed
     */
    public static MetadataNode resolveExisting(MetadataScope scope, String fqn)
    {
        return resolveExisting(scope, fqn, false);
    }

    private static MetadataNode resolveExisting(MetadataScope scope, String fqn, boolean unique)
    {
        if (scope == null || fqn == null || fqn.isEmpty() || malformedEdsAddress(fqn))
        {
            return null;
        }
        String[] parts = MetadataTypeUtils.normalizeFqn(fqn).split("\\."); //$NON-NLS-1$
        if (!isValidArity(parts.length))
        {
            return null;
        }

        MdObject top = unique ? uniqueNameMatch(scope.objects(parts[0]), parts[1], fqn)
            : scope.findObject(parts[0], parts[1]);
        if (top == null)
        {
            return null;
        }
        if (parts.length == 2)
        {
            return topNode(scope, top, parts[0]);
        }

        EObject owner = top;
        MdObject current = top;
        EReference lastFeature = null;
        for (int i = 2; i + 1 < parts.length; i += 2)
        {
            EReference ref = memberFeature(current, parts[i], fqn, unique, i == parts.length - 2);
            if (ref == null)
            {
                return null;
            }
            MdObject child = memberOf(current, ref, parts[i + 1], fqn, unique);
            if (child == null)
            {
                return null;
            }
            owner = current;
            lastFeature = ref;
            current = child;
        }
        return new MetadataNode(current, owner, lastFeature, false);
    }

    /**
     * The node of a top object. An external-objects root has no container: the object IS a top object
     * of the project's own model, listed by no Configuration collection. Owner/feature stay null, and the
     * callers that name a container file (the delete's re-export) then name nothing rather than the base
     * configuration's Configuration.mdo, which does not register it.
     */
    private static MetadataNode topNode(MetadataScope scope, MdObject top, String typeToken)
    {
        Configuration config = scope.configuration();
        EObject owner = scope.isExternalObjects() ? null : config;
        EReference feature = scope.isExternalObjects() ? null : configFeature(config, typeToken);
        return new MetadataNode(top, owner, feature, true);
    }

    /** The containment feature of a kind token under {@code current}, or {@code null} when none resolves. */
    private static EReference memberFeature(MdObject current, String kindToken, String fqn, boolean unique,
        boolean lastPair)
    {
        EReference ref = childFeature(current, kindToken);
        if (ref == null && unique)
        {
            // Forms are addressable but deliberately excluded from the creation grammar.
            String feature = addressOnlyFeature(current, fqn, lastPair);
            if (feature != null && current.eClass().getEStructuralFeature(feature) instanceof EReference member)
            {
                ref = member;
            }
        }
        return ref;
    }

    /** The member named {@code name} in {@code current}'s {@code ref} collection, or {@code null}. */
    private static MdObject memberOf(MdObject current, EReference ref, String name, String fqn, boolean unique)
    {
        return unique && current.eGet(ref) instanceof List<?> members
            ? uniqueNameMatch(members.stream().filter(MdObject.class::isInstance)
                .map(MdObject.class::cast).toList(), name, fqn)
            : findInList(current, ref, name);
    }

    /** The addressable member feature the creation grammar leaves out (subsystems, forms), or {@code null}. */
    private static String addressOnlyFeature(MdObject current, String fqn, boolean lastPair)
    {
        if (current instanceof Subsystem && SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            return "subsystems"; //$NON-NLS-1$
        }
        return lastPair && FormMemberAddress.parseFormPath(fqn) != null ? "forms" : null; //$NON-NLS-1$
    }

    /**
     * Resolves the metadata object of a form - the {@code BasicForm} EDT keeps in its owner's
     * {@code forms} containment (in the owner's {@code .mdo}), next to the form's content root in
     * {@code Form.form} (issue #995). An owned form ({@code Type.Object.forms.FormName}) is a member of
     * its owner; a common form ({@code CommonForm.Name}) is a top object and resolves exactly as
     * {@link #resolveExisting(MetadataScope, String)} resolves it.
     *
     * <p>The form kind is deliberately not a token of the child grammar: that grammar also drives
     * {@link #resolveForCreate}, and a form created there would have no content.</p>
     *
     * @param scope the resolution root (may be {@code null})
     * @param formPath a form path as {@code FormMemberAddress.parseFormPath} returns it
     * @return the form's node, or {@code null} when the path names no existing form
     */
    public static MetadataNode formNode(MetadataScope scope, String formPath)
    {
        MdObject form = FormStructureReader.resolveMdForm(scope, formPath);
        if (form == null)
        {
            return null;
        }
        if (formPath.split("\\.").length == 2) //$NON-NLS-1$
        {
            return resolveExisting(scope, formPath);
        }
        if (!(form.eContainer() instanceof MdObject owner)
            || !(form.eContainingFeature() instanceof EReference feature))
        {
            return null;
        }
        return new MetadataNode(form, owner, feature, false);
    }

    /**
     * Result of {@link #resolveExistingWithYoFallback}: the resolved node (or {@code null}),
     * the FQN that actually resolved, and whether the yo-normalized retry was the form that hit.
     */
    public static final class ResolvedNode
    {
        /** The resolved node; {@code null} when neither the exact nor the normalized FQN resolves. */
        public final MetadataNode node;
        /** The FQN that resolved (the yo-normalized form when the fallback hit); the input otherwise. */
        public final String fqn;
        /** {@code true} when the exact FQN missed and the yo-to-ye-normalized FQN resolved instead. */
        public final boolean yoFallback;

        private ResolvedNode(MetadataNode node, String fqn, boolean yoFallback)
        {
            this.node = node;
            this.fqn = fqn;
            this.yoFallback = yoFallback;
        }
    }

    /**
     * Resolves an existing node like {@link #resolveExisting}, with a yo-addressing fallback:
     * addressing here is EXACT, but {@code create_metadata} normalizes the Russian letter yo
     * (U+0451/U+0401) to ye (U+0435/U+0415) in names by default — so a caller who re-types the
     * original yo spelling would miss the stored, normalized name. When the exact FQN does not
     * resolve and it differs from its yo-normalized form, the normalized FQN is retried; the
     * result says which form hit so the caller can log/report it.
     *
     * <p>Deliberately a SEPARATE entry point (used by the modify/delete "node not found" sites)
     * rather than a change to {@link #resolveExisting} itself: the exact resolver also backs
     * create_metadata's duplicate check (where a {@code normalizeYo=false} creation of a yo
     * name must NOT be misread as a duplicate of its ye twin) and reference-target resolution.
     *
     * @param config the configuration to resolve in
     * @param fqn the full-name FQN (already {@code normalizeFqn}-ed by callers; may be {@code null})
     * @return the resolution result, never {@code null}
     */
    public static ResolvedNode resolveExistingWithYoFallback(Configuration config, String fqn)
    {
        return resolveExistingWithYoFallback(MetadataScope.ofConfiguration(config), fqn);
    }

    /**
     * The {@link #resolveExistingWithYoFallback(Configuration, String)} variant that resolves
     * against whichever ROOT the project has (issue #309).
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the full-name FQN (already {@code normalizeFqn}-ed by callers; may be {@code null})
     * @return the resolution result, never {@code null}
     */
    public static ResolvedNode resolveExistingWithYoFallback(MetadataScope scope, String fqn)
    {
        MetadataNode node = resolveExisting(scope, fqn);
        if (node != null)
        {
            return new ResolvedNode(node, fqn, false);
        }
        String retry = yoRetryFqn(fqn);
        if (retry != null)
        {
            MetadataNode normalized = resolveExisting(scope, retry);
            if (normalized != null)
            {
                return new ResolvedNode(normalized, retry, true);
            }
        }
        return new ResolvedNode(null, fqn, false);
    }

    /**
     * Resolves a NESTED subsystem chain ({@code Subsystem.<Parent>.Subsystem.<Child>}, any depth, the
     * type tokens English or Russian at every level) to a node, for the write paths that take a node
     * rather than an object (issue #897): {@code modify_metadata}'s generic {@code properties}.
     *
     * <p>A nested subsystem is a separate BM TOP object its parent only REFERS to
     * ({@code Subsystem.subsystems} is not a containment), so {@link #resolveExisting} - the containment
     * grammar - has no step to it and must not get one (see {@link #resolveAddress}). The chain goes
     * through the one shared descent ({@link SubsystemUtils#resolveInScope}) instead, and the node says
     * what the object IS: a top object ({@link MetadataNode#topLevel}), registered by its parent's
     * {@code subsystems} list.</p>
     *
     * <p>The address the result carries is the subsystem's canonical chain - every token English,
     * every level by its stored Name - when the subsystem's own parent links spell the address
     * ({@link SubsystemUtils.Lineage#spells}); otherwise the address as given. With {@code yoFallback}
     * a chain the exact descent misses is resolved again with the yo reading decided level by level
     * (see {@link #resolveSubsystemChain}).</p>
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized address (may be {@code null})
     * @param yoFallback whether a missed chain is retried with yo normalized to ye
     * @return the result; its {@code node} is {@code null} when the address is not a nested chain or
     *     names no subsystem in this root - never {@code null} itself
     */
    public static ResolvedNode resolveNestedSubsystem(MetadataScope scope, String fqn, boolean yoFallback)
    {
        if (SubsystemUtils.nestedChain(fqn) == null)
        {
            return new ResolvedNode(null, fqn, false);
        }
        SubsystemHit hit = resolveSubsystemChain(scope, fqn, yoFallback);
        if (hit == null)
        {
            return new ResolvedNode(null, fqn, false);
        }
        Subsystem parent = SubsystemUtils.resolveByPath(scope.configuration(), hit.chain, hit.chain.length - 1);
        SubsystemUtils.Lineage lineage = SubsystemUtils.lineage(hit.leaf);
        String address = lineage.spells(hit.chain) ? lineage.chainFqn() : hit.address;
        return new ResolvedNode(new MetadataNode(hit.leaf, parent, MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS, true),
            address, !hit.address.equals(fqn));
    }

    /** A subsystem a chain address resolved to, with the address and parsed chain that hit. */
    private static final class SubsystemHit
    {
        final Subsystem leaf;
        final String address;
        final String[] chain;

        SubsystemHit(Subsystem leaf, String address, String[] chain)
        {
            this.leaf = leaf;
            this.address = address;
            this.chain = chain;
        }
    }

    /**
     * The ONE rule a subsystem chain address resolves by, for {@link #resolveAddress} (and so the
     * vendor-support guard) and {@link #resolveNestedSubsystem} (the write) alike, so the two judge and
     * change the same subsystem (issue #897): the exact descent ({@link SubsystemUtils#resolveInScope});
     * then, only with {@code yoFallback}, a descent that matches each level by its exact name first and
     * by its yo-normalized (ye) twin second, accepted only when exactly one chain matches. Never one of
     * the chain's parents.
     *
     * @return the hit, or {@code null} when the address is no chain or names no subsystem in this root
     */
    private static SubsystemHit resolveSubsystemChain(MetadataScope scope, String fqn, boolean yoFallback)
    {
        String[] chain = SubsystemUtils.parseSubsystemPath(fqn);
        Subsystem leaf = chain == null ? null : SubsystemUtils.resolveInScope(scope, chain);
        if (leaf != null)
        {
            return new SubsystemHit(leaf, fqn, chain);
        }
        if (chain == null || !yoFallback || scope == null || scope.isExternalObjects())
        {
            return null;
        }
        // The yo reading is decided PER LEVEL, never over the whole address: create_metadata stores each
        // Name on its own (normalizeYo is a per-call choice), so a chain can hold a 'yo' parent above a
        // 'ye' child. The shared per-level descent (SubsystemUtils.resolveStoredChain) tries, at each
        // level, the exact name first and then its yo-normalized twin among the subsystems that really
        // exist there. More than one matching chain is two different subsystems the address could mean:
        // none is guessed.
        List<String[]> stored = SubsystemUtils.resolveStoredChain(scope.configuration(), fqn);
        if (stored.size() != 1)
        {
            return null;
        }
        String[] names = stored.get(0);
        Subsystem viaYo = SubsystemUtils.resolveInScope(scope, names);
        return viaYo == null ? null : new SubsystemHit(viaYo, SubsystemUtils.chainFqn(names, names.length), names);
    }

    /**
     * Resolves ONE address to the metadata object it names - a subsystem by its chain, a form, or any
     * node {@link #resolveExisting} knows. It is the one dispatch the vendor-support guard and
     * {@code adopt_metadata_object} resolve an address with, so the two cannot disagree about WHICH
     * object an FQN names: the guard judges the object a write would change, adopt adopts the object
     * the caller named. The one respect in which they deliberately differ is this method's
     * {@code yoFallback} parameter, not a second copy of the dispatch.
     *
     * <ul>
     * <li>A SUBSYSTEM goes by its chain ({@link SubsystemUtils#parseSubsystemPath}, then
     * {@link SubsystemUtils#resolveInScope}): a nested subsystem is a separate top object that its
     * parent only REFERS to ({@code Subsystem.subsystems} is not a containment), so the containment
     * grammar of this class has no step to it - and must not get one: it would make a top object look
     * like a member to every tool at once (see {@code CreateMetadataTool}, issue #351). The answer is
     * the subsystem at the chain's LAST level or {@code null}, never one of its parents.</li>
     * <li>A FORM ({@link FormMemberAddress#parseFormPath}, whose kind token is bilingual) resolves
     * through {@link FormStructureReader#resolveMdForm(MetadataScope, String)}; a form path that
     * names no form falls through to the node grammar below.</li>
     * <li>Any other address must have a valid arity ({@link #isValidArity}) and resolves through
     * {@link #resolveExisting(MetadataScope, String)} - or, with {@code yoFallback}, through
     * {@link #resolveExistingWithYoFallback(MetadataScope, String)}, which also finds a name
     * {@code create_metadata} stored with ye when the address spells it with yo. The subsystem branch
     * honours the same flag by the rule the {@code modify_metadata} write resolves a chain with
     * ({@link #resolveSubsystemChain}), so the guard judges the very subsystem the write then changes
     * (issue #897); the form branch has no retry.</li>
     * </ul>
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized FQN (see {@link MetadataTypeUtils#normalizeFqn}; may be {@code null})
     * @param yoFallback whether an address the exact node lookup misses is retried with yo
     *     normalized to ye
     * @return the object, or {@code null} when the address names nothing in this root
     */
    public static MdObject resolveAddress(MetadataScope scope, String fqn, boolean yoFallback)
    {
        if (fqn == null)
        {
            return null;
        }
        if (SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            SubsystemHit hit = resolveSubsystemChain(scope, fqn, yoFallback);
            return hit == null ? null : hit.leaf;
        }
        // Top-level forms only (#1149): the ~15 resolveAddress callers (clone, ordering, membership,
        // navigation, vendor guard...) have not been checked against forms of external data source
        // tables / cubes, so those stay unresolved here; the in-scope tools use resolveUniqueAddress.
        FormAddress formAddress = FormAddress.ofFqn(fqn);
        String formPath = formAddress != null && !formAddress.isNested() ? formAddress.formPath() : null;
        return resolveFormAddress(scope, fqn, yoFallback, formPath);
    }

    private static MdObject resolveFormAddress(MetadataScope scope, String fqn, boolean yoFallback, String formPath)
    {
        if (formPath != null)
        {
            MdObject form = FormStructureReader.resolveMdForm(scope, formPath);
            if (form != null)
            {
                return form;
            }
        }
        if (!isValidArity(fqn.split("\\.").length)) //$NON-NLS-1$
        {
            return null;
        }
        MetadataNode node = yoFallback ? resolveExistingWithYoFallback(scope, fqn).node
            : resolveExisting(scope, fqn);
        return node == null ? null : node.object;
    }

    /** A write address must identify exactly one object at every level, even with an exact-case hit. */
    public static MdObject resolveUniqueAddress(MetadataScope scope, String fqn, boolean yoFallback)
    {
        MetadataNode found = resolveExisting(scope, fqn, true);
        if (found == null && yoFallback)
        {
            String retry = yoRetryFqn(fqn);
            if (retry != null)
            {
                found = resolveExisting(scope, retry, true);
            }
        }
        return found == null ? null : found.object;
    }

    /** Distinguishes ambiguous addresses from an unavailable base model. */
    public static final class AmbiguousAddressException extends IllegalArgumentException
    {
        private static final long serialVersionUID = 1L;

        private AmbiguousAddressException(String fqn, List<String> candidates)
        {
            super("Ambiguous metadata address '" + fqn + "'. Candidates: " //$NON-NLS-1$ //$NON-NLS-2$
                + String.join("; ", candidates) //$NON-NLS-1$
                + ". Resolve duplicate programmatic Names in EDT, then preview again."); //$NON-NLS-1$
        }

        /**
         * The ambiguity {@code failure} carries, looked for along its cause chain (a BM task may wrap it),
         * or {@code null} when the failure is something else.
         *
         * @param failure the failure (may be {@code null})
         * @return the ambiguity, or {@code null}
         */
        public static AmbiguousAddressException in(Throwable failure)
        {
            Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Throwable t = failure; t != null && seen.add(t); t = t.getCause())
            {
                if (t instanceof AmbiguousAddressException)
                {
                    return (AmbiguousAddressException)t;
                }
            }
            return null;
        }
    }

    private static MdObject uniqueNameMatch(List<? extends MdObject> candidates, String name, String fqn)
    {
        if (candidates == null || name == null)
        {
            return null;
        }
        List<? extends MdObject> matches = candidates.stream()
            .filter(candidate -> name.equalsIgnoreCase(candidate.getName())).toList();
        if (matches.size() > 1)
        {
            List<String> descriptions = matches.stream().map(candidate ->
                candidate.getName() + " [UUID=" + candidate.getUuid() //$NON-NLS-1$
                    + "]").sorted().toList(); //$NON-NLS-1$
            throw new AmbiguousAddressException(fqn, descriptions);
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    /**
     * Returns the yo-to-ye-normalized retry FQN for a failed exact resolve, or {@code null}
     * when the input contains no yo (no distinct retry form exists).
     *
     * @param fqn the requested FQN (may be {@code null})
     * @return the normalized FQN when it differs from the input; {@code null} otherwise
     */
    public static String yoRetryFqn(String fqn)
    {
        String norm = MdNameNormalizer.normalizeYo(fqn);
        return norm != null && !norm.equals(fqn) ? norm : null;
    }

    /**
     * One-sentence hint to append to a "Node not found" error when the requested FQN contains
     * the Russian letter yo: names are stored normalized ({@code create_metadata} rewrites
     * yo to ye by default) and even the normalized form did not resolve. Empty (never
     * {@code null}) for a yo-less FQN, so callers can append it unconditionally.
     *
     * @param fqn the requested FQN (may be {@code null})
     * @return the hint sentence (with a leading space), or an empty string
     */
    public static String yoNotFoundHint(String fqn)
    {
        String retry = yoRetryFqn(fqn);
        if (retry == null)
        {
            return ""; //$NON-NLS-1$
        }
        // The Cyrillic letters are written as Unicode escapes - this source stays pure ASCII
        // (same non-UTF-8-build guard as the cp(...) token construction above).
        return " Note: names are stored with '\u0435' (create_metadata normalizes " //$NON-NLS-1$
            + "'\u0451'->'\u0435' by default), but the normalized form '" + retry //$NON-NLS-1$
            + "' was not found either."; //$NON-NLS-1$
    }

    /**
     * Resolves the target for creating a new node addressed by {@code fqn}. The parent (everything
     * before the last {@code .Kind.Name} pair) must already exist; the leaf is the node to create.
     *
     * @param config the configuration to resolve in
     * @param fqn the full-name FQN of the node to create
     * @return the create target, or {@code null} if the FQN is malformed, the type/kind token is
     *     unrecognized, or the parent does not exist
     */
    public static CreateTarget resolveForCreate(Configuration config, String fqn)
    {
        return resolveForCreate(MetadataScope.ofConfiguration(config), fqn);
    }

    /**
     * The {@link #resolveForCreate(Configuration, String)} variant that resolves the parent against
     * whichever ROOT the project has (issue #309).
     *
     * <p>A TOP-level target is a {@code Configuration} collection entry, so a top-level FQN of a
     * STANDALONE type (an external data processor / report, which is a project root rather than a
     * configuration entry) does not resolve here; {@code create_metadata} creates such a root by a
     * separate branch.</p>
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the full-name FQN of the node to create
     * @return the create target, or {@code null} if the FQN is malformed, the type/kind token is
     *     unrecognized, or the parent does not exist
     */
    public static CreateTarget resolveForCreate(MetadataScope scope, String fqn)
    {
        if (scope == null || fqn == null || fqn.isEmpty() || malformedEdsAddress(fqn))
        {
            return null;
        }
        String[] parts = MetadataTypeUtils.normalizeFqn(fqn).split("\\."); //$NON-NLS-1$
        if (!isValidArity(parts.length))
        {
            return null;
        }

        if (parts.length == 2)
        {
            return topLevelCreateTarget(scope, parts[0], parts[1]);
        }

        // Navigate to the OWNER of the leaf (everything up to, but excluding, the last pair).
        MdObject top = scope.findObject(parts[0], parts[1]);
        if (top == null)
        {
            return null;
        }
        MdObject owner = top;
        for (int i = 2; i + 1 < parts.length - 2; i += 2)
        {
            EReference ref = childFeature(owner, parts[i]);
            if (ref == null)
            {
                return null;
            }
            MdObject child = findInList(owner, ref, parts[i + 1]);
            if (child == null)
            {
                return null;
            }
            owner = child;
        }

        EReference leafFeature = childFeature(owner, parts[parts.length - 2]);
        if (leafFeature == null)
        {
            return null;
        }
        return CreateTarget.forChild(owner, top, leafFeature, leafFeature.getEReferenceType(),
            parts[parts.length - 1]);
    }

    /** The create target of a {@code Type.Name} configuration entry, or {@code null} when none resolves. */
    private static CreateTarget topLevelCreateTarget(MetadataScope scope, String typeToken, String name)
    {
        if (scope.isExternalObjects())
        {
            // An external-objects project has NO configuration to add a top object to; its
            // roots are not collection entries. Handing back a target made createTopLevel
            // treat this root as a Configuration and die with a raw ClassCastException.
            return null;
        }
        String type = MetadataTypeUtils.toEnglishSingular(typeToken);
        if (type == null)
        {
            return null;
        }
        String configFeatureName = MetadataTypeUtils.getConfigReferenceName(type);
        if (configFeatureName == null)
        {
            return null;
        }
        return CreateTarget.forTopLevel(type, configFeatureName, name);
    }

    /**
     * Re-navigates from a TOP object (already re-fetched inside a BM transaction) to the direct
     * parent of the leaf, following the same kind/name pairs the FQN encodes. This is how a member
     * of a NESTED object (e.g. a tabular-section attribute) is created: only TOP objects are
     * re-fetchable by bmId, so the owner is re-resolved by name from the in-transaction top.
     *
     * @param top the top object, re-fetched in the transaction (must be non-{@code null})
     * @param parts the normalized FQN parts (the same array {@code Type.Name(.Kind.Name)+})
     * @return the leaf's direct parent within the transaction (the top itself for a direct member),
     *     or {@code null} if any intermediate segment does not resolve
     */
    public static EObject resolveOwnerInTx(EObject top, String[] parts)
    {
        if (top == null || parts == null || !isValidArity(parts.length))
        {
            return null;
        }
        EObject owner = top;
        for (int i = 2; i + 1 < parts.length - 2; i += 2)
        {
            if (!(owner instanceof MdObject))
            {
                return null;
            }
            EReference ref = childFeature((MdObject)owner, parts[i]);
            if (ref == null)
            {
                return null;
            }
            MdObject child = findInList(owner, ref, parts[i + 1]);
            if (child == null)
            {
                return null;
            }
            owner = child;
        }
        return owner;
    }

    /**
     * Resolves the containment {@link EReference} on {@code owner} for a child kind token.
     *
     * @param owner the owner object
     * @param kindToken the child kind token
     * @return the containment reference, or {@code null} if the token is unknown or the owner has no
     *     such feature
     */
    private static EReference childFeature(MdObject owner, String kindToken)
    {
        return childFeature(owner.eClass(), kindToken);
    }

    /** The shared per-owner grammar check, also used by marker and orphan address walks. */
    public static EReference childFeature(EClass ownerType, String kindToken)
    {
        String featureName = featureNameForKind(kindToken);
        if (ownerType == null || featureName == null)
        {
            return null;
        }
        EStructuralFeature f = ownerType.getEStructuralFeature(featureName);
        if (f == null && ALTERNATE_CHILD_FEATURE.containsKey(featureName))
        {
            f = ownerType.getEStructuralFeature(ALTERNATE_CHILD_FEATURE.get(featureName));
        }
        // FieldSource.fields is a derived mcore collection, not metadata children.
        return f instanceof EReference reference
            && MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(reference.getEReferenceType()) ? reference : null;
    }

    /**
     * Resolves the Configuration collection {@link EReference} for a top-level type token.
     *
     * @param config the configuration
     * @param typeToken the leading type token (English/Russian)
     * @return the Configuration collection reference, or {@code null} if unresolved
     */
    private static EReference configFeature(Configuration config, String typeToken)
    {
        if (config == null)
        {
            return null;
        }
        String type = MetadataTypeUtils.toEnglishSingular(typeToken);
        if (type == null)
        {
            return null;
        }
        String name = MetadataTypeUtils.getConfigReferenceName(type);
        if (name == null)
        {
            return null;
        }
        EStructuralFeature f = config.eClass().getEStructuralFeature(name);
        return (f instanceof EReference) ? (EReference)f : null;
    }

    /**
     * Finds a child by case-insensitive programmatic Name in the owner's containment list.
     *
     * @param owner the owner object
     * @param feature the containment feature
     * @param name the programmatic Name to match
     * @return the matching child, or {@code null}
     */
    private static MdObject findInList(EObject owner, EReference feature, String name)
    {
        Object value = owner.eGet(feature);
        if (value instanceof EList<?>)
        {
            for (Object element : (EList<?>)value)
            {
                if (element instanceof MdObject child && name.equalsIgnoreCase(child.getName()))
                {
                    return child;
                }
            }
        }
        return null;
    }
}
