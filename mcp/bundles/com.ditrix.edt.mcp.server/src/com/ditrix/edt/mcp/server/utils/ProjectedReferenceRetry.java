/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;
import org.eclipse.xtext.resource.XtextResource;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.dbview.BasicDbViewDefs;
import com._1c.g5.v8.dt.metadata.dbview.DbViewDef;
import com._1c.g5.v8.dt.metadata.dbview.DbViewElement;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldFieldDef;
import com._1c.g5.v8.dt.metadata.dbview.DbViewPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com._1c.g5.v8.dt.ql.model.CommonExpression;
import com._1c.g5.v8.dt.ql.model.DbViewFieldFieldDefFromQuery;
import com._1c.g5.v8.dt.ql.model.MultiPartCommonExpression;
import com._1c.g5.v8.dt.ql.model.QuerySchemaSelectQuery;
import com._1c.g5.v8.dt.ql.model.UnresolvedDbView;
import com._1c.g5.v8.dt.ql.typesystem.DbViewElementSource;
import com._1c.g5.v8.dt.ql.typesystem.IExpressionTypeChecker;
import com._1c.g5.v8.dt.ql.typesystem.TypeDescriptionSource;
import com.ditrix.edt.mcp.server.host.Log;

/** Retries unresolved members of projected references and adopted named type sets. */
final class ProjectedReferenceRetry
{
    private static final int MAX_PASSES = 8;

    private final QlDcsResource resource;
    private final DbViewFieldComputer computer;
    private final CancelIndicator budget;
    private final AdoptedQueryTypes adopted;
    private final Map<CommonExpression, List<DbViewFieldFieldDef>> contributors = new IdentityHashMap<>();
    private final Map<CommonExpression, DbViewElement> original = new IdentityHashMap<>();

    private ProjectedReferenceRetry(QlDcsResource resource, DbViewFieldComputer computer, CancelIndicator budget,
        IExtensionProject extension, AdoptedQueryTypes.Lookup lookup)
    {
        this.adopted = new AdoptedQueryTypes(extension, lookup, this::checkCanceled);
        this.resource = resource;
        this.computer = computer;
        this.budget = budget;
    }

    static List<Issue> retry(XtextResource resource, List<Issue> first, IResourceValidator validator,
        DbViewFieldComputer computer, CancelIndicator budget)
    {
        return retry(resource, first, validator, computer, budget, AdoptedQueryTypes::counterpart);
    }

    static List<Issue> retry(XtextResource resource, List<Issue> first, IResourceValidator validator,
        DbViewFieldComputer computer, CancelIndicator budget, AdoptedQueryTypes.Lookup lookup)
    {
        if (first.isEmpty() || !(resource instanceof QlDcsResource ql)) return first;
        try
        {
            if (budget.isCanceled() || !ql.isParentScopeAware() || !ql.getErrors().isEmpty()) return first;
            List<Issue> misses = new ArrayList<>();
            if (!collectFieldMisses(first, budget, misses)) return first;
            if (misses.isEmpty() || !(ql.getV8Project() instanceof IExtensionProject extension)
                || extension.getParent() == null)
                return first;
            misses.sort(Comparator.comparing(Issue::getOffset, Comparator.nullsLast(Integer::compareTo)));
            var retry = new ProjectedReferenceRetry(ql, computer, budget, extension, lookup);
            try
            {
                retry.resolve(misses);
                if (retry.original.isEmpty() || budget.isCanceled()) return first;
                return List.copyOf(validator.validate(ql, CheckMode.ALL, budget));
            }
            finally
            {
                retry.original.forEach(ProjectedReferenceRetry::cache);
            }
        }
        catch (OperationCanceledException e)
        {
            throw e;
        }
        catch (RuntimeException | LinkageError | AssertionError e)
        {
            Log.warning("Projected reference validation failed, keeping the first result (" //$NON-NLS-1$
                + e.getClass().getSimpleName() + ")"); //$NON-NLS-1$
            return first;
        }
    }

    /**
     * Adds the "Field not found" issues of {@code first} to {@code misses}.
     *
     * @return {@code false} when the first result must stand: the budget ran out or a syntax error was found
     */
    private static boolean collectFieldMisses(List<Issue> first, CancelIndicator budget, List<Issue> misses)
    {
        for (Issue issue : first)
        {
            if (budget.isCanceled() || issue.isSyntaxError()) return false;
            if ("Field not found".equals(issue.getCode()) && issue.getUriToProblem() != null) //$NON-NLS-1$
                misses.add(issue);
        }
        return true;
    }

