/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.move;

import static com.ditrix.edt.mcp.server.utils.BslSourceLocations.getStartLine;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.resource.XtextResource;

import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.EventHandlerStatement;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.ModuleType;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Variable;
import com._1c.g5.v8.dt.bsl.scoping.BslScopeProvider;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com.ditrix.edt.mcp.server.tools.hierarchy.CandidateModules;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Match;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.ResolvedCall;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Target;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText.OffsetText;
import com.ditrix.edt.mcp.server.utils.BslScopeCaches;
import com.ditrix.edt.mcp.server.utils.InterceptionUtils;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * One plan, in source / target / caller order. Only detached declaration identities and names
 * survive the read of a module. The text prefilter does not decide which occurrences to edit.
 */
final class MoveCalls
{
    /** UTF-16 offsets in saved text without a BOM. An edit required inside the copy cannot be disabled. */
    record Edit(int offset, int end, String replacement, String method, int line, String oldText,
        String newText, boolean mandatory) { }
    record Note(int line, String method, String reason, boolean blocking) { }
    record Result(List<Edit> edits, List<Note> notes, boolean complete) { }

    private final String fromName;
    private final String toName;
    private final String sourcePath;
    private final String targetPath;
    private final boolean callersOnly;
    private final Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Target> declarations = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, String> externalCalls = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, String> incomingNames = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final BslCallTargetResolver resolver;
    private final Environments callable;

    MoveCalls(MoveScope scope, List<String> methodNames, boolean callersOnly)
    {
        this(scope.fromName(), scope.toName(), methodNames, callersOnly, new BslCallTargetResolver(),
            scope.callableEnvironments());
    }

    MoveCalls(String fromName, String toName, List<String> methodNames, boolean callersOnly,
        BslCallTargetResolver resolver)
    {
        this(fromName, toName, methodNames, callersOnly, resolver, Environments.ALL);
    }

    private MoveCalls(String fromName, String toName, List<String> methodNames, boolean callersOnly,
        BslCallTargetResolver resolver, Environments callable)
    {
        this.callable = callable;
        this.fromName = fromName;
        this.toName = toName;
        this.sourcePath = commonModulePath(fromName);
        this.targetPath = commonModulePath(toName);
        this.callersOnly = callersOnly;
        this.resolver = resolver;
        names.addAll(methodNames);
        names.forEach(name -> incomingNames.put(name, name));
        if (callersOnly)
        {
            // A deleted declaration has no URI. A stale fragment could already denote another method.
            for (String name : names)
            {
                declarations.put(name, new Target(null, name, sourcePath, true));
            }
        }
    }

    private static String commonModulePath(String name)
    {
        return BslModuleAddress.sourcePathOf(List.of("CommonModule", name), BslModuleAddress.Kind.MODULE); //$NON-NLS-1$
    }

    Result analyze(IFile file, String text, boolean source, boolean target, BooleanSupplier expired)
    {
        if (expired.getAsBoolean())
        {
            return incomplete("The call scan expired. Preview again."); //$NON-NLS-1$
        }
        if (text.isBlank() && !(source && !callersOnly) && !(target && callersOnly))
        {
            return new Result(List.of(), List.of(), true);
        }
        String path = BslModuleFiles.sourceRelativePath(file);
        return ReadToolExecution.parseOnHost(file.getProject(), "Resolve BSL calls for method move", () -> { //$NON-NLS-1$
            if (expired.getAsBoolean() || !file.getProject().exists())
            {
                return incomplete("The project is unavailable or the scan expired. Preview again."); //$NON-NLS-1$
            }
            // BmAwareResourceSetProvider allocates a fresh set for each load. Release linked modules
            // and EDT's scopes before scanning the next file, including on a refusal or cancellation.
            Module module = BslModuleModels.loadModuleForIndex(file);
            if (module == null || !(module.eResource() instanceof XtextResource resource))
            {
                return incomplete("Cannot load this BSL module. Refresh the project and preview again."); //$NON-NLS-1$
            }
            var resources = resource.getResourceSet();
            try
            {
                if (BslScopeCaches.isLinkedWithoutIndex(resource))
                {
                    return incomplete("EDT linked this module without a code index. Refresh and preview again."); //$NON-NLS-1$
                }
                return inspect(module, path, text, source, target, expired);
            }
            finally
            {
                CandidateModules.unloadWalkResources(resources, Set.of());
            }
        });
    }

