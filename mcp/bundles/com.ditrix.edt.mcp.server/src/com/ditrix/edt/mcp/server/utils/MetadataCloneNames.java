/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.mcore.FieldSource;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com._1c.g5.v8.dt.metadata.mdclass.impl.FixedFieldDescriptorProvider;

/** Case-insensitive preview uniqueness in the destination's metadata and form scopes. */
public final class MetadataCloneNames
{
    // standardAttributes stores canonical settings keys, not custom field names.
    private static final Set<String> FIELDS = Set.of("attributes", "tabularSections", "dimensions", "resources");

    private MetadataCloneNames()
    {
    }

    /** Source names the copier will rename, including named nodes in separately persisted models. */
    public static Set<String> renamedNames(EObject root, PrefixRename rename)
    {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (EObject node : MetadataClonePlan.graph(root).values())
        {
            String name = renamedName(node, rename);
            if (name != null)
            {
                names.add(name);
            }
        }
        return names;
    }

    /** The old scalar name if its persisted attribute follows the copier's rename rules; otherwise null. */
    public static String renamedName(EObject node, PrefixRename rename)
    {
        EStructuralFeature feature = node.eClass().getEStructuralFeature("name");
        if (!(feature instanceof EAttribute attribute) || feature.isMany() || feature.isDerived()
            || feature.isTransient() || (feature != MdClassPackage.Literals.MD_OBJECT__NAME
                && !NativeMetadataClone.renamesStrings(attribute)))
        {
            return null;
        }
        Object value = node.eGet(feature);
        if (value instanceof String name)
        {
            String planned = feature == MdClassPackage.Literals.MD_OBJECT__NAME ? rename.name(name) : rename.text(name);
            return planned.equals(name) ? null : name;
        }
        return null;
    }

    /** Requires a model read boundary. Runs before native copying can write any files. */
    public static void check(String sourceFqn, EObject root, PrefixRename rename)
    {
        EObject configuration = root;
        while (configuration.eContainer() != null)
        {
            configuration = configuration.eContainer();
        }
        check(sourceFqn, root, rename, configuration instanceof Configuration config ? config.getCompatibilityMode()
            : (CompatibilityMode)MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE.getDefaultValue());
    }

    /** The destination's mode selects fixed fields; both spellings are reserved in either script variant. */
    public static void check(String sourceFqn, EObject root, PrefixRename rename, CompatibilityMode targetMode)
    {
        Map<EObject, Map<String, String>> scopes = new IdentityHashMap<>();
        Map<EObject, Set<String>> fixed = new IdentityHashMap<>();
        for (EObject node : MetadataClonePlan.graph(root).values())
        {
            EObject owner = node.eContainer();
            EStructuralFeature identity = identityOf(node, owner, root);
            String name = identity == null ? null : node.eGet(identity).toString();
            if (name == null || name.isEmpty())
            {
                continue;
            }
            String renamed = MetadataCloneIdentity.renamed(identity, name, rename);
            String scope = node.eContainmentFeature().getName();
            if (node instanceof FormItem)
            {
                owner = formOf(owner);
                scope = "form items";
                requireNotFormName(sourceFqn, scope, name, renamed, rename);
            }
            else if (node instanceof PredefinedItem)
            {
                owner = predefinedRootOwnerOf(owner);
                scope = "predefined items";
            }
            else if (owner instanceof FieldSource && FIELDS.contains(scope))
            {
                // FieldSourceValidator + BasicRegisterChildrenUniqNameValidator merge these collections.
                requireNoFixedField(sourceFqn, owner, fixed, targetMode, name, renamed, rename);
                scope = "fields";
            }
            // UniqueNameValidator: every other name is local to the owner's collection (forms, commands,
            // templates, enum values, tabular-section attributes, form attributes/parameters/columns).
            String previous = scopes.computeIfAbsent(owner, ignored -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER))
                .put(scope + ":" + renamed, name);
            if (previous != null)
            {
                throw collision(sourceFqn, scope, previous, name, renamed, rename);
            }
        }
    }

    /** The renamed identity of a contained, non-root node, or {@code null} when it has none. */
    private static EStructuralFeature identityOf(EObject node, EObject owner, EObject root)
    {
        return owner == null || node == root || node.eContainmentFeature() == null ? null : renamedIdentity(node);
    }

    /** NameUniquenessChecks/LowerCaseNamesCollector: all nested items of one form. */
    private static EObject formOf(EObject owner)
    {
        EObject form = owner;
        while (form.eContainer() != null && !(form instanceof Form))
        {
            form = form.eContainer();
        }
        return form;
    }

    private static void requireNotFormName(String sourceFqn, String scope, String name, String renamed,
        PrefixRename rename)
    {
        if ("Form".equalsIgnoreCase(renamed) || "Форма".equalsIgnoreCase(renamed))
        {
            throw collision(sourceFqn, scope, "Form/Форма", name, renamed, rename);
        }
    }

    /** PredefinedItemNameValidator walks every descendant of the predefined root. */
    private static EObject predefinedRootOwnerOf(EObject owner)
    {
        EObject result = owner;
        while (result instanceof PredefinedItem)
        {
            result = result.eContainer();
        }
        return result;
    }

    /** A field must not take the name of one of the owner's EDT fixed fields. */
    private static void requireNoFixedField(String sourceFqn, EObject owner, Map<EObject, Set<String>> fixed,
        CompatibilityMode targetMode, String name, String renamed, PrefixRename rename)
    {
        if (owner instanceof MdObject md
            && fixed.computeIfAbsent(owner, ignored -> fixedNames(md, targetMode))
                .contains(renamed))
        {
            throw collision(sourceFqn, "fields", "EDT fixed field", name, renamed, rename);
        }
    }

    /** The feature that names a contained node and changes with the rename, or {@code null} when none does. */
    private static EStructuralFeature renamedIdentity(EObject node)
    {
        EStructuralFeature identity = node.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (!(identity instanceof EAttribute))
        {
            identity = MetadataCloneIdentity.feature(node.eContainmentFeature());
        }
        if (identity == null || identity.isMany() || identity.isTransient() || identity.isDerived()
            || node.eGet(identity) == null)
        {
            return null;
        }
        if (identity instanceof EAttribute attribute && identity != MdClassPackage.Literals.MD_OBJECT__NAME
            && !NativeMetadataClone.renamesStrings(attribute))
        {
            // Excluded map keys (language codes, property keys) never change and cannot acquire a collision.
            return null;
        }
        return identity;
    }

    private static Set<String> fixedNames(MdObject owner, CompatibilityMode mode)
    {
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (var field : new FixedFieldDescriptorProvider().getFixedFields(owner, mode))
        {
            // EDT com._1c.g5.v8.dt.metadata.mdclass.impl.FieldSourceValidator
            // #filterMdObjectsWithFixedFieldName compares getName() AND getNameRu() with equalsIgnoreCase,
            // without consulting ScriptVariant.
            names.add(field.getName());
            if (field.getNameRu() != null)
            {
                names.add(field.getNameRu());
            }
        }
        return names;
    }

    private static MetadataClonePlan.Refusal collision(String fqn, String scope, String previous, String name,
        String renamed, PrefixRename rename)
    {
        return new MetadataClonePlan.Refusal(fqn + ": " + scope + " names " + previous + " and " + name
            + " would both be named " + renamed + ". Rename one of them in the source"
            + (rename.active() ? ", or choose another toPrefix." : ", then preview again."));
    }
}