    private void resolve(List<Issue> misses)
    {
        List<MultiPartCommonExpression> members = new ArrayList<>();
        for (Issue issue : misses)
        {
            checkCanceled();
            var uri = issue.getUriToProblem();
            if (!resource.getURI().equals(uri.trimFragment()) || !uri.hasFragment()) continue;
            collect(resource.getEObject(uri.fragment()), members);
        }
        if (members.isEmpty()) return;
        var checker = resource.getResourceServiceProvider().get(IExpressionTypeChecker.class);
        // An earlier placement can acquire a type only after another member resolves.
        for (int pass = 0; pass < MAX_PASSES; pass++)
        {
            int before = original.size();
            for (var member : members)
            {
                checkCanceled();
                if (!original.containsKey(member)) resolveMember(member, checker);
            }
            if (original.size() == before) break;
        }
    }

    private void collect(EObject node, List<MultiPartCommonExpression> members)
    {
        // EDT can report only the outermost miss in T.R.Ref2.X.
        var chain = new ArrayDeque<MultiPartCommonExpression>();
        while (node instanceof MultiPartCommonExpression member && member.eResource() == resource)
        {
            checkCanceled();
            CommonExpression prefix = member.getSourceTable();
            if (prefix == null || prefix.eResource() != resource) return;
            if (member.getComputeDbView() instanceof UnresolvedDbView) chain.push(member);
            if (prefix.getComputeDbView() instanceof DbViewFieldFieldDefFromQuery field)
            {
                if (definedElsewhere(field, member)) members.addAll(chain);
                return;
            }
            if (member.getComputeDbView() instanceof UnresolvedDbView
                && prefix.getComputeDbView() instanceof DbViewFieldFieldDef field
                && AdoptedQueryTypes.declaration(field, prefix) != null)
            {
                members.addAll(chain);
                return;
            }
            node = prefix;
        }
    }

    /** Whether {@code field} is not an alias of the SELECT that {@code member} is in, whose use there EDT rejects. */
    private static boolean definedElsewhere(DbViewFieldFieldDefFromQuery field, MultiPartCommonExpression member)
    {
        var query = EcoreUtil2.getContainerOfType(member, QuerySchemaSelectQuery.class);
        return !field.eIsProxy() && (query == null || field.eContainer() != query.getDbViewByThis());
    }

    private void resolveMember(MultiPartCommonExpression member, IExpressionTypeChecker checker)
    {
        CommonExpression prefix = member.getSourceTable();
        if (!(prefix.getComputeDbView() instanceof DbViewFieldFieldDef field) || field.eIsProxy()) return;
        List<DbViewFieldFieldDef> matches = new ArrayList<>();
        var sources = contributors.getOrDefault(prefix, List.of(field));
        var references = new LinkedHashSet<Type>();
        List<DbViewFieldFieldDef> ordinary = new ArrayList<>();
        if (!splitSources(sources, prefix, references, ordinary)) return;
        if (ordinary.size() == sources.size())
        {
            resolveItems(member, checker.checkType(prefix, false).expressionTypeResult.getTypes(), matches);
            // A repaired field can also expose members without a stored Ref on their owner.
            if (matches.isEmpty() && original.containsKey(prefix)) compute(member, field, matches);
        }
        else if (!resolveReferences(member, references, ordinary, matches)) return;
        if (matches.isEmpty()) return;
        DbViewFieldFieldDef result = matches.size() == 1 ? matches.get(0) : merge(matches);
        original.put(member, member.getComputeDbView());
        if (matches.size() > 1) contributors.put(member, matches);
        cache(member, result);
    }

    /**
     * Collects the Ref types of the sources with an adopted declaration into {@code references} and the other
     * sources into {@code ordinary}.
     *
     * @return {@code false} when the Ref types of a declaration cannot be collected
     */
    private boolean splitSources(List<DbViewFieldFieldDef> sources, CommonExpression prefix, Set<Type> references,
        List<DbViewFieldFieldDef> ordinary)
    {
        for (var source : sources)
        {
            checkCanceled();
            var declaration = source instanceof DbViewFieldFieldDefFromQuery ? null
                : AdoptedQueryTypes.declaration(source, prefix);
            if (declaration == null) ordinary.add(source);
            else if (!adopted.collectReferences(declaration, references)) return false;
        }
        return true;
    }

    /**
     * Adds the fields that {@code member} names in the {@code references} and in the types of the
     * {@code ordinary} sources to {@code matches}.
     *
     * @return {@code false} when a Ref type has no reference field
     */
    private boolean resolveReferences(MultiPartCommonExpression member, Set<Type> references,
        List<DbViewFieldFieldDef> ordinary, List<DbViewFieldFieldDef> matches)
    {
        for (Type type : references)
        {
            checkCanceled();
            var ref = referenceField(member, type);
            if (ref == null) return false;
            compute(member, ref, matches);
        }
        for (var source : ordinary)
        {
            checkCanceled();
            if (source.getType() != null) resolveItems(member, source.getType().getTypes(), matches);
        }
        return true;
    }

