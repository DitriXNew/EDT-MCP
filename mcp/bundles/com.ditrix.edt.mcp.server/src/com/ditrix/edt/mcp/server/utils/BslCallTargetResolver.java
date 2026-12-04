/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;

import com._1c.g5.v8.dt.bsl.model.BslContextDefMethod;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.IndexAccess;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.Variable;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.mcore.Environmental;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils.MetadataTypeInfo;

/**
 * Resolves one call once, then compares its source identities with any same-name targets.
 * All methods touching the AST must run inside the caller's existing BSL read boundary.
 * No model objects or resolution caches are retained between read slices.
 */
public final class BslCallTargetResolver
{
    /** A possible static target, a proven different target, or a semantic gap. */
    public enum Match { MATCH, NO_MATCH, UNRESOLVED }

    /** The exact BSL declaration, including its module kind and export visibility. */
    public record Target(URI uri, String name, String modulePath, boolean exported)
    {
        public Target
        {
            modulePath = BslModuleUtils.extractModulePath(uri.isPlatformResource()
                ? uri.toPlatformString(true) : modulePath.replace('\\', '/'));
        }
    }

    /** Injectable EDT boundary; used only for dynamic accesses without cached entries. */
    @FunctionalInterface
    public interface DynamicResolver
    {
        List<FeatureEntry> resolve(DynamicFeatureAccess access, BooleanSupplier expired);
    }

    private static final Set<MetadataTypeInfo> MANAGERS = EnumSet.of(
        MetadataTypeInfo.CATALOG, MetadataTypeInfo.DOCUMENT, MetadataTypeInfo.INFORMATION_REGISTER,
        MetadataTypeInfo.ACCUMULATION_REGISTER, MetadataTypeInfo.ACCOUNTING_REGISTER,
        MetadataTypeInfo.CALCULATION_REGISTER, MetadataTypeInfo.EXCHANGE_PLAN,
        MetadataTypeInfo.CHART_OF_ACCOUNTS, MetadataTypeInfo.CHART_OF_CHARACTERISTIC_TYPES,
        MetadataTypeInfo.CHART_OF_CALCULATION_TYPES, MetadataTypeInfo.BUSINESS_PROCESS, MetadataTypeInfo.TASK,
        MetadataTypeInfo.REPORT, MetadataTypeInfo.DATA_PROCESSOR, MetadataTypeInfo.ENUM, MetadataTypeInfo.CONSTANT,
        MetadataTypeInfo.DOCUMENT_JOURNAL, MetadataTypeInfo.FILTER_CRITERION);

    // The shared metadata catalogue lacks these plural BSL collection aliases.
    private static final Map<String, MetadataTypeInfo> EXTRA_COLLECTIONS = Map.of(
        "ПланыСчетов", MetadataTypeInfo.CHART_OF_ACCOUNTS, //$NON-NLS-1$
        "ПланыВидовХарактеристик", MetadataTypeInfo.CHART_OF_CHARACTERISTIC_TYPES, //$NON-NLS-1$
        "ПланыВидовРасчета", MetadataTypeInfo.CHART_OF_CALCULATION_TYPES, //$NON-NLS-1$
        "РегистрыБухгалтерии", MetadataTypeInfo.ACCOUNTING_REGISTER, //$NON-NLS-1$
        "РегистрыРасчета", MetadataTypeInfo.CALCULATION_REGISTER, //$NON-NLS-1$
        "ЖурналыДокументов", MetadataTypeInfo.DOCUMENT_JOURNAL, //$NON-NLS-1$
        "КритерииОтбора", MetadataTypeInfo.FILTER_CRITERION); //$NON-NLS-1$

    private final DynamicResolver dynamicResolver;

    public BslCallTargetResolver()
    {
        this(BslCallTargetResolver::resolveWithEdt);
    }

    public BslCallTargetResolver(DynamicResolver dynamicResolver)
    {
        this.dynamicResolver = dynamicResolver;
    }

