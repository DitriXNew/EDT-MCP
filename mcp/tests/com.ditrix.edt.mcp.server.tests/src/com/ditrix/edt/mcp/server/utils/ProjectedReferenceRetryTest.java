/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFactory;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldFieldDef;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;
import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com._1c.g5.v8.dt.ql.model.MultiPartCommonExpression;
import com._1c.g5.v8.dt.ql.model.QlFactory;
import com._1c.g5.v8.dt.ql.typesystem.IExpressionTypeChecker;
import com._1c.g5.v8.dt.ql.typesystem.TypeDescriptionSource;

public class ProjectedReferenceRetryTest
{
    private final IExtensionProject extension = mock(IExtensionProject.class);
    private IV8Project project = extension;
    private boolean parentScope = true;
    private final IResourceValidator validator = mock(IResourceValidator.class);
    private final DbViewFieldComputer computer = mock(DbViewFieldComputer.class);
    private final IExpressionTypeChecker checker = mock(IExpressionTypeChecker.class);
    private final MultiPartCommonExpression prefix = QlFactory.eINSTANCE.createMultiPartCommonExpression();
    private final MultiPartCommonExpression member = QlFactory.eINSTANCE.createMultiPartCommonExpression();
    private final DbViewFieldFieldDef projection = QlFactory.eINSTANCE.createDbViewFieldFieldDefFromQuery();
    private final DbViewFieldFieldDef ref = catalogRef();
    private final DbViewFieldFieldDef attribute = DbViewFactory.eINSTANCE.createDbViewFieldFieldDef();
    private final Issue miss = mock(Issue.class);
    private final List<Issue> first = List.of(miss);
    private final MultiPartCommonExpression outer = QlFactory.eINSTANCE.createMultiPartCommonExpression();
    private final MultiPartCommonExpression dependent = QlFactory.eINSTANCE.createMultiPartCommonExpression();
    private final QlDcsResource resource = new QlDcsResource()
    {
        @Override public boolean isParentScopeAware() { return parentScope; }
        @Override public IV8Project getV8Project() { return project; }
        @Override public EObject getEObject(String fragment)
        {
            if ("dependent".equals(fragment)) return dependent;
            return "outer".equals(fragment) ? outer : member;
        }
    };

    private static DbViewFieldFieldDef catalogRef()
    {
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setProducedTypes(MdTypeFactory.eINSTANCE.createCatalogTypes());
        var produced = MdTypeFactory.eINSTANCE.createMdRefType();
        catalog.getProducedTypes().setRefType(produced);
        produced.setType(McoreFactory.eINSTANCE.createType());
        catalog.setDbViewDefs(DbViewFactory.eINSTANCE.createCatalogDbViewDefs());
        var view = DbViewFactory.eINSTANCE.createDbViewTableDef();
        catalog.getDbViewDefs().setMainView(view);
        var field = DbViewFactory.eINSTANCE.createDbViewFieldFieldDef();
        field.setName("Ref");
        field.setType(McoreFactory.eINSTANCE.createTypeDescription());
        field.getType().getTypes().add(produced.getType());
        view.getFields().add(field);
        return field;
    }

    @Before
    public void setUp()
    {
        var parent = mock(IConfigurationProject.class);
        when(extension.getParent()).thenReturn(parent);
        resource.setURI(URI.createURI("test:/query.qldcs"));
        var provider = mock(IResourceServiceProvider.class);
        resource.setResourceServiceProvider(provider);
        when(provider.get(IExpressionTypeChecker.class)).thenReturn(checker);
        prefix.setSourceTable(QlFactory.eINSTANCE.createSinglePartCommonExpression());
        prefix.setComputeDbView(projection);
        member.setSourceTable(prefix);
        member.setContent("Attribute");
        attribute.setName("Attribute");
        member.setComputeDbView(QlFactory.eINSTANCE.createUnresolvedDbView());
        outer.setSourceTable(member);
        resource.getContents().add(outer);
        member.eSetDeliver(false);
        prefix.eSetDeliver(true);
        when(miss.getUriToProblem()).thenReturn(resource.getURI().appendFragment("member"));
        when(miss.getSeverity()).thenReturn(Severity.ERROR);
        when(miss.getCode()).thenReturn("Field not found");
        when(miss.getMessage()).thenReturn("localized diagnostic");
        var inferred = new IExpressionTypeChecker.CheckResult();
        inferred.expressionTypeResult = new TypeDescriptionSource(ref.getType());
        when(checker.checkType(prefix, false)).thenReturn(inferred);
    }