    /** The parser's root includes the BOM on some loads. No line-ending normalization is safe here. */
    Result inspect(Module module, String path, String text, boolean source, boolean target, BooleanSupplier expired)
    {
        var node = module == null ? null : NodeModelUtils.getNode(module);
        if (node == null || BslMethodRecovery.isParseUnverified(module.eResource()))
        {
            return incomplete("EDT could not parse the full module. Check get_project_errors and preview again."); //$NON-NLS-1$
        }
        String parsed = node.getRootNode().getText();
        int shift = parsed.length() - text.length();
        if (!(shift == 0 || (shift == 1 && parsed.charAt(0) == '\uFEFF')) || !parsed.endsWith(text))
        {
            return incomplete("The BSL model differs from saved text. Refresh the module and preview again."); //$NON-NLS-1$
        }
        var result = new MoveOccurrences(new OffsetText(text, shift));
        boolean sourceOwner = source || sourcePath.equalsIgnoreCase(path);
        boolean targetOwner = target || targetPath.equalsIgnoreCase(path);
        if (sourceOwner || targetOwner)
        {
            checkDeclarations(module, source, target, sourceOwner, result);
            if (sourceOwner && !source)
            {
                checkInterceptors(module, result);
            }
        }
        result.textOnly(names, expired);
        var scan = new Scan(module, source, sourceOwner, targetOwner, result, expired);
        for (var contents = module.eAllContents(); contents.hasNext();)
        {
            if (result.overflow())
            {
                return result.result();
            }
            if (expired.getAsBoolean())
            {
                return incomplete("The call scan is incomplete for this module. Preview again."); //$NON-NLS-1$
            }
            scan.visit(contents.next());
        }
        return expired.getAsBoolean() ? incomplete("The call scan expired. Preview again.") : result.result(); //$NON-NLS-1$
    }

    private static Result incomplete(String reason)
    {
        return new Result(List.of(), List.of(new Note(0, "", reason, true)), false); //$NON-NLS-1$
    }

    private void checkDeclarations(Module module, boolean source, boolean target, boolean sourceOwner,
        MoveOccurrences result)
    {
        boolean needsExports = callersOnly ? target : source;
        for (String name : names)
        {
            Method method = BslMethodDescription.findMethod(module, name);
            if (needsExports)
            {
                if (method == null || !method.isExport())
                {
                    result.note(getStartLine(method), name, "An exported declaration is required here.", true); //$NON-NLS-1$
                }
                else if (source)
                {
                    declarations.put(name, new Target(EcoreUtil.getURI(method), name, sourcePath, true));
                }
            }
            else if (method != null)
            {
                result.note(getStartLine(method), name, sourceOwner
                    ? "The source or its extension still declares the method." //$NON-NLS-1$
                    : "The target or its extension already declares the method.", true); //$NON-NLS-1$
            }
        }
        if (!sourceOwner && !callersOnly)
        {
            module.allDeclareStatements().forEach(declaration ->
                declaration.getVariables().forEach(variable -> checkCapture(variable, result)));
            module.getImplicitVariables().forEach(variable -> checkCapture(variable, result));
            for (Method method : module.allMethods())
            {
                String moved = externalCalls.get(method.getName());
                if (moved != null)
                {
                    result.note(getStartLine(method), moved,
                        "This target declaration would capture an unqualified call in the moved body.", true); //$NON-NLS-1$
                }
            }
        }
    }

    private void checkCapture(Variable variable, MoveOccurrences result)
    {
        String moved = incomingNames.get(variable.getName());
        if (moved != null)
        {
            result.note(getStartLine(variable), moved,
                "A target variable would capture a name in the moved code. Rename it first.", true); //$NON-NLS-1$
        }
    }

    private void checkInterceptors(Module module, MoveOccurrences result)
    {
        for (Method method : module.allMethods())
        {
            for (var pragma : method.getPragmas())
            {
                String intercepted = InterceptionUtils.interceptedName(pragma);
                if (intercepted != null && names.contains(intercepted))
                {
                    result.note(getStartLine(pragma), intercepted,
                        "This extension intercepts the source method. Migrate the interceptor first.", true); //$NON-NLS-1$
                }
            }
        }
    }

    /** Scoped to the candidate's BM read. A moved body is interpreted in its old scope before the copy. */
    private final class Scan
    {
        private final Module module;
        private final Map<Method, Set<String>> contextShadows = new IdentityHashMap<>();
        private final boolean source;
        private final boolean sourceOwner;
        private final boolean receivingDeclarations;
        private final MoveOccurrences result;
        private final BooleanSupplier expired;
        private final Set<String> moduleVariables = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private final Map<String, Method> helpers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private final Set<String> ambiguous = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

