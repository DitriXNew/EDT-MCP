/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Qualifiers;

/** Reads the base model in its own transaction and compares the detached results. */
final class AdoptedBaseReads
{
    private AdoptedBaseReads()
    {
    }

    /**
     * The refusal of a planned write whose base value is not the one its plan was built from - read again
     * right before the write ({@link com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routing#baseChangedRefusal}); {@code null} when it is the same. The same
     * means the same types (by name, and whether each is a type set) with the same qualifiers; the order of the
     * types is not compared, as it carries no meaning (see {@link AdoptedSourceWrite#composeSource}).
     */
    static String baseChanged(BaseRead planned, BaseRead now, String property, String fqn, String base)
    {
        String unreadable = AdoptedWriteRefusals.baseRefusal(now, property, fqn, base);
        if (unreadable != null)
        {
            return unreadable;
        }
        if (sameTypes(planned, now) && planned.qualifiers.equals(now.qualifiers))
        {
            return null;
        }
        String what;
        if (sameTypes(planned, now))
        {
            what = "the same types with other qualifiers"; //$NON-NLS-1$
        }
        else if (new LinkedHashSet<>(planned.typeNames).equals(new LinkedHashSet<>(now.typeNames)))
        {
            what = "the same type names, one of them now a type set or no longer one"; //$NON-NLS-1$
        }
        else
        {
            what = AdoptedTypeNotes.listOrNone(planned.typeNames) + " when the call was checked, " + AdoptedTypeNotes.listOrNone(now.typeNames) //$NON-NLS-1$
                + " now"; //$NON-NLS-1$
        }
        return "'" + property + "' of " + fqn + " was not written: the base configuration" + AdoptedWriteRefusals.named(base) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + " changed the base value of '" + property + "' while the call waited (" + what + "), and the " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + "base value decides what the extension writes; retry the call." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
    }

    static boolean sameTypes(BaseRead a, BaseRead b)
    {
        return AdoptedTypes.typeKeys(a).equals(AdoptedTypes.typeKeys(b));
    }

    static BaseRead readBase(IProject extensionProject, MdObject adopted, EStructuralFeature feature)
    {
        BaseValue<BaseRead> base = readBaseValue(extensionProject, adopted,
            source -> snapshotType((TypeDescription)source.eGet(feature)));
        return resultOf(base);
    }

    private static BaseRead resultOf(BaseValue<BaseRead> base)
    {
        return base.status() == BaseRead.Status.FOUND ? base.value()
            : new BaseRead(base.status(), base.detail(), List.of(), List.of(), Qualifiers.NONE);
    }

    /**
     * Reads the base value of an adopted object's property in a read transaction on the BASE project's model
     * ({@code baseModel}): EDT's adopter finds the base object, and only its type names, type-set flags and
     * qualifier values leave the transaction. Package-visible: a test pins that the read runs in a read task
     * of that model.
     *
     * @param baseModel the base project's model
     * @param adopter EDT's adopter
     * @param adopted the adopted object
     * @param feature the native feature
     * @return the read; never {@code null}
     */
    static BaseRead readBase(IBmModel baseModel, IModelObjectAdopter adopter, MdObject adopted,
        EStructuralFeature feature)
    {
        BaseValue<BaseRead> base = readBaseValue(baseModel, adopter, adopted,
            source -> snapshotType((TypeDescription)source.eGet(feature)));
        return resultOf(base);
    }

    static BaseRead snapshotType(TypeDescription value)
    {
        List<String> names = new ArrayList<>();
        List<Boolean> sets = new ArrayList<>();
        if (value != null)
        {
            for (TypeItem item : value.getTypes())
            {
                String name = AdoptedTypes.typeName(item);
                if (name == null)
                {
                    return BaseRead.unavailable("a type's name cannot be read");
                }
                names.add(name);
                sets.add(item instanceof TypeSet);
            }
        }
        return BaseRead.found(names, sets, Qualifiers.of(value));
    }

    static <T> BaseValue<T> readBaseValue(IProject project, MdObject adopted, Function<EObject, T> snapshot)
    {
        IProject base = ExtensionOriginUtils.resolveBaseProject(project);
        BmModelResolver.Resolution model = base == null ? null : BmModelResolver.resolve(base);
        if (model == null || !model.isAvailable())
        {
            return new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null);
        }
        IModelObjectAdopter adopter = ExtensionServices.modelObjectAdopter();
        if (adopter == null)
        {
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, "EDT's IModelObjectAdopter service is unavailable", null);
        }
        return readBaseValue(model.getModel(), adopter, adopted, snapshot);
    }

    static <T> BaseValue<T> readBaseValue(IBmModel baseModel, IModelObjectAdopter adopter,
        MdObject adopted, Function<EObject, T> snapshot)
    {
        try
        {
            return BmTransactions.read(baseModel, "Read the base value of an adopted object", (tx, monitor) -> //$NON-NLS-1$
            {
                EObject source = adopter.getSource(adopted);
                if (source == null)
                {
                    return new BaseValue<>(BaseRead.Status.NOT_FOUND, null, null);
                }
                EObject base = source;
                if (source.eIsProxy())
                {
                    base = (EObject)tx.getObjectByUri(EcoreUtil.getURI(source));
                }
                else if (source instanceof IBmObject)
                {
                    base = (EObject)tx.getObjectById(((IBmObject)source).bmGetId());
                }
                if (base == null || base.eIsProxy())
                {
                    return new BaseValue<>(BaseRead.Status.NOT_FOUND, null, null);
                }
                return new BaseValue<>(BaseRead.Status.FOUND, null, snapshot.apply(base));
            });
        }
        catch (RuntimeException e)
        {
            Log.error("Error reading the base value of an adopted object", e); //$NON-NLS-1$
            return new BaseValue<>(BaseRead.Status.UNAVAILABLE, describe(e), null);
        }
    }

    /**
     * What failed, for a refusal: the message of {@code e}, else the first message down its cause chain, else
     * the class of {@code e}. The walk is bounded - a cause chain can loop - so a refusal never hangs on one.
     *
     * @param e the failure
     * @return a non-empty description
     */
    static String describe(Throwable e)
    {
        Throwable t = e;
        for (int depth = 0; t != null && depth < 16; depth++, t = t.getCause())
        {
            String message = t.getMessage();
            if (message != null && !message.isBlank())
            {
                return message;
            }
        }
        return e.getClass().getSimpleName();
    }
}