    private List<Issue> retry(CancelIndicator budget)
    {
        return ProjectedReferenceRetry.retry(resource, first, validator, computer, budget);
    }

    @Test
    public void baseAndMissingParentScopeDoNotRetry()
    {
        project = mock(IConfigurationProject.class);
        assertSame(first, retry(CancelIndicator.NullImpl));
        project = extension;
        parentScope = false;
        assertSame(first, retry(CancelIndicator.NullImpl));
        parentScope = true;
        when(extension.getParent()).thenReturn(null);
        assertSame(first, retry(CancelIndicator.NullImpl));
        verifyNoMoreInteractions(checker, computer, validator);
    }

    @Test
    public void cleanQueryOtherCodeAndUnresolvedPrefixDoNotRetry()
    {
        assertTrue(ProjectedReferenceRetry.retry(resource, List.of(), validator, computer,
            CancelIndicator.NullImpl).isEmpty());
        when(miss.getCode()).thenReturn("Table not found");
        when(miss.getMessage()).thenReturn("Field not found");
        assertSame(first, retry(CancelIndicator.NullImpl));
        when(miss.getCode()).thenReturn("Field not found");
        prefix.setComputeDbView(QlFactory.eINSTANCE.createUnresolvedDbView());
        assertSame(first, retry(CancelIndicator.NullImpl));
        verifyNoMoreInteractions(checker, computer, validator);
    }

    @Test
    public void compositeTriesBothOwnersAndKeepsTheSecondNativeVerdict()
    {
        var other = catalogRef();
        var types = McoreFactory.eINSTANCE.createTypeDescription();
        types.getTypes().addAll(other.getType().getTypes());
        types.getTypes().addAll(ref.getType().getTypes());
        var inferred = new IExpressionTypeChecker.CheckResult();
        inferred.expressionTypeResult = new TypeDescriptionSource(types);
        when(checker.checkType(prefix, false)).thenReturn(inferred);
        var old = member.getComputeDbView();
        when(computer.computeDbView(member)).thenAnswer(call -> {
            assertNull(member.getComputeDbView());
            assertFalse(prefix.eDeliver());
            if (prefix.getComputeDbView() == other) return old;
            assertSame(ref, prefix.getComputeDbView());
            member.eSetDeliver(true);
            return attribute;
        });
        Issue downstream = mock(Issue.class);
        when(downstream.getSeverity()).thenReturn(Severity.ERROR);
        when(downstream.getCode()).thenReturn("Wrong type parameter");
        when(downstream.getMessage()).thenReturn("new type error");
        when(validator.validate(resource, CheckMode.ALL, CancelIndicator.NullImpl))
            .thenReturn(first).thenAnswer(call -> {
                assertSame(projection, prefix.getComputeDbView());
                assertSame(attribute, member.getComputeDbView());
                assertTrue(prefix.eDeliver());
                assertFalse(member.eDeliver());
                return List.of(downstream);
            });
        var result = QueryValidationService.inspect(resource, validator, computer, false);
        assertEquals(QueryValidationService.State.INVALID, result.state());
        assertTrue(result.toJson().contains("new type error"));
        assertFalse(result.toJson().contains("localized diagnostic"));
        verify(computer, times(2)).computeDbView(member);
        verify(validator, times(2)).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
        assertSame(old, member.getComputeDbView());
    }

    @Test
    public void outerMissResolvesInsideOutAndRevalidatesOnce()
    {
        var old = member.getComputeDbView();
        outer.setComputeDbView(old);
        outer.setContent("Description");
        when(miss.getUriToProblem()).thenReturn(resource.getURI().appendFragment("outer"));
        var description = DbViewFactory.eINSTANCE.createDbViewFieldFieldDef();
        description.setName("Description");
        when(computer.computeDbView(member)).thenReturn(attribute);
        when(computer.computeDbView(outer)).thenAnswer(call -> {
            assertSame(attribute, member.getComputeDbView());
            assertNull(outer.getComputeDbView());
            return description;
        });
        when(validator.validate(resource, CheckMode.ALL, CancelIndicator.NullImpl)).thenAnswer(call -> {
            assertSame(description, outer.getComputeDbView());
            assertSame(attribute, member.getComputeDbView());
            return List.of();
        });
        assertTrue(retry(CancelIndicator.NullImpl).isEmpty());
        verify(validator).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
        assertSame(old, member.getComputeDbView());
        assertSame(old, outer.getComputeDbView());
        assertFalse(member.eDeliver());
    }

