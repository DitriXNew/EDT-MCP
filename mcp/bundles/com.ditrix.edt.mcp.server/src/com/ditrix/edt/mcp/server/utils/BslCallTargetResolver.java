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
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.service.OperationCanceledError;

import com._1c.g5.v8.dt.bsl.model.BslContextDefMethod;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.ForStatement;
import com._1c.g5.v8.dt.bsl.model.ImplicitVariable;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.PreprocessorConditional;
import com._1c.g5.v8.dt.bsl.model.SimpleStatement;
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

    /**
     * The exact BSL declaration, including its module kind and export visibility.
     * For a removed declaration the URI is absent. Only the bounded shape fallback can match it,
     * and an answer pointing elsewhere still rules it out.
     */
    public record Target(URI uri, String name, String modulePath, boolean exported)
    {
        public Target
        {
            // Preserve source-relative input, including roots other than src. For an absolute
            // input use the declaration's project/source-folder boundary, not a /src/ substring.
            modulePath = uri != null && BslModuleFiles.looksLikeAbsolutePath(modulePath) && uri.isPlatformResource()
                && uri.segmentCount() > 3
                ? String.join("/", uri.segmentsList().subList(3, uri.segmentCount())) //$NON-NLS-1$
                : modulePath.replace('\\', '/');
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
        MetadataTypeInfo.DOCUMENT_JOURNAL, MetadataTypeInfo.FILTER_CRITERION, MetadataTypeInfo.SETTINGS_STORAGE);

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
     * Folds an identifier to the ONE case-insensitivity relation this tool uses.
     * <p>
     * It has to agree with {@link String#equalsIgnoreCase}, which is what
     * the target resolver compares names with: a hash lookup keyed by a different folding would
     * never offer the target to that predicate, and the caller would go
     * missing with nothing to show it had been skipped. {@code equalsIgnoreCase} maps each CODE
     * POINT through {@code toLowerCase(toUpperCase(cp))}, so folding the same way makes the map and
     * the predicate agree by construction rather than by coincidence over Latin and Cyrillic.
     * <p>
     * No BSL identifier reaches outside the BMP, so this is defensive rather than load-bearing: it
     * costs nothing and removes the need to argue about where the two relations part company.
     *
     * @param name the identifier to fold (must not be {@code null})
     * @return the folded form, usable as a map key
     */
    public static String foldCase(String name)
    {
        StringBuilder sb = new StringBuilder(name.length());
        // By CODE POINT, not by char: folding the halves of a surrogate pair separately leaves a
        // supplementary letter unfolded, and the map lookup would then miss a target that
        // equalsIgnoreCase considers equal - losing a caller with nothing to show it was skipped.
        int i = 0;
        while (i < name.length())
        {
            int cp = name.codePointAt(i);
            sb.appendCodePoint(Character.toLowerCase(Character.toUpperCase(cp)));
            i += Character.charCount(cp);
        }
        return sb.toString();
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
            return Collections.emptyList();
        }
        var provider = IResourceServiceProvider.Registry.INSTANCE.getResourceServiceProvider(resource.getURI());
        var computer = provider == null ? null : provider.get(DynamicFeatureAccessComputer.class);
        Environmental environment = environmentOf(access);
        if (computer == null || environment == null)
        {
            return Collections.emptyList();
        }
        List<EObject> parts = new ArrayList<>(computer.dividedIntoParts(access));
        Collections.reverse(parts);
        return parts.isEmpty() ? Collections.emptyList()
            : computer.getObjectForPartByIndex(parts, parts.size() - 1, environment.environments(), true,
                () -> expired.getAsBoolean() || Thread.currentThread().isInterrupted());
    }

    /** EDT's actual caller environments include both the enclosing pragma and preprocessor branch. */
    private static Environmental environmentOf(FeatureAccess access)
    {
        for (EObject scope = access.eContainer(); scope != null; scope = scope.eContainer())
        {
            if (scope instanceof Environmental environment) return environment;
        }
        return null;
    }

    /** Resolve only after the caller's cheap name filter; do not repeat this per target. */
    public ResolvedCall resolve(Invocation invocation, BooleanSupplier expired)
    {
        checkInterrupted();
        if (expired.getAsBoolean())
        {
            return new ResolvedCall(invocation, Collections.emptyList());
        }
        FeatureAccess access = invocation.getMethodAccess();
        try
        {
            List<FeatureEntry> entries = featureEntries(access, expired);
            checkInterrupted();
            return new ResolvedCall(invocation, entries == null ? Collections.emptyList() : entries);
        }
        catch (OperationCanceledError failure)
        {
            checkInterrupted();
            if (!expired.getAsBoolean())
            {
                throw (OperationCanceledException)new OperationCanceledException().initCause(failure);
            }
            return new ResolvedCall(invocation, Collections.emptyList());
        }
        catch (RuntimeException failure)
        {
            // Context restart and actual cancellation belong to the existing read-tool handler.
            // Caller slices bind requested/base evidence; a candidate's owner must not widen it.
            if (Thread.currentThread().isInterrupted() || PlatformFailures.restartReason(failure, null) != null
                || failure instanceof OperationCanceledException && !expired.getAsBoolean())
            {
                throw failure;
            }
            // A read-only hierarchy can still show a shape match. A refactoring must distinguish
            // a failed lookup from an unlinked, syntactically unambiguous common-module call.
            ResolvedCall result = new ResolvedCall(invocation, Collections.emptyList());
            result.unknown = true;
            return result;
        }
    }

    /** The access's own feature entries; a dynamic access without any is resolved by its receiver. */
    private List<FeatureEntry> featureEntries(FeatureAccess access, BooleanSupplier expired)
    {
        List<FeatureEntry> entries = Collections.emptyList();
        if (access instanceof StaticFeatureAccess local)
        {
            entries = local.getFeatureEntries();
        }
        else if (access instanceof DynamicFeatureAccess dynamic)
        {
            if (dynamic.isSetFeatureEntries())
            {
                entries = dynamic.getFeatureEntries();
            }
            if (entries.isEmpty())
            {
                entries = dynamicResolver.resolve(dynamic, expired);
            }
        }
        return entries;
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
        private boolean nativeMethod;
        private boolean missingStaticLink;

        /** A deleted local declaration can leave an unresolved Xtext link instead of an empty list.
         * A failed lookup, a native method or even one resolved alternative never qualifies. */
        public boolean missingLocalDeclaration()
        {
            return missingStaticLink && !answered && invocation.getMethodAccess() instanceof StaticFeatureAccess;
        }

        /** A refactoring cannot edit one call differently in different compilation contexts. */
        public boolean ambiguousForEdit()
        {
            return unknown || identities.size() > 1 || (nativeMethod && !identities.isEmpty());
        }

        /** Every semantic entry must be known; shape fallback never proves completeness. */
        public boolean hasCompleteSemanticTargets()
        {
            return answered && !unknown;
        }

        /** Only detached values may leave the resource's BM read boundary. */
        public SemanticTargets semanticTargets()
        {
            return new SemanticTargets(identities, unknown, answered);
        }

        /** Rebind prepared identities to the current snapshot's invocation and URI converter. */
        ResolvedCall withSemantics(SemanticTargets targets)
        {
            var result = new ResolvedCall(invocation, Collections.emptyList());
            result.identities.addAll(targets.identities());
            result.unknown = targets.unknown();
            result.answered = targets.answered();
            if (!targets.answered() || targets.unknown())
            {
                // Partial preparation cannot discard identities already proved in the host slice.
                result.identities.addAll(identities);
                result.unknown |= unknown;
                result.answered |= answered;
            }
            return result;
        }

        private ResolvedCall(Invocation invocation, List<FeatureEntry> entries)
        {
            this.invocation = invocation;
            missingStaticLink = !entries.isEmpty();
            resourceSet = invocation.eResource() == null ? null : invocation.eResource().getResourceSet();
            for (FeatureEntry entry : entries)
            {
                EObject feature = entry.getFeature();
                if (feature != null && !feature.eIsProxy())
                {
                    missingStaticLink = false;
                }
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
                    nativeMethod = true;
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
            FeatureAccess access = invocation.getMethodAccess();
            if (access == null || access.getName() == null || !access.getName().equalsIgnoreCase(target.name()))
            {
                return Match.NO_MATCH;
            }
            if (target.uri() != null && identities.contains(normalize(target.uri())))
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

        /**
         * Classifies only receiver shapes whose module kind is known without type inference.
         * A variable may hold either an object or a manager, so its spelling never proves absence
         * of a caller. Semantic identities are compared before this bounded shape fallback.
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
                    return matchManagerShape(type, owner.getName(), path, target.exported());
                }
            }
            if (path.length == 3 && "CommonModules".equalsIgnoreCase(path[0]) //$NON-NLS-1$
                && "Module.bsl".equalsIgnoreCase(path[2]) && target.exported() //$NON-NLS-1$
                && access.getSource() instanceof StaticFeatureAccess qualifier
                && path[1].equalsIgnoreCase(qualifier.getName()) && !isShadowed(qualifier))
            {
                return Match.MATCH;
            }
            return Match.UNRESOLVED;
        }

        private static Match matchManagerShape(MetadataTypeInfo type, String owner, String[] path, boolean exported)
        {
            if (path.length != 3)
            {
                return Match.UNRESOLVED;
            }
            boolean manager = "ManagerModule.bsl".equalsIgnoreCase(path[2]); //$NON-NLS-1$
            boolean valueManager = "ValueManagerModule.bsl".equalsIgnoreCase(path[2]); //$NON-NLS-1$
            boolean object = "ObjectModule.bsl".equalsIgnoreCase(path[2]); //$NON-NLS-1$
            if (!manager && !valueManager && !object)
            {
                return Match.UNRESOLVED;
            }
            if (!type.getDirectoryName().equalsIgnoreCase(path[0]) || !path[1].equalsIgnoreCase(owner)
                || !exported || object)
            {
                return Match.NO_MATCH;
            }
            // EDT exposes both Constant.managerModule and Constant.valueManagerModule. Without
            // semantics only the per-value receiver has a known mapping; do not reject the other.
            if (type == MetadataTypeInfo.CONSTANT)
            {
                return valueManager ? Match.MATCH : Match.UNRESOLVED;
            }
            return manager ? Match.MATCH : Match.UNRESOLVED;
        }

        private static MetadataTypeInfo managerCollection(String token)
        {
            if (token == null)
            {
                return null;
            }
            MetadataTypeInfo type = MetadataTypeUtils.resolve(token);
            if (type != null && MANAGERS.contains(type))
            {
                if (type.getEnglishPlural().equalsIgnoreCase(token))
                {
                    return type;
                }
                if (type.getRussianPlural().equalsIgnoreCase(token))
                {
                    return type;
                }
            }
            return null;
        }

        /** Whether a receiver could be a variable, even if a call's inferred type is the common module. */
        public static boolean isShadowed(StaticFeatureAccess qualifier)
        {
            for (FeatureEntry entry : qualifier.getFeatureEntries())
            {
                if (entry.getFeature() instanceof Variable)
                {
                    return true;
                }
            }
            return variableInScope(qualifier, qualifier.getName());
        }

        /** Also used before inserting a new qualifier at a call site. */
        public static boolean variableInScope(EObject site, String name)
        {
            return variableInScope(site, name, binding -> true);
        }

        /**
         * The hierarchy's conservative shadow check ranges over all branches. A move can only leave a
         * shadowed call alone when its binding covers this site. A synthetic implicit variable is attached
         * to the whole block, so use its actual assignment or loop header to locate the declaring branch.
         */
        public static boolean ambiguousShadow(StaticFeatureAccess qualifier)
        {
            for (FeatureEntry entry : qualifier.getFeatureEntries())
            {
                if (!(entry.getFeature() instanceof Variable))
                {
                    return true;
                }
            }
            return !variableInScope(qualifier, qualifier.getName(), binding -> covers(binding, qualifier));
        }

        /** A branch-local declaration must not hide a module variable in another branch of a moved method. */
        public static boolean declaresLocal(Method method, StaticFeatureAccess site)
        {
            String name = site.getName();
            return method.getFormalParams().stream().anyMatch(parameter -> name.equalsIgnoreCase(parameter.getName()))
                || method.allDeclareStatements().stream().flatMap(statement -> statement.getVariables().stream())
                    .anyMatch(variable -> name.equalsIgnoreCase(variable.getName()) && covers(variable, site));
        }

        private static boolean covers(EObject binding, EObject site)
        {
            if (binding instanceof ImplicitVariable)
            {
                return false;
            }
            if (!(binding instanceof Variable))
            {
                var declaration = NodeModelUtils.getNode(binding);
                var reference = NodeModelUtils.getNode(site);
                if (declaration == null || reference == null || declaration.getOffset() > reference.getOffset())
                {
                    return false;
                }
            }
            for (EObject parent = binding.eContainer(); parent != null; parent = parent.eContainer())
            {
                if (parent instanceof PreprocessorConditional && !EcoreUtil.isAncestor(parent, site))
                {
                    return false;
                }
            }
            return true;
        }

        private static boolean variableInScope(EObject site, String name, Predicate<EObject> applies)
        {
            EObject scope = site;
            while (scope != null)
            {
                if ((scope instanceof Method || scope instanceof Module) && declaresVariable(scope, name, applies))
                {
                    return true;
                }
                scope = scope.eContainer();
            }
            return false;
        }

        private static boolean declaresVariable(EObject scope, String name, Predicate<EObject> applies)
        {
            var contents = scope.eAllContents();
            while (contents.hasNext())
            {
                EObject next = contents.next();
                if (next instanceof Method)
                {
                    contents.prune();
                }
                else if (next instanceof Variable variable && name.equalsIgnoreCase(variable.getName())
                    && applies.test(variable))
                {
                    return true;
                }
                // Before linking, an implicit local has no Variable yet. Its assignment or loop
                // binding is already in the syntax tree. A member assignment binds no local.
                else if (next instanceof SimpleStatement statement && statement.getRight() != null
                    && statement.getLeft() instanceof StaticFeatureAccess left && name.equalsIgnoreCase(left.getName())
                    && applies.test(left))
                {
                    return true;
                }
                else if (next instanceof ForStatement loop && loop.getVariableAccess() != null
                    && name.equalsIgnoreCase(loop.getVariableAccess().getName()) && applies.test(loop.getVariableAccess()))
                {
                    return true;
                }
            }
            return false;
        }
    }

    /** Immutable semantic evidence; contains no EObject or ResourceSet. */
    public record SemanticTargets(Set<URI> identities, boolean unknown, boolean answered)
    {
        public SemanticTargets
        {
            identities = Set.copyOf(identities);
        }
    }
}