        Scan(Module module, boolean source, boolean sourceOwner, boolean targetOwner, MoveOccurrences result,
            BooleanSupplier expired)
        {
            this.module = module;
            this.source = source && !callersOnly;
            this.sourceOwner = sourceOwner;
            this.receivingDeclarations = targetOwner && !callersOnly;
            this.result = result;
            this.expired = expired;
            if (this.source)
            {
                for (Method method : module.allMethods())
                {
                    if (helpers.putIfAbsent(method.getName(), method) != null)
                    {
                        ambiguous.add(method.getName());
                    }
                }
                module.allDeclareStatements().forEach(declaration ->
                    declaration.getVariables().forEach(variable -> moduleVariables.add(variable.getName())));
                module.getImplicitVariables().forEach(variable -> moduleVariables.add(variable.getName()));
            }
        }

        void visit(EObject element)
        {
            if (element instanceof EventHandlerStatement handler
                && handler.getHandlerExpression() instanceof FeatureAccess access && names.contains(access.getName()))
            {
                result.note(getStartLine(access), access.getName(),
                    "Event handler reference. Check the binding manually.", false); //$NON-NLS-1$
            }
            else if (element instanceof Invocation call && call.getMethodAccess() != null)
            {
                FeatureAccess access = call.getMethodAccess();
                Method moving = movedBody(call);
                if (names.contains(access.getName()))
                {
                    selectedCall(call, access, moving != null);
                }
                else if (moving != null && access instanceof StaticFeatureAccess)
                {
                    dependency(call, moving, access);
                }
            }
            else if (source && element instanceof StaticFeatureAccess access
                && !(access.eContainer() instanceof Invocation call && call.getMethodAccess() == access))
            {
                Method moving = movedBody(access);
                if (moving != null && !ResolvedCall.declaresLocal(moving, access))
                {
                    incomingNames.putIfAbsent(access.getName(), moving.getName());
                    if (moduleVariables.contains(access.getName()))
                    {
                        result.note(getStartLine(access), moving.getName(),
                            "The moved body uses a source module variable. Pass its value explicitly first.", true); //$NON-NLS-1$
                    }
                }
            }
        }

        private Method movedBody(EObject at)
        {
            Method method = source ? EcoreUtil2.getContainerOfType(at, Method.class) : null;
            return method != null && names.contains(method.getName()) ? method : null;
        }

        private void dependency(Invocation call, Method moving, FeatureAccess access)
        {
            Method other = helpers.get(access.getName());
            if (other == null)
            {
                externalCalls.putIfAbsent(access.getName(), moving.getName());
            }
            else if (ambiguous.contains(access.getName()))
            {
                result.note(getStartLine(call), moving.getName(),
                    "The moved body calls a helper with multiple declarations. Resolve the dependency first.", true); //$NON-NLS-1$
            }
            else if (!other.isExport())
            {
                result.note(getStartLine(call), moving.getName(),
                    "The moved body calls a non-exported source method. Resolve the dependency first.", true); //$NON-NLS-1$
            }
            else
            {
                Target target = new Target(EcoreUtil.getURI(other), other.getName(), sourcePath, true);
                if (verified(call, target))
                {
                    qualify(call, null, fromName, true);
                }
            }
        }