    @Test
    public void anotherPassRechecksAProjectionWhoseTypeWasUnavailable()
    {
        var later = QlFactory.eINSTANCE.createMultiPartCommonExpression();
        later.setComputeDbView(QlFactory.eINSTANCE.createDbViewFieldFieldDefFromQuery());
        dependent.setSourceTable(later);
        dependent.setContent("Attribute");
        dependent.setComputeDbView(member.getComputeDbView());
        resource.getContents().add(dependent);
        Issue second = mock(Issue.class);
        when(second.getUriToProblem()).thenReturn(resource.getURI().appendFragment("dependent"));
        when(second.getCode()).thenReturn("Field not found");
        when(second.getOffset()).thenReturn(10);
        when(miss.getOffset()).thenReturn(20);
        when(checker.checkType(later, false)).thenAnswer(call -> {
            var inferred = new IExpressionTypeChecker.CheckResult();
            inferred.expressionTypeResult = member.getComputeDbView() == attribute
                ? new TypeDescriptionSource(ref.getType()) : new TypeDescriptionSource();
            return inferred;
        });
        when(computer.computeDbView(member)).thenReturn(attribute);
        when(computer.computeDbView(dependent)).thenReturn(attribute);
        when(validator.validate(any(), any(), any())).thenReturn(List.of());
        assertTrue(ProjectedReferenceRetry.retry(resource, List.of(miss, second), validator, computer,
            CancelIndicator.NullImpl).isEmpty());
        verify(checker, times(2)).checkType(later, false);
        verify(computer).computeDbView(dependent);
        verify(validator).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
    }

    @Test
    public void unknownMemberDoesNotTriggerRevalidation()
    {
        when(computer.computeDbView(member)).thenReturn(QlFactory.eINSTANCE.createUnresolvedDbView());
        assertSame(first, retry(CancelIndicator.NullImpl));
        verify(computer).computeDbView(member);
        verifyNoMoreInteractions(validator);
    }

    @Test
    public void failedRevalidationKeepsOriginalAndLogsOnceWithoutInput()
    {
        var old = member.getComputeDbView();
        when(computer.computeDbView(member)).thenReturn(attribute);
        when(validator.validate(any(), any(), any())).thenThrow(new IllegalStateException("secret query"));
        var log = Platform.getLog(FrameworkUtil.getBundle(ProjectedReferenceRetry.class));
        List<IStatus> entries = new ArrayList<>();
        ILogListener listener = (status, plugin) -> {
            if (status.getMessage().startsWith("Projected reference validation")) entries.add(status);
        };
        log.addLogListener(listener);
        try
        {
            assertSame(first, retry(CancelIndicator.NullImpl));
        }
        finally
        {
            log.removeLogListener(listener);
        }
        verify(validator).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
        assertEquals(1, entries.size());
        assertEquals(IStatus.WARNING, entries.get(0).getSeverity());
        assertFalse(entries.get(0).getMessage().contains("secret query"));
        assertNull(entries.get(0).getException());
        assertSame(old, member.getComputeDbView());
        assertSame(projection, prefix.getComputeDbView());
    }

    @Test
    public void cancellationDuringInferenceStopsBeforeFieldComputation()
    {
        AtomicBoolean canceled = new AtomicBoolean();
        doAnswer(call -> {
            canceled.set(true);
            var inferred = new IExpressionTypeChecker.CheckResult();
            inferred.expressionTypeResult = new TypeDescriptionSource(ref.getType());
            return inferred;
        }).when(checker).checkType(prefix, false);
        assertThrows(OperationCanceledException.class, () -> retry(canceled::get));
        verifyNoMoreInteractions(computer, validator);
    }

    @Test
    public void interruptedComputationRestoresBothFlagsAndCaches()
    {
        var old = member.getComputeDbView();
        when(computer.computeDbView(member)).thenAnswer(call -> {
            member.setComputeDbView(attribute);
            member.eSetDeliver(true);
            throw new OperationCanceledException();
        });
        assertThrows(OperationCanceledException.class, () -> retry(CancelIndicator.NullImpl));
        assertSame(projection, prefix.getComputeDbView());
        assertSame(old, member.getComputeDbView());
        assertTrue(prefix.eDeliver());
        assertFalse(member.eDeliver());
        verifyNoMoreInteractions(validator);
    }
}