    private void resolveItems(MultiPartCommonExpression member, List<TypeItem> items,
        List<DbViewFieldFieldDef> matches)
    {
        CommonExpression prefix = member.getSourceTable();
        for (TypeItem item : items)
        {
            checkCanceled();
            EObject resolved = EcoreUtil.resolve(item, prefix);
            if (resolved instanceof TypeSet set && !set.eIsProxy())
            {
                for (Type type : set.types(prefix))
                {
                    checkCanceled();
                    resolveType(member, EcoreUtil.resolve(type, prefix), matches);
                }
            }
            else if (resolved instanceof Type) resolveType(member, resolved, matches);
        }
    }

    private DbViewFieldFieldDef merge(List<DbViewFieldFieldDef> matches)
    {
        TypeDescriptionSource type = null;
        for (var match : matches)
        {
            checkCanceled();
            var next = match.getType();
            if (next != null) type = type == null ? new TypeDescriptionSource(next) : type.merge(next);
        }
        var first = matches.get(0);
        if (type == null) return first;

        // Even a detached field may be shared. Preserve EDT's original BM path for chained lookups.
        var copier = new EcoreUtil.Copier(false, true);
        var copy = (DbViewFieldFieldDef)copier.copy(first);
        copier.copyReferences();
        var target = (IBmObject)copy;
        if (copy == first || copy.eContainer() != null || copy.eResource() != null
            || target.bmGetId() != IBmObject.BM_NULL_ID)
            throw new IllegalStateException("Expected a private DBView field"); //$NON-NLS-1$
        var source = (IBmObject)first;
        String path = source.bmGetId() == IBmObject.BM_NULL_ID
            ? source.bmGetProperty(DbViewElementSource.ORIGINAL_ELEMENT_PATH) : source.bmGetUri().fragment();
        if (path != null) target.bmSetProperty(DbViewElementSource.ORIGINAL_ELEMENT_PATH, path);
        copy.setType(type.toTypeDescription());
        return copy;
    }

    private void resolveType(MultiPartCommonExpression member, EObject type, List<DbViewFieldFieldDef> matches)
    {
        var ref = referenceField(member, type);
        if (ref != null) compute(member, ref, matches);
    }

    private DbViewFieldFieldDef referenceField(MultiPartCommonExpression member, EObject type)
    {
        if (type.eIsProxy()) return null;
        var owner = EcoreUtil2.getContainerOfType(type, MdObject.class);
        if (owner == null) return null;
        if (!(EcoreUtil.getObjectByType(owner.eContents(), DbViewPackage.Literals.BASIC_DB_VIEW_DEFS)
            instanceof BasicDbViewDefs defs)) return null;
        for (EObject child : defs.eContents())
        {
            checkCanceled();
            if (!(child instanceof DbViewDef view) || view.isInvisible()) continue;
            for (var field : view.getFields())
            {
                checkCanceled();
                if (field instanceof DbViewFieldFieldDef ref && "Ref".equals(ref.getName()) //$NON-NLS-1$
                    && ref.getType() != null && ref.getType().getTypes().size() == 1
                    && EcoreUtil.resolve(ref.getType().getTypes().get(0), member) == type)
                {
                    return ref;
                }
            }
        }
        return null;
    }

    private void compute(MultiPartCommonExpression member, DbViewElement receiver, List<DbViewFieldFieldDef> matches)
    {
        CommonExpression prefix = member.getSourceTable();
        DbViewElement previous = prefix.getComputeDbView();
        DbViewElement miss = member.getComputeDbView();
        boolean deliver = member.eDeliver();
        boolean prefixDeliver = prefix.eDeliver();
        try
        {
            prefix.eSetDeliver(false);
            member.eSetDeliver(false);
            prefix.setComputeDbView(receiver);
            member.setComputeDbView(null);
            checkCanceled();
            DbViewElement result = computer.computeDbView(member);
            String name = member.getContent();
            if (result instanceof DbViewFieldFieldDef field && !field.eIsProxy() && name != null
                && (name.equalsIgnoreCase(field.getName()) || name.equalsIgnoreCase(field.getNameRu())))
                matches.add(field);
        }
        finally
        {
            // The native computer turns delivery back on even if it was off on entry.
            try
            {
                prefix.setComputeDbView(previous);
                cache(member, miss);
            }
            finally
            {
                prefix.eSetDeliver(prefixDeliver);
                member.eSetDeliver(deliver);
            }
        }
    }

    private static void cache(CommonExpression expression, DbViewElement view)
    {
        boolean deliver = expression.eDeliver();
        try
        {
            expression.eSetDeliver(false);
            expression.setComputeDbView(view);
        }
        finally
        {
            expression.eSetDeliver(deliver);
        }
    }

    private void checkCanceled()
    {
        if (budget.isCanceled()) throw new OperationCanceledException();
    }
}
