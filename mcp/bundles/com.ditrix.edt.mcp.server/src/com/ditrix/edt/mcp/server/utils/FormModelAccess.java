/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Creates form model objects and accesses their single and many-valued references. */
final class FormModelAccess
{
    private FormModelAccess()
    {
    }

    // ---- element factories (reflective, via the form EPackage) ----------------------------------

    /**
     * The form metamodel does not expose a classifier or feature this writer needs: one of OUR OWN
     * constants failed to resolve against the form EPackage. That is PLATFORM DRIFT, never caller
     * input, so it is raised UNMARKED and keeps its ERROR and its stack.
     * <p>
     * Raised rather than returned on purpose. These writers answer a caller REFUSAL with a message
     * string, and the calling tool marks whatever string comes back as a refusal; a model failure
     * travelling that same channel would be demoted along with them, which is the swallowed
     * API-change class a green suite hides. Raising separates the two at the point of detection
     * instead of guessing later from the text. The wording is unchanged, so the caller still sees
     * the same message via {@code unwrapCauseMessage}.
     *
     * @param message the existing wording
     * @return the exception to throw
     */
    static IllegalStateException modelLacks(String message)
    {
        return new IllegalStateException(message);
    }

    /** Creates an instance of a mono-typed collection's element EType (attributes / formCommands). */
    static EObject createFromFeatureType(EObject formModel, String featureName)
    {
        EStructuralFeature feature = formModel.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference))
        {
            return null;
        }
        EClass type = ((EReference)feature).getEReferenceType();
        if (type == null || type.getEPackage() == null)
        {
            return null;
        }
        return type.getEPackage().getEFactoryInstance().create(type);
    }

    /** Creates an instance of a concrete form classifier (FormGroup / Decoration) by name. */
    static EObject createFromClassifier(EObject formModel, String classifierName)
    {
        EClass itemClass = formEClass(formModel, classifierName);
        if (itemClass == null || itemClass.getEPackage() == null)
        {
            return null;
        }
        return itemClass.getEPackage().getEFactoryInstance().create(itemClass);
    }

    static EClass formEClass(EObject formModel, String classifierName)
    {
        EPackage pkg = formModel.eClass().getEPackage();
        if (pkg == null)
        {
            return null;
        }
        EClassifier classifier = pkg.getEClassifier(classifierName);
        return (classifier instanceof EClass) ? (EClass)classifier : null;
    }

    /** The value of a single-valued EReference, or {@code null} when absent/unset/not a reference. */
    static EObject singleReference(EObject owner, String featureName)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        Object value = owner.eGet(feature);
        return value instanceof EObject ? (EObject)value : null;
    }

    /** Sets a single-valued EReference by feature name; a no-op when the feature is absent / not a
     * single-valued reference or {@code value} is {@code null} (best-effort, like the other setters). */
    static void setSingleReference(EObject owner, String featureName, EObject value)
    {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature instanceof EReference && !feature.isMany() && value != null)
        {
            owner.eSet(feature, value);
        }
    }

    /**
     * Resolves a CONCRETE, instantiable EClass assignable to {@code abstractType} from that type's own
     * EPackage - the substitute the EFactory can create when the declared type is abstract. Returns the
     * first concrete subtype found, or {@code null} when the package declares none. Used to set an
     * {@code AdjustableBoolean} feature whose declared type is abstract at runtime. Issue #208 (round 2).
     */
    static EClass concreteSubtype(EClass abstractType)
    {
        for (EClassifier classifier : abstractType.getEPackage().getEClassifiers())
        {
            if (classifier instanceof EClass)
            {
                EClass candidate = (EClass)classifier;
                if (!candidate.isAbstract() && !candidate.isInterface()
                    && abstractType.isSuperTypeOf(candidate))
                {
                    return candidate;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static EList<EObject> referenceList(EObject owner, String featureName)
    {
        if (owner == null)
        {
            return org.eclipse.emf.common.util.ECollections.emptyEList();
        }
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(featureName);
        if (feature != null)
        {
            Object value = owner.eGet(feature);
            if (value instanceof EList<?>)
            {
                return (EList<EObject>)value;
            }
        }
        return org.eclipse.emf.common.util.ECollections.emptyEList();
    }

    @SuppressWarnings("unchecked")
    static void addToList(EObject container, String featureName, EObject element)
    {
        EStructuralFeature feature = container.eClass().getEStructuralFeature(featureName);
        if (!(feature instanceof EReference) || !feature.isMany())
        {
            throw new IllegalArgumentException("Form feature '" + featureName + "' is not a list"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        ((EList<EObject>)container.eGet(feature)).add(element);
    }
}