    /**
     * Uses the same chain computation as EDT's getLastObject, with the walk's cancellation
     * signal passed to the native resolver rather than waiting until type inference returns.
     */
    private static List<FeatureEntry> resolveWithEdt(DynamicFeatureAccess access, BooleanSupplier expired)
    {
        var resource = access.eResource();
        if (resource == null)
        {
            Diag1094.log(access, "stage=edt-skip reason=no-resource"); //$NON-NLS-1$
            return Collections.emptyList();
        }
        if (Diag1094.enabled(access))
        {
            Diag1094.log(access, "stage=edt-service resourceClass=" + resource.getClass().getName() //$NON-NLS-1$
                + " resourceSetClass=" + Diag1094.className(resource.getResourceSet())); //$NON-NLS-1$
        }
        var provider = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(resource.getURI());
        var computer = provider == null ? null : provider.get(DynamicFeatureAccessComputer.class);
        EObject scope = access.eContainer();
        while (scope != null && !(scope instanceof Environmental))
        {
            scope = scope.eContainer();
        }
        if (Diag1094.enabled(access))
        {
            Diag1094.log(access, "stage=edt-context provider=" + Diag1094.className(provider) //$NON-NLS-1$
                + " computer=" + Diag1094.className(computer) //$NON-NLS-1$
                + " scope=" + Diag1094.className(scope) //$NON-NLS-1$
                + " environments=" + (scope instanceof Environmental env ? env.environments() : null)); //$NON-NLS-1$
        }
        if (computer == null || !(scope instanceof Environmental environment))
        {
            Diag1094.log(access, "stage=edt-skip reason=missing-computer-or-environment"); //$NON-NLS-1$
            return Collections.emptyList();
        }
        List<EObject> parts = new ArrayList<>(computer.dividedIntoParts(access));
        Collections.reverse(parts);
        if (Diag1094.enabled(access))
        {
            Diag1094.log(access, "stage=edt-compute parts=" //$NON-NLS-1$
                + parts.stream().map(Diag1094::part).toList() + " resolve=true"); //$NON-NLS-1$
        }
        return parts.isEmpty() ? Collections.emptyList()
            : computer.getObjectForPartByIndex(parts, parts.size() - 1, environment.environments(), true,
                () -> expired.getAsBoolean() || Thread.currentThread().isInterrupted());
    }

    /** Resolve only after the caller's cheap name filter; do not repeat this per target. */
    public ResolvedCall resolve(Invocation invocation, BooleanSupplier expired)
    {
        checkInterrupted();
        FeatureAccess access = invocation.getMethodAccess();
        if (Diag1094.enabled(access))
        {
            Diag1094.log(invocation, "stage=candidate chain=" + Diag1094.chain(access)); //$NON-NLS-1$
        }
        if (expired.getAsBoolean())
        {
            Diag1094.log(invocation, "stage=resolution route=budget-expired"); //$NON-NLS-1$
            return new ResolvedCall(invocation, Collections.emptyList());
        }
        try
        {
            List<FeatureEntry> entries = Collections.emptyList();
            String route = "unsupported-access"; //$NON-NLS-1$
            if (access instanceof StaticFeatureAccess local)
            {
                entries = local.getFeatureEntries();
                route = "static-cache"; //$NON-NLS-1$
            }
            else if (access instanceof DynamicFeatureAccess dynamic)
            {
                route = "dynamic-cache"; //$NON-NLS-1$
                if (dynamic.isSetFeatureEntries())
                {
                    entries = dynamic.getFeatureEntries();
                }
                if (entries.isEmpty())
                {
                    route = "edt"; //$NON-NLS-1$
                    entries = dynamicResolver.resolve(dynamic, expired);
                }
            }
            checkInterrupted();
            if (Diag1094.enabled(access))
            {
                Diag1094.log(invocation, "stage=resolution route=" + route //$NON-NLS-1$
                    + " entries=" + Diag1094.entries(entries) //$NON-NLS-1$
                    + " chainAfter=" + Diag1094.chain(access)); //$NON-NLS-1$
            }
            return new ResolvedCall(invocation, entries == null ? Collections.emptyList() : entries);
        }
        catch (RuntimeException failure)
        {
            Diag1094.log(invocation, "stage=exception type=" + failure.getClass().getName() //$NON-NLS-1$
                + " message=" + failure.getMessage(), failure); //$NON-NLS-1$
            // Context restart and actual cancellation belong to the existing read-tool handler.
            if (Thread.currentThread().isInterrupted() || PlatformFailures.isContextRestartArtifact(failure)
                || failure instanceof OperationCanceledException && !expired.getAsBoolean())
            {
                throw failure;
            }
            return new ResolvedCall(invocation, Collections.emptyList());
        }
    }

    private static void checkInterrupted()
    {
        if (Thread.currentThread().isInterrupted())
        {
            throw new OperationCanceledException();
        }
    }

    /** A semantic result scoped to the current candidate read slice. */
    public static final class ResolvedCall
    {
        private final Invocation invocation;
        private final ResourceSet resourceSet;
        private final Set<URI> identities = new HashSet<>();
        private boolean unknown;
        private boolean answered;

