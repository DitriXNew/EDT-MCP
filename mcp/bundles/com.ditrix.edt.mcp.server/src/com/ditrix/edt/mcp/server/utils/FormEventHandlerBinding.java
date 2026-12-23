/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Validates call types and duplicate bindings before attaching an event handler. */
final class FormEventHandlerBinding
{
    private FormEventHandlerBinding()
    {
    }

    /**
     * The {@code form:EventHandlerExtension} EClass (subtype of {@code EventHandler}, same EPackage) a
     * configuration EXTENSION uses to intercept a base element's event with a {@code callType}. Resolved
     * reflectively from the form EPackage - no {@code com._1c.g5.v8.dt.form.model} compile import.
     */
    private static final String ECLASS_EVENT_HANDLER_EXTENSION = "EventHandlerExtension"; //$NON-NLS-1$

    /**
     * {@link #bindEventHandler(EObject, EStructuralFeature, EObject, FormHandlerWriter.HandlerSpec, String[], String)}
     * without the handler's FQN: a refused duplicate then names "this same handler FQN" as the
     * address of its route. Package-visible for the headless unit test.
     */
    static String bindEventHandler(EObject container, EStructuralFeature handlersFeat, EObject matched, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        String eventName, String procName, String callType, String[] createdKind)
    {
        return bindEventHandler(container, handlersFeat, matched,
            new FormHandlerWriter.HandlerSpec(eventName, procName, callType), createdKind, null);
    }

    /**
     * Binds the already-resolved {@code matched} event to {@code container}: creates a base
     * {@code EventHandler} or, when {@code callType} is non-blank, a {@code form:EventHandlerExtension}
     * carrying that call type; sets {@code name}/{@code event}[/{@code callType}]; and appends it to the
     * {@code handlers} list. Duplicate rule: the base path keeps one handler per event; an extension
     * handler COEXISTS with the base handler and with other-call-type extension handlers, so only a
     * same-(event, callType) extension handler is a real duplicate. A wrong call type fails loudly (the
     * extension handler is never produced with an unset {@code callType}). Reflective throughout - no
     * {@code com._1c.g5.v8.dt.form.model} import. Package-visible for the headless unit test (the
     * model-dependent event resolution above is exercised by the e2e suite / live verification).
     *
     * @param handler the event name, the procedure name ({@code null}/empty: the event name) and the call type
     * @param handlerFqn the handler FQN the caller addressed, or {@code null}: a refused base
     *     duplicate names it as the address of the route that changes the binding (issue #628)
     * @return {@code null} on success, or a human-readable error message
     */
    static String bindEventHandler(EObject container, EStructuralFeature handlersFeat, EObject matched,
        FormHandlerWriter.HandlerSpec handler, String[] createdKind, String handlerFqn)
    {
        String eventName = handler.eventName();
        String callType = handler.callType();
        final boolean extension = callType != null && !callType.trim().isEmpty();
        EClass baseEhType = ((EReference)handlersFeat).getEReferenceType();
        if (baseEhType == null || baseEhType.getEPackage() == null)
        {
            throw FormModelAccess.modelLacks("Cannot create an event handler for this form model."); //$NON-NLS-1$
        }
        // Resolve the extension type and call-type literal UP FRONT - a wrong literal must fail loudly,
        // never silently produce an extension handler whose callType is left unset.
        EClass ehType = baseEhType;
        EEnumLiteral callTypeLiteral = null;
        if (extension)
        {
            EClassifier extClassifier =
                baseEhType.getEPackage().getEClassifier(ECLASS_EVENT_HANDLER_EXTENSION);
            if (!(extClassifier instanceof EClass))
            {
                throw FormModelAccess.modelLacks("This form model has no '" + ECLASS_EVENT_HANDLER_EXTENSION //$NON-NLS-1$
                    + "' type; extension event interception is not available here."); //$NON-NLS-1$
            }
            ehType = (EClass)extClassifier;
            callTypeLiteral = FormEventCallType.resolveEventCallType(ehType, callType);
            if (callTypeLiteral == null)
            {
                return "Invalid callType '" + callType + "' for a form event. Use Before, After or " //$NON-NLS-1$ //$NON-NLS-2$
                    + "Instead (ChangeAndValidate is for method interception, not events)."; //$NON-NLS-1$
            }
        }
        String duplicate = duplicateError(container, matched, eventName, handlerFqn, extension, callType, callTypeLiteral);
        if (duplicate != null)
        {
            return duplicate;
        }
        return attachHandler(container, matched, ehType, handler, extension, callTypeLiteral, createdKind);
    }

    private static String duplicateError(EObject container, EObject matched, String eventName,
        String handlerFqn, boolean extension, String callType, EEnumLiteral callTypeLiteral)
    {
        // Duplicate guard. Base path keeps the original "one BASE handler per event" rule. Extension
        // path lets the extension handler COEXIST with the base handler and with other-call-type // NOSONAR explanatory comment, not commented-out code
        // extension handlers; only a same-(event, callType) EventHandlerExtension is a real duplicate.
        List<String> matchedSpellings = FormEventBinding.eventSpellings(matched);
        for (EObject existing : FormHandlerContainers.handlersAroundContainer(container))
        {
            if (!FormEventBinding.boundToSameEvent(existing, matched, matchedSpellings))
            {
                continue;
            }
            boolean existingIsExtension =
                ECLASS_EVENT_HANDLER_EXTENSION.equals(existing.eClass().getName());
            if (!extension)
            {
                // Coexistence works in BOTH orders: an extension handler intercepts the base one,
                // so finding it says nothing about whether the base handler is already there.
                if (!existingIsExtension)
                {
                    return FormHandlerRefusals.eventHandlerExistsRefusal(container, existing, eventName, handlerFqn);
                }
            }
            else if (existingIsExtension && callTypeLiteral.getName().equals(FormEventCallType.callTypeNameOf(existing)))
            {
                return "An extension event handler for '" + eventName + "' with call type '" //$NON-NLS-1$ //$NON-NLS-2$
                    + callType + "' already exists on this element."; //$NON-NLS-1$
            }
        }
        return null;
    }

    private static String attachHandler(EObject container, EObject matched, EClass ehType,
        FormHandlerWriter.HandlerSpec spec, boolean extension, EEnumLiteral callTypeLiteral, String[] createdKind)
    {
        String procName = spec.procName();
        EObject handler = ehType.getEPackage().getEFactoryInstance().create(ehType);
        FormModelValues.setStringFeature(handler, FEATURE_NAME, (procName == null || procName.isEmpty()) ? spec.eventName() : procName);
        EStructuralFeature eventFeat = ehType.getEStructuralFeature(FEATURE_EVENT);
        if (eventFeat != null)
        {
            handler.eSet(eventFeat, matched);
        }
        if (extension)
        {
            EStructuralFeature ctFeat = handler.eClass().getEStructuralFeature(FEATURE_CALL_TYPE);
            if (ctFeat == null)
            {
                throw FormModelAccess.modelLacks("The form model's EventHandlerExtension has no 'callType' attribute."); //$NON-NLS-1$
            }
            handler.eSet(ctFeat, callTypeLiteral.getInstance());
        }
        FormModelAccess.addToList(container, KEY_HANDLERS, handler);
        FormModelValues.recordKind(handler, createdKind);
        return null;
    }
}