        private void selectedCall(Invocation call, FeatureAccess access, boolean moving)
        {
            StaticFeatureAccess receiver = null;
            if (access instanceof DynamicFeatureAccess dynamic)
            {
                if (!(dynamic.getSource() instanceof StaticFeatureAccess owner)
                    || !fromName.equalsIgnoreCase(owner.getName()))
                {
                    result.note(getStartLine(call), access.getName(),
                        "Different or dynamic receiver. Check indirect calls manually.", false); //$NON-NLS-1$
                    return;
                }
                if (ResolvedCall.isShadowed(owner))
                {
                    if (ResolvedCall.ambiguousShadow(owner))
                    {
                        result.gap(getStartLine(call), access.getName(),
                            "The source qualifier may have different bindings across compilation branches. " //$NON-NLS-1$
                                + "Disambiguate the variable and preview again."); //$NON-NLS-1$
                    }
                    else
                    {
                        result.note(getStartLine(call), access.getName(),
                            "A variable or parameter shadows the source module.", false); //$NON-NLS-1$
                    }
                    return;
                }
                if (contextShadows(call, fromName))
                {
                    result.note(getStartLine(call), access.getName(),
                        "A context property shadows the source module. Check this receiver manually.", false); //$NON-NLS-1$
                    return;
                }
                receiver = owner;
            }
            else if (receivingDeclarations && access instanceof StaticFeatureAccess)
            {
                // A bare call already in the target can currently refer to a global export. Introducing a
                // local declaration with that name could change its binding, including in an adopted copy.
                result.note(getStartLine(call), access.getName(),
                    "The moved method could capture an existing unqualified call in the target. " //$NON-NLS-1$
                        + "Resolve that call explicitly before moving.", true); //$NON-NLS-1$
                return;
            }
            else if (!sourceOwner || moving)
            {
                // Both declarations travel together, including recursion. Outside this common module
                // a bare name refers to another method (global endpoints are refused by the planner).
                return;
            }
            Target target = declarations.get(access.getName());
            if (target != null && verified(call, target))
            {
                qualify(call, receiver, toName, moving);
            }
        }

        private boolean verified(Invocation call, Target target)
        {
            ResolvedCall resolved = resolver.resolve(call, expired);
            boolean deletedLocal = callersOnly && sourceOwner && target.uri() == null
                && resolved.missingLocalDeclaration();
            if (!deletedLocal && (resolved.match(target, sourceOwner) != Match.MATCH || resolved.ambiguousForEdit()))
            {
                result.gap(getStartLine(call), target.name(),
                    "EDT could not verify one call target. Check the binding and preview again."); //$NON-NLS-1$
                return false;
            }
            return true;
        }

        private void qualify(Invocation call, StaticFeatureAccess receiver, String newName, boolean mandatory)
        {
            var environment = BslCallTargetResolver.environmentOf(call.getMethodAccess());
            if (callable != Environments.ALL && (environment == null || environment.environments() == null
                || !callable.containsAll(environment.environments())))
            {
                result.note(getStartLine(call), call.getMethodAccess().getName(),
                    "The common module is unavailable in one or more compilation contexts of this call. "
                        + "Check the client, server and external connection flags or guard the call.", true);
                return;
            }
            if (contextShadows(call, newName))
            {
                result.note(getStartLine(call), call.getMethodAccess().getName(),
                    "A form or object property would shadow the new qualifier. Resolve the name conflict first.", true); //$NON-NLS-1$
                return;
            }
            if (ResolvedCall.variableInScope(call, newName))
            {
                result.note(getStartLine(call), call.getMethodAccess().getName(),
                    "A variable or parameter would shadow the new qualifier. Rename it first.", true); //$NON-NLS-1$
                return;
            }
            if (mandatory)
            {
                incomingNames.putIfAbsent(newName, movedBody(call).getName());
            }
            result.qualify(call.getMethodAccess(), receiver, newName, mandatory);
        }

        private boolean contextShadows(Invocation call, String qualifier)
        {
            if (module.getModuleType() != ModuleType.FORM_MODULE && module.getModuleType() != ModuleType.OBJECT_MODULE)
            {
                return false;
            }
            Method method = EcoreUtil2.getContainerOfType(call, Method.class);
            return contextShadows.computeIfAbsent(method, this::shadowedNames).contains(qualifier);
        }

        /**
         * EDT adds an object's properties above the global property scope, except in a context-free form
         * method. Ask those two scopes for the same name. Comparing just the spelling would also reject
         * the common module's own global property. Cache only within this module's read transaction.
         */
        private Set<String> shadowedNames(Method method)
        {
            var services = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(module.eResource().getURI());
            BslScopeProvider provider = services == null ? null : services.get(BslScopeProvider.class);
            if (provider == null)
            {
                throw Refusals.state("EDT cannot check the module context. Refresh the project and preview again."); //$NON-NLS-1$
            }
            var context = provider.getContextVariablesScope(module, method);
            var globals = provider.getScope(module, McorePackage.Literals.CONTEXT_DEF__PROPERTIES);
            Set<String> shadowed = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String name : List.of(fromName, toName))
            {
                QualifiedName key = QualifiedName.create(name);
                var visible = context.getSingleElement(key);
                var global = globals.getSingleElement(key);
                if (visible != null && (global == null || visible.getEObjectURI() == null
                    || !visible.getEObjectURI().equals(global.getEObjectURI())))
                {
                    shadowed.add(name);
                }
            }
            return shadowed;
        }
    }

}