        private ResolvedCall(Invocation invocation, List<FeatureEntry> entries)
        {
            this.invocation = invocation;
            resourceSet = invocation.eResource() == null ? null : invocation.eResource().getResourceSet();
            for (FeatureEntry entry : entries)
            {
                EObject feature = entry.getFeature();
                URI uri = null;
                if (feature instanceof Method)
                {
                    uri = EcoreUtil.getURI(feature);
                }
                else if (feature instanceof BslContextDefMethod source)
                {
                    uri = source.getSourceUri();
                }
                else if (feature instanceof com._1c.g5.v8.dt.mcore.Method && !feature.eIsProxy())
                {
                    // A native platform method is a known non-BSL target.
                    answered = true;
                    continue;
                }
                if (uri == null || uri.fragment() == null || uri.isRelative())
                {
                    unknown = true;
                }
                else
                {
                    identities.add(normalize(uri));
                    answered = true;
                }
            }
        }

        /** Match by full source URI first; shape never overrides semantic negative evidence. */
        public Match match(Target target, boolean candidateIsTarget)
        {
            Match decision = matchTarget(target, candidateIsTarget);
            if (Diag1094.enabled(invocation.getMethodAccess()))
            {
                String basis = answered ? "semantic" : "fallback"; //$NON-NLS-1$ //$NON-NLS-2$
                Diag1094.log(invocation, "stage=decision target=" + target.uri() //$NON-NLS-1$
                    + " targetModule=" + target.modulePath() //$NON-NLS-1$
                    + " candidateIsTarget=" + candidateIsTarget //$NON-NLS-1$
                    + " identities=" + identities + " answered=" + answered //$NON-NLS-1$ //$NON-NLS-2$
                    + " unknown=" + unknown + " basis=" + basis //$NON-NLS-1$ //$NON-NLS-2$
                    + " result=" + decision); //$NON-NLS-1$
            }
            return decision;
        }

        private Match matchTarget(Target target, boolean candidateIsTarget)
        {
            FeatureAccess access = invocation.getMethodAccess();
            if (access == null || access.getName() == null || !access.getName().equalsIgnoreCase(target.name()))
            {
                return Match.NO_MATCH;
            }
            if (identities.contains(normalize(target.uri())))
            {
                return Match.MATCH;
            }
            if (answered)
            {
                return unknown ? Match.UNRESOLVED : Match.NO_MATCH;
            }
            if (access instanceof StaticFeatureAccess)
            {
                return candidateIsTarget ? Match.MATCH : Match.UNRESOLVED;
            }
            if (access instanceof DynamicFeatureAccess dynamic)
            {
                return fallback(dynamic, target);
            }
            return Match.UNRESOLVED;
        }

        private URI normalize(URI uri)
        {
            return resourceSet == null || uri == null ? uri : resourceSet.getURIConverter().normalize(uri);
        }
    }

    /** Temporary default-on INFO tracing; remove this entire DIAG commit after the stand run. */
    private static final class Diag1094
    {
        private static boolean enabled(FeatureAccess access)
        {
            return access != null && access.getName() != null && access.getName().contains("1094"); //$NON-NLS-1$
        }

        private static void log(EObject candidate, String detail)
        {
            log(candidate, detail, null);
        }

        private static void log(EObject candidate, String detail, Throwable failure)
        {
            Invocation call = candidate instanceof Invocation inv ? inv
                : candidate.eContainer() instanceof Invocation inv ? inv : null;
            if (call == null || !enabled(call.getMethodAccess()))
            {
                return;
            }
            EObject scope = call.eContainer();
            while (scope != null && !(scope instanceof Method))
            {
                scope = scope.eContainer();
            }
            var node = NodeModelUtils.getNode(call);
            String caller = scope instanceof Method method ? method.getName() : "<module>"; //$NON-NLS-1$
            String message = "[DIAG #1094] call=" + EcoreUtil.getURI(call) //$NON-NLS-1$
                + " caller=" + caller //$NON-NLS-1$
                + " line=" + (node == null ? -1 : node.getStartLine()) + " " + detail; //$NON-NLS-1$ //$NON-NLS-2$
            if (failure == null)
            {
                Log.info(message);
            }
            else
            {
                Log.log(new Status(IStatus.INFO, Log.pluginId(), message, failure));
            }
        }

        private static String className(Object object)
        {
            return object == null ? "null" : object.getClass().getName(); //$NON-NLS-1$
        }

        private static String part(EObject object)
        {
            String result = className(object);
            if (object instanceof FeatureAccess access)
            {
                result += "(name=" + access.getName(); //$NON-NLS-1$
                if (access instanceof DynamicFeatureAccess dynamic)
                {
                    result += ",isSetFeatureEntries=" + dynamic.isSetFeatureEntries(); //$NON-NLS-1$
                }
                result += ")"; //$NON-NLS-1$
            }
            return result;
        }

        private static String chain(EObject object)
        {
            List<String> parts = new ArrayList<>();
            for (int index = 0; object != null && index < 32; index++)
            {
                parts.add(part(object));
                if (object instanceof DynamicFeatureAccess dynamic)
                {
                    object = dynamic.getSource();
                }
                else if (object instanceof Invocation call)
                {
                    object = call.getMethodAccess();
                }
                else if (object instanceof IndexAccess access)
                {
                    object = access.getSource();
                }
                else
                {
                    break;
                }
            }
            return String.join(" <- ", parts); //$NON-NLS-1$
        }

