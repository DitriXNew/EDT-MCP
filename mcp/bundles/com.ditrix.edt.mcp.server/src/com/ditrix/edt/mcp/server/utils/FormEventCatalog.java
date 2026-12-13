/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormPlatformTypes.PLATFORM_TYPE_BY_ECLASS;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** Collects published events and their binding owners from the item and its extension data. */
public final class FormEventCatalog
{
    private FormEventCatalog()
    {
    }

    static String eventNameOf(EObject event, boolean russian)
    {
        return FormModelValues.stringFeature(event, russian ? FEATURE_NAME_RU : FEATURE_NAME);
    }

    /**
     * The English event names the platform publishes for {@code container}. Empty means "publishes
     * nothing", "cannot tell", or "the union could not be fully resolved"; none may accuse.
     */
    public static List<String> availableEventNames(EObject container, Version version)
    {
        if (!FormPairingRules.publishesKnownEventSet(container))
        {
            return Collections.emptyList();
        }
        EventUnion union = availableEvents(container, version);
        if (!union.complete())
        {
            return Collections.emptyList();
        }
        List<String> names = new ArrayList<>();
        for (AvailableEvent available : union.events())
        {
            String name = eventNameOf(available.event, false);
            if (name != null && !name.isEmpty())
            {
                names.add(name);
            }
        }
        return names;
    }

    /**
     * The available platform events for a form element (the form root OR a form item), replicating
     * {@code FormItemInformationService.getAllowedEvents}'s pure-model logic (no form-service
     * dependency): the union of the events of the element's platform BASE type and, when present, its
     * {@code extInfo} SUB-type. The base/ext type name comes from {@link FormPlatformTypes#PLATFORM_TYPE_BY_ECLASS}
     * (the same mapping the platform's {@code BASE_TYPES_OF_FORM_ITEMS_AND_EXT} holds); each name is
     * resolved to its {@code Type} via {@link IEObjectProvider} and its {@code events} collected.
     * <p>Unioning the ext-info type matters for items: e.g. an input field's {@code OnChange} lives on
     * {@code FormFieldExtensionForATextBox} (its {@code InputFieldExtInfo}), not on the bare
     * {@code FormField} base type.</p>
     *
     * <p>Each event is paired with the object that OWNS its handler list. For an item that is the
     * item itself, but a form root's {@code extInfo} is an {@code EventHandlerContainer} of its own
     * and the events it publishes bind INSIDE it - that is where EDT puts a record form's
     * {@code BeforeWriteAtServer} (issue #592, and {@code EventHandlerCollectionModel} does the same
     * split). Item ext-infos hold handler lists too, so an ext-info event binds inside the ext-info -
     * for a Group or a Decoration, which hold no list of their own, that is the only place.</p>
     *
     * <p>The union is incomplete when a non-null mapped type cannot be resolved. Validators then
     * receive no union, while writer callers retain the successfully resolved events.</p>
     */
    static EventUnion availableEvents(EObject element, Version version)
    {
        if (version == null)
        {
            return new EventUnion(Collections.emptyList(), false);
        }
        IEObjectProvider provider =
            IEObjectProvider.Registry.INSTANCE.get(McorePackage.Literals.TYPE_ITEM, version);
        if (provider == null)
        {
            return new EventUnion(Collections.emptyList(), false);
        }
        // Like EDT's EventHandlerCollectionModel, the element's own type offers events only when the
        // element can hold their bindings; a Group's or a Decoration's events come from its ext-info.
        List<EObject> base = new ArrayList<>();
        boolean complete = !FormHandlerContainers.holdsHandlerList(element) || addTypeEvents(provider, element,
            PLATFORM_TYPE_BY_ECLASS.get(element.eClass().getName()), base);
        List<AvailableEvent> events = new ArrayList<>();
        for (EObject event : base)
        {
            events.add(new AvailableEvent(event, element));
        }
        EObject ext = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        if (ext == null)
        {
            return new EventUnion(events, complete);
        }
        List<EObject> extEvents = new ArrayList<>();
        complete &= addTypeEvents(provider, element,
            PLATFORM_TYPE_BY_ECLASS.get(ext.eClass().getName()), extEvents);
        EObject extOwner = FormHandlerContainers.holdsHandlerList(ext) ? ext : element;
        for (EObject event : extEvents)
        {
            events.add(new AvailableEvent(event, extOwner));
        }
        return new EventUnion(events, complete);
    }

    /** The successfully resolved events and whether every non-null mapped type resolved. */
    record EventUnion(List<AvailableEvent> events, boolean complete)
    {
    }

    /** An available form event and the object whose {@code handlers} list its binding belongs in. */
    static final class AvailableEvent
    {
        final EObject event;
        final EObject owner;

        AvailableEvent(EObject event, EObject owner)
        {
            this.event = event;
            this.owner = owner;
        }
    }

    /** Resolves a mapped type and appends its events; null means the platform publishes no type. */
    @SuppressWarnings("unchecked")
    private static boolean addTypeEvents(IEObjectProvider provider, EObject context, String typeName,
        List<EObject> accumulator)
    {
        if (typeName == null)
        {
            return true;
        }
        EObject type = resolveTypeName(provider, context, typeName);
        if (type == null)
        {
            return false;
        }
        EStructuralFeature eventsFeat = type.eClass().getEStructuralFeature("events"); //$NON-NLS-1$
        Object value = eventsFeat != null ? type.eGet(eventsFeat) : null;
        if (!(value instanceof List<?>))
        {
            return false; // a resolved type without an events list is the model's shape, not "none"
        }
        accumulator.addAll((List<EObject>)value);
        return true;
    }

    /**
     * Resolves a platform type by name, swapping {@code ManagedForm} &harr; {@code ClientApplication
     * Form} the way the platform does (the managed form's type is {@code ClientApplicationForm} on
     * modern platforms and {@code ManagedForm} on legacy ones).
     */
    private static EObject resolveTypeName(IEObjectProvider provider, EObject context, String typeName)
    {
        if (typeName == null)
        {
            return null;
        }
        EObject type = resolveType(provider, context, typeName);
        if (type == null && TYPE_MANAGED_FORM.equals(typeName))
        {
            type = resolveType(provider, context, "ClientApplicationForm"); //$NON-NLS-1$
        }
        else if (type == null && "ClientApplicationForm".equals(typeName)) //$NON-NLS-1$
        {
            type = resolveType(provider, context, TYPE_MANAGED_FORM);
        }
        return type;
    }

    static EObject resolveType(IEObjectProvider provider, EObject context, String typeName)
    {
        try
        {
            // createProxy THROWS for a name the provider does not know (it does not return null), so
            // an unknown legacy/modern type name must not abort the lookup - we try the alternative.
            EObject proxy = provider.createProxy(typeName);
            if (proxy == null)
            {
                return null;
            }
            EObject resolved = EcoreUtil.resolve(proxy, context);
            return (resolved == null || resolved.eIsProxy()) ? null : resolved;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
