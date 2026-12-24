/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.diagnostics.Severity;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.CancelIndicator;
import org.eclipse.xtext.validation.CheckMode;
import org.eclipse.xtext.validation.IResourceValidator;
import org.eclipse.xtext.validation.Issue;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IConfigurationProject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFactory;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldFieldDef;
import com._1c.g5.v8.dt.metadata.dbview.Table;
import com._1c.g5.v8.dt.metadata.mdclass.DefinedType;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;
import com._1c.g5.v8.dt.ql.dcs.resource.QlDcsResource;
import com._1c.g5.v8.dt.ql.model.MultiPartCommonExpression;
import com._1c.g5.v8.dt.ql.model.QlFactory;
import com._1c.g5.v8.dt.ql.typesystem.DbViewElementSource;
import com._1c.g5.v8.dt.ql.typesystem.IExpressionTypeChecker;
import com._1c.g5.v8.dt.ql.typesystem.TypeDescriptionSource;

public class ProjectedReferenceRetryTest
{
    private final Map<MdObject, MdObject> pairs = new IdentityHashMap<>();
    private final DefinedType base = MdClassFactory.eINSTANCE.createDefinedType();
    private final TypeDescriptionExtension additions =
        MdClassExtensionFactory.eINSTANCE.createTypeDescriptionExtension();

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
        infer(prefix, ref);
    }

    private List<Issue> retry(CancelIndicator budget)
    {
        return ProjectedReferenceRetry.retry(resource, first, validator, computer, budget);
    }

    private void pair(MdObject local, MdObject parent)
    {
        local.setObjectBelonging(ObjectBelonging.ADOPTED);
        parent.setUuid(UUID.randomUUID());
        local.setExtendedConfigurationObject(parent.getUuid());
        pairs.put(local, parent);
        pairs.put(parent, local);
    }

    private DbViewFieldFieldDef adoptedField(boolean characteristic, DbViewFieldFieldDef... owners)
    {
        var inherited = McoreFactory.eINSTANCE.createTypeDescription();
        for (var owner : owners) inherited.getTypes().addAll(owner.getType().getTypes());
        var set = McoreFactory.eINSTANCE.createTypeSet();
        if (characteristic)
        {
            var chart = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
            var parent = MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes();
            parent.setType(inherited);
            pair(chart, parent);
            chart.setProducedTypes(MdTypeFactory.eINSTANCE.createChartOfCharacteristicTypesTypes());
            chart.getProducedTypes().setContainerType(MdTypeFactory.eINSTANCE.createMdContainerType());
            chart.getProducedTypes().getContainerType().setTypeSet(set);
            var block = MdClassExtensionFactory.eINSTANCE.createChartOfCharacteristicTypesExtension();
            block.setTypeExtension(MdClassExtensionFactory.eINSTANCE.createTypeDescriptionExtension());
            chart.setExtension(block);
        }
        else
        {
            var local = AdoptedPropertyRouterTestAccess.adoptedDefinedType("Item", additions);
            base.setName("Item");
            base.setType(inherited);
            pair(local, base);
            local.setProducedTypes(MdTypeFactory.eINSTANCE.createDefinedTypeTypes());
            local.getProducedTypes().setContainerType(MdTypeFactory.eINSTANCE.createMdUserDefinedType());
            local.getProducedTypes().getContainerType().setTypeSet(set);
        }
        var dimension = MdClassFactory.eINSTANCE.createInformationRegisterDimension();
        dimension.setObjectBelonging(ObjectBelonging.ADOPTED);
        var field = DbViewFactory.eINSTANCE.createDbViewFieldFieldDef();
        field.setMdObject(dimension);
        field.setName("Item");
        field.setType(McoreFactory.eINSTANCE.createTypeDescription());
        field.getType().getTypes().add(set);
        return field;
    }

    private void entry(MdPropertyState state, DbViewFieldFieldDef owner)
    {
        var entry = MdClassExtensionFactory.eINSTANCE.createTypeExtension();
        entry.setState(state);
        entry.setType(owner.getType().getTypes().get(0));
        additions.getTypes().add(entry);
    }

    private List<Issue> retryAdopted()
    {
        return ProjectedReferenceRetry.retry(resource, first, validator, computer, CancelIndicator.NullImpl,
            (project, source, toBase) -> pairs.get(source));
    }

    @Test
    public void anOwnFieldOfTheExtensionTypedByAnAdoptedDeclarationResolvesToo()
    {
        var field = adoptedField(false, ref);
        ((MdObject)field.getMdObject()).setObjectBelonging(ObjectBelonging.NATIVE);
        prefix.setComputeDbView(field);
        when(computer.computeDbView(member)).thenReturn(attribute);
        when(validator.validate(any(), any(), any())).thenReturn(List.of());
        assertTrue(retryAdopted().isEmpty());
    }

    @Test
    public void onlyALinkedDeclarationOfTheSameKindQualifies()
    {
        prefix.setComputeDbView(adoptedField(false, ref));
        var local = pairs.get(base);
        local.setObjectBelonging(ObjectBelonging.NATIVE);
        assertSame(first, retryAdopted());
        local.setObjectBelonging(ObjectBelonging.ADOPTED);
        local.setExtendedConfigurationObject(UUID.randomUUID());
        assertSame(first, retryAdopted());
        pair(local, MdClassFactory.eINSTANCE.createChartOfCharacteristicTypes());
        assertSame(first, retryAdopted());
        verifyNoMoreInteractions(computer, validator, checker);
    }

    @Test
    public void inheritedAndExtendedOwnersMergeWithoutCheckedOrNotifyEntries()
    {
        var other = catalogRef();
        var extra = catalogRef();
        var overlay = catalogRef();
        pair((MdObject)EcoreUtil.getRootContainer(overlay), (MdObject)EcoreUtil.getRootContainer(ref));
        var field = adoptedField(false, ref, other);
        prefix.setComputeDbView(field);
        entry(MdPropertyState.CHECKED, catalogRef());
        entry(MdPropertyState.NOTIFY, catalogRef());
        entry(MdPropertyState.EXTENDED, extra);
        var old = member.getComputeDbView();
        var visited = new ArrayList<DbViewFieldFieldDef>();
        when(computer.computeDbView(member)).thenAnswer(call -> {
            visited.add((DbViewFieldFieldDef)prefix.getComputeDbView());
            if (prefix.getComputeDbView() == other) return old;
            return stringField(prefix.getComputeDbView() == overlay ? 10 : 0);
        });
        when(validator.validate(any(), any(), any())).thenAnswer(call -> {
            var merged = (DbViewFieldFieldDef)member.getComputeDbView();
            assertEquals(0, merged.getType().getStringQualifiers().getLength());
            return List.of();
        });
        assertTrue(retryAdopted().isEmpty());
        assertEquals(List.of(overlay, other, extra), visited);
        assertSame(field, prefix.getComputeDbView());
        assertSame(old, member.getComputeDbView());
        assertTrue(prefix.eDeliver());
        assertFalse(member.eDeliver());
    }

    @Test
    public void incompleteCompositeDoesNotInstallAPartialResult()
    {
        var unavailable = catalogRef();
        prefix.setComputeDbView(adoptedField(false, ref, unavailable));
        unavailable.setName("Other");
        var old = member.getComputeDbView();
        when(computer.computeDbView(member)).thenReturn(attribute);
        assertSame(first, retryAdopted());
        verify(computer).computeDbView(member);
        verifyNoMoreInteractions(validator);
        assertSame(old, member.getComputeDbView());
    }

    @Test
    public void mismatchedCatalogLinkCannotSupplyMembers()
    {
        var local = (MdObject)EcoreUtil.getRootContainer(catalogRef());
        pair(local, (MdObject)EcoreUtil.getRootContainer(ref));
        local.setExtendedConfigurationObject(UUID.randomUUID());
        prefix.setComputeDbView(adoptedField(false, ref));
        assertSame(first, retryAdopted());
        verifyNoMoreInteractions(computer, validator);
    }

    @Test
    public void scalarOnlyAndWrongMemberKeepTheNativeError()
    {
        prefix.setComputeDbView(adoptedField(false, stringField(10)));
        var broad = McoreFactory.eINSTANCE.createTypeSet();
        broad.setName("AnyRef");
        var checked = MdClassExtensionFactory.eINSTANCE.createTypeExtension();
        checked.setState(MdPropertyState.CHECKED);
        checked.setType(broad);
        additions.getTypes().add(checked);
        entry(MdPropertyState.NOTIFY, ref);
        assertSame(first, retryAdopted());
        verifyNoMoreInteractions(computer);
        entry(MdPropertyState.EXTENDED, ref);
        member.setContent("NoSuch1598");
        when(computer.computeDbView(member)).thenReturn(attribute);
        assertSame(first, retryAdopted());
        verify(computer).computeDbView(member);
        verifyNoMoreInteractions(validator);
    }

    @Test
    public void characteristicAndIntermediateDefinedTypeResolveInsideOut()
    {
        var field = adoptedField(true, ref);
        prefix.setComputeDbView(field);
        var next = catalogRef();
        var middle = adoptedField(false, next);
        middle.setName("Attribute");
        var old = member.getComputeDbView();
        outer.setComputeDbView(old);
        outer.setContent("\u041a\u043e\u0434");
        attribute.setNameRu(outer.getContent());
        when(miss.getUriToProblem()).thenReturn(resource.getURI().appendFragment("outer"));
        when(computer.computeDbView(member)).thenAnswer(call -> {
            assertSame(ref, prefix.getComputeDbView());
            return middle;
        });
        when(computer.computeDbView(outer)).thenAnswer(call -> {
            assertSame(next, member.getComputeDbView());
            return attribute;
        });
        when(validator.validate(any(), any(), any())).thenAnswer(call -> {
            assertSame(middle, member.getComputeDbView());
            assertSame(attribute, outer.getComputeDbView());
            return List.of();
        });
        assertTrue(retryAdopted().isEmpty());
        verify(validator).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
        assertSame(field, prefix.getComputeDbView());
        assertSame(old, member.getComputeDbView());
        assertSame(old, outer.getComputeDbView());
    }

    @Test
    public void adoptedLookupRestoresCachesOnFailureAndCancellation()
    {
        var field = adoptedField(false, ref);
        prefix.setComputeDbView(field);
        var old = member.getComputeDbView();
        when(computer.computeDbView(member)).thenReturn(attribute).thenAnswer(call -> {
            member.setComputeDbView(attribute);
            member.eSetDeliver(true);
            throw new OperationCanceledException();
        });
        when(validator.validate(any(), any(), any())).thenThrow(new IllegalStateException());
        assertSame(first, retryAdopted());
        assertSame(field, prefix.getComputeDbView());
        assertSame(old, member.getComputeDbView());
        assertTrue(prefix.eDeliver());
        assertFalse(member.eDeliver());
        assertThrows(OperationCanceledException.class, this::retryAdopted);
        assertSame(field, prefix.getComputeDbView());
        assertSame(old, member.getComputeDbView());
        assertTrue(prefix.eDeliver());
        assertFalse(member.eDeliver());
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

    private void infer(MultiPartCommonExpression expression, DbViewFieldFieldDef... owners)
    {
        var types = McoreFactory.eINSTANCE.createTypeDescription();
        for (var owner : owners) types.getTypes().addAll(owner.getType().getTypes());
        var inferred = new IExpressionTypeChecker.CheckResult();
        inferred.expressionTypeResult = new TypeDescriptionSource(types);
        doReturn(inferred).when(checker).checkType(expression, false);
    }

    @Test
    public void compositeTriesBothOwnersAndKeepsTheSecondNativeVerdict()
    {
        var other = catalogRef();
        infer(prefix, other, ref);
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
        assertFalse(result.toJson().contains(QueryValidationService.INHERITED_CHECK_TIMED_OUT));
        verify(computer, times(2)).computeDbView(member);
        verify(validator, times(2)).validate(resource, CheckMode.ALL, CancelIndicator.NullImpl);
        assertSame(old, member.getComputeDbView());
    }

    @Test
    public void bothOwnerOrdersMergeUnlimitedStringsWithoutChangingSharedFields()
    {
        var other = catalogRef();
        var limited = stringField(100);
        var unlimited = stringField(0);
        var table = (Table)ref.eContainer();
        table.getFields().add(limited);
        var metadata = MdClassFactory.eINSTANCE.createCatalog();
        limited.setMdObject(metadata);
        unlimited.setMdObject(metadata);
        var limitedType = limited.getType();
        var unlimitedType = unlimited.getType();
        when(computer.computeDbView(member)).thenAnswer(call ->
            prefix.getComputeDbView() == ref ? limited : unlimited);
        when(validator.validate(any(), any(), any())).thenAnswer(call -> {
            var merged = (DbViewFieldFieldDef)member.getComputeDbView();
            assertNotSame(limited, merged);
            assertNotSame(unlimited, merged);
            assertNull(merged.eContainer());
            assertNull(merged.eResource());
            assertEquals(IBmObject.BM_NULL_ID, ((IBmObject)merged).bmGetId());
            assertEquals("Attribute", merged.getName());
            assertSame(metadata, merged.getMdObject());
            assertEquals("original", ((IBmObject)merged).bmGetProperty(DbViewElementSource.ORIGINAL_ELEMENT_PATH));
            assertEquals(1, merged.getType().getTypes().size());
            assertEquals(0, merged.getType().getStringQualifiers().getLength());
            return List.of();
        });
        infer(prefix, ref, other);
        assertTrue(retry(CancelIndicator.NullImpl).isEmpty());
        infer(prefix, other, ref);
        assertTrue(retry(CancelIndicator.NullImpl).isEmpty());
        verify(computer, times(4)).computeDbView(member);
        assertSame(table, limited.eContainer());
        assertSame(limitedType, limited.getType());
        assertSame(unlimitedType, unlimited.getType());
        assertEquals(100, limitedType.getStringQualifiers().getLength());
        assertEquals(0, unlimitedType.getStringQualifiers().getLength());
    }

    private static DbViewFieldFieldDef stringField(int length)
    {
        var field = DbViewFactory.eINSTANCE.createDbViewFieldFieldDef();
        field.setName("Attribute");
        var string = McoreFactory.eINSTANCE.createType();
        string.setName("String");
        field.setType(McoreFactory.eINSTANCE.createTypeDescription());
        field.getType().getTypes().add(string);
        field.getType().setStringQualifiers(McoreFactory.eINSTANCE.createStringQualifiers());
        field.getType().getStringQualifiers().setLength(length);
        ((IBmObject)field).bmSetProperty(DbViewElementSource.ORIGINAL_ELEMENT_PATH, "original");
        return field;
    }

    @Test
    public void repairedReferenceAlsoMergesEveryMatchingOwner()
    {
        var other = catalogRef();
        var left = catalogRef();
        var right = catalogRef();
        left.getType().getTypes().get(0).setName("CatalogRef.Left");
        right.getType().getTypes().get(0).setName("CatalogRef.Right");
        var leftField = EcoreUtil.copy(left);
        var rightField = EcoreUtil.copy(right);
        leftField.setName("Attribute");
        rightField.setName("Attribute");
        infer(prefix, ref, other);
        outer.setContent("Attribute");
        outer.setComputeDbView(member.getComputeDbView());
        when(miss.getUriToProblem()).thenReturn(resource.getURI().appendFragment("outer"));
        when(computer.computeDbView(member)).thenAnswer(call ->
            prefix.getComputeDbView() == ref ? leftField : rightField);
        when(checker.checkType(member, false)).thenAnswer(call -> {
            var inferred = new IExpressionTypeChecker.CheckResult();
            inferred.expressionTypeResult = new TypeDescriptionSource(
                ((DbViewFieldFieldDef)member.getComputeDbView()).getType());
            return inferred;
        });
        var limited = stringField(100);
        var unlimited = stringField(0);
        when(computer.computeDbView(outer)).thenAnswer(call ->
            member.getComputeDbView() == right ? unlimited : limited);
        when(validator.validate(any(), any(), any())).thenAnswer(call -> {
            assertEquals(2, ((DbViewFieldFieldDef)member.getComputeDbView()).getType().getTypes().size());
            assertEquals(0, ((DbViewFieldFieldDef)outer.getComputeDbView()).getType().getStringQualifiers().getLength());
            return List.of();
        });
        assertTrue(retry(CancelIndicator.NullImpl).isEmpty());
        verify(computer, times(2)).computeDbView(outer);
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
        infer(member);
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
    public void deadlineDuringResolutionKeepsCompletedFirstDiagnostics()
    {
        var clock = new AtomicLong();
        var budget = timedBudget(clock, CancelIndicator.NullImpl);
        when(miss.getLineNumber()).thenReturn(8);
        when(miss.getColumn()).thenReturn(12);
        when(validator.validate(any(), any(), any())).thenReturn(first);
        when(computer.computeDbView(member)).thenAnswer(call -> {
            clock.set(TimeUnit.SECONDS.toNanos(31));
            throw new OperationCanceledException();
        });
        var result = budget.finish(QueryValidationService.inspect(resource, validator, computer, false, budget), false);
        verify(computer).computeDbView(member);
        verify(validator).validate(resource, CheckMode.ALL, budget);
        assertTrue(result.available());
        assertEquals(QueryValidationService.State.INVALID, result.state());
        assertTrue(result.toJson().contains("localized diagnostic"));
        assertTrue(result.toJson().contains("\"line\":8"));
        assertTrue(result.toJson().contains("\"column\":12"));
        assertTrue(result.toJson().contains(QueryValidationService.INHERITED_CHECK_TIMED_OUT));
    }

    @Test
    public void deadlineDiscardsPartialSecondPassButCallerCancellationStillWins()
    {
        var clock = new AtomicLong();
        var canceled = new AtomicBoolean();
        var budget = timedBudget(clock, canceled::get);
        when(computer.computeDbView(member)).thenReturn(attribute);
        when(validator.validate(any(), any(), any())).thenReturn(first).thenAnswer(call -> {
            clock.set(TimeUnit.SECONDS.toNanos(31));
            return List.of();
        });
        var result = QueryValidationService.inspect(resource, validator, computer, true, budget);
        verify(validator, times(2)).validate(resource, CheckMode.ALL, budget);
        assertTrue(budget.finish(result, true).available());
        assertEquals(QueryValidationService.State.INVALID, result.state());
        assertTrue(result.toJson().contains("localized diagnostic"));
        assertTrue(result.toJson().contains(QueryValidationService.INHERITED_CHECK_TIMED_OUT));
        canceled.set(true);
        assertFalse(budget.finish(result, true).available());
    }

    private static QueryValidationService.Budget timedBudget(AtomicLong clock, CancelIndicator cancellation)
    {
        var service = new QueryValidationService()
        {
            @Override protected long nanoTime() { return clock.get(); }
        };
        return service.new Budget(cancellation);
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