        private static String entries(List<FeatureEntry> entries)
        {
            if (entries == null)
            {
                return "null"; //$NON-NLS-1$
            }
            List<String> result = new ArrayList<>();
            for (FeatureEntry entry : entries)
            {
                EObject feature = entry == null ? null : entry.getFeature();
                URI sourceUri = feature instanceof BslContextDefMethod link ? link.getSourceUri() : null;
                result.add("{entry=" + className(entry) + ",feature=" + className(feature) //$NON-NLS-1$ //$NON-NLS-2$
                    + ",ownURI=" + (feature == null ? null : EcoreUtil.getURI(feature)) //$NON-NLS-1$
                    + ",sourceURI=" + sourceUri //$NON-NLS-1$
                    + ",proxy=" + (feature != null && feature.eIsProxy()) + "}"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return result.toString();
        }
    }

    /**
     * Classifies only receiver shapes whose module kind is known without type inference.
     * A one-part receiver (a variable or common-module qualifier) cannot address a metadata
     * manager's exported method: that call requires Collection.Owner.Method(). If EDT returns
     * no source identity for such a receiver, it is a negative for a ManagerModule target,
     * but remains unresolved for an ObjectModule target. This does not infer an object type
     * from a variable's spelling or manufacture an object caller. Semantic identities are
     * compared before this fallback, including any manager identity supplied by EDT.
     */
    private static Match fallback(DynamicFeatureAccess access, Target target)
    {
        String[] path = target.modulePath().split("/"); //$NON-NLS-1$
        if (access.getSource() instanceof DynamicFeatureAccess owner
            && owner.getSource() instanceof StaticFeatureAccess collection)
        {
            MetadataTypeInfo type = managerCollection(collection.getName());
            if (type != null && !isShadowed(collection))
            {
                // A manager receiver cannot invoke the same owner's ObjectModule method.
                boolean same = path.length == 3 && "ManagerModule.bsl".equalsIgnoreCase(path[2]) //$NON-NLS-1$
                    && type.getDirectoryName().equalsIgnoreCase(path[0])
                    && path[1].equalsIgnoreCase(owner.getName()) && target.exported();
                return same ? Match.MATCH : Match.NO_MATCH;
            }
        }
        if (path.length == 3 && "CommonModules".equalsIgnoreCase(path[0]) //$NON-NLS-1$
            && "Module.bsl".equalsIgnoreCase(path[2]) && target.exported() //$NON-NLS-1$
            && access.getSource() instanceof StaticFeatureAccess qualifier
            && path[1].equalsIgnoreCase(qualifier.getName()) && !isShadowed(qualifier))
        {
            return Match.MATCH;
        }
        if (path.length == 3 && "ManagerModule.bsl".equalsIgnoreCase(path[2]) //$NON-NLS-1$
            && access.getSource() instanceof StaticFeatureAccess)
        {
            return Match.NO_MATCH;
        }
        // A variable's spelling never identifies an ObjectModule.
        return Match.UNRESOLVED;
    }

    private static MetadataTypeInfo managerCollection(String token)
    {
        if (token == null)
        {
            return null;
        }
        MetadataTypeInfo type = MetadataTypeUtils.resolve(token);
        if (MANAGERS.contains(type))
        {
            if (type.getEnglishPlural().equalsIgnoreCase(token))
            {
                return type;
            }
            String[] russian = type.getRussianNames();
            if (russian.length > 1 && russian[1].equalsIgnoreCase(token))
            {
                return type;
            }
        }
        for (var entry : EXTRA_COLLECTIONS.entrySet())
        {
            if (entry.getKey().equalsIgnoreCase(token))
            {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean isShadowed(StaticFeatureAccess qualifier)
    {
        for (FeatureEntry entry : qualifier.getFeatureEntries())
        {
            if (entry.getFeature() instanceof Variable)
            {
                return true;
            }
        }
        EObject scope = qualifier.eContainer();
        while (scope != null)
        {
            if ((scope instanceof Method || scope instanceof Module) && declaresVariable(scope, qualifier.getName()))
            {
                return true;
            }
            scope = scope.eContainer();
        }
        return false;
    }

    private static boolean declaresVariable(EObject scope, String name)
    {
        var contents = scope.eAllContents();
        while (contents.hasNext())
        {
            EObject next = contents.next();
            if (next instanceof Method)
            {
                contents.prune();
            }
            else if (next instanceof Variable variable && name.equalsIgnoreCase(variable.getName()))
            {
                return true;
            }
        }
        return false;
    }
}
