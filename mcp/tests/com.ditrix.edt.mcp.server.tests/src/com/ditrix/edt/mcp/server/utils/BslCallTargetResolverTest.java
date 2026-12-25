/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Match.*;
import static org.junit.Assert.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.xtext.service.OperationCanceledError;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.model.StaticFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.BslContextDefFactory;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Target;

/** In-memory EDT ASTs and source wrappers; no workspace, UI, Mockito or OSGi mocks. */
public class BslCallTargetResolverTest
{
    private static final BslFactory BSL = BslFactory.eINSTANCE;
    private static final String MANAGER = "Documents/QueryOrder/ManagerModule.bsl";
    private static final String OBJECT = "Documents/QueryOrder/ObjectModule.bsl";
    private final BslCallTargetResolver unavailable = new BslCallTargetResolver((access, expired) -> List.of());

    public static Invocation managerCall(String collection, String owner, String name)
    {
        var root = BSL.createStaticFeatureAccess(); root.setName(collection);
        var object = BSL.createDynamicFeatureAccess(); object.setName(owner); object.setSource(root);
        var access = BSL.createDynamicFeatureAccess(); access.setName(name); access.setSource(object);
        var call = BSL.createInvocation(); call.setMethodAccess(access);
        return call;
    }

    public static Invocation variableCall(String variable, String name)
    {
        var root = BSL.createStaticFeatureAccess(); root.setName(variable);
        var access = BSL.createDynamicFeatureAccess(); access.setName(name); access.setSource(root);
        var call = BSL.createInvocation(); call.setMethodAccess(access);
        return call;
    }

    public static Module moduleWithCall(Invocation call)
    {
        var module = BSL.createModule();
        var method = BSL.createProcedure(); method.setName("Caller"); method.setExport(true);
        var statement = BSL.createSimpleStatement(); statement.setLeft(call);
        method.getStatements().add(statement); module.getMethods().add(method);
        var resource = new ResourceImpl(uri("CommonModules/OK/Module.bsl"));
        new ResourceSetImpl().getResources().add(resource); resource.getContents().add(module);
        return module;
    }

    public static URI uri(String path)
    {
        return URI.createPlatformResourceURI("TestConfiguration/src/" + path, true);
    }

    private static Target target(String path)
    {
        return new Target(uri(path).appendFragment("//@methods.0"), "Probe1094", path, true);
    }

    private static FeatureEntry entry(EObject feature)
    {
        var entry = BSL.createFeatureEntry(); entry.setFeature(feature); return entry;
    }

    private static Method declaration(String path)
    {
        var module = BSL.createModule();
        var method = BSL.createProcedure(); method.setName("Probe1094"); module.getMethods().add(method);
        new ResourceImpl(uri(path)).getContents().add(module); return method;
    }

    @Test
    public void managerCollectionsUseBothDialectsAndProgrammaticNames()
    {
        String[][] pairs = {
            {"Documents", "Документы"}, {"Catalogs", "Справочники"},
            {"InformationRegisters", "РегистрыСведений"}, {"AccumulationRegisters", "РегистрыНакопления"},
            {"AccountingRegisters", "РегистрыБухгалтерии"}, {"CalculationRegisters", "РегистрыРасчета"},
            {"ExchangePlans", "ПланыОбмена"}, {"ChartsOfAccounts", "ПланыСчетов"},
            {"ChartsOfCharacteristicTypes", "ПланыВидовХарактеристик"},
            {"ChartsOfCalculationTypes", "ПланыВидовРасчета"},
            {"BusinessProcesses", "БизнесПроцессы"}, {"Tasks", "Задачи"},
            {"Reports", "Отчеты"}, {"DataProcessors", "Обработки"}, {"Enums", "Перечисления"},
            {"SettingsStorages", "ХранилищаНастроек"}, {"DocumentJournals", "ЖурналыДокументов"},
            {"FilterCriteria", "КритерииОтбора"}
        };
        for (String[] pair : pairs)
        {
            String path = pair[0] + "/Заказ/ManagerModule.bsl";
            var target = new Target(uri(path).appendFragment("m"), "Проверка", path, true);
            for (String collection : pair)
            {
                var call = managerCall(collection.toUpperCase(java.util.Locale.ROOT), "заказ", "проверка");
                assertEquals(collection, MATCH, unavailable.resolve(call, () -> false).match(target, false));
            }
        }
    }

    @Test
    public void managerFallbackRejectsWrongOwnerCollectionModuleKindAndNonExport()
    {
        var call = managerCall("Documents", "QueryOrder", "Probe1094");
        var resolved = unavailable.resolve(call, () -> false);
        assertEquals(MATCH, resolved.match(target(MANAGER), false));
        assertEquals(NO_MATCH, resolved.match(target(OBJECT), false));
        assertEquals(NO_MATCH, resolved.match(target("Catalogs/QueryOrder/ManagerModule.bsl"), false));
        assertEquals(NO_MATCH, resolved.match(target("Documents/Other/ManagerModule.bsl"), false));
        assertEquals(NO_MATCH, resolved.match(new Target(target(MANAGER).uri(), "Probe1094", MANAGER, false), false));
        assertEquals(UNRESOLVED, unavailable.resolve(managerCall("Document", "QueryOrder", "Probe1094"),
            () -> false).match(target(MANAGER), false));
        assertEquals(NO_MATCH, unavailable.resolve(managerCall("Documents", "Friendly synonym", "Probe1094"),
            () -> false).match(target(MANAGER), false));
    }

    @Test
    public void unresolvedVariablesMayHoldObjectsOrManagers()
    {
        for (String receiver : List.of("DocObject", "Объект", "QueryOrder", "Documents", "Документы"))
        {
            var resolved = unavailable.resolve(variableCall(receiver, "Probe1094"), () -> false);
            assertEquals(receiver, UNRESOLVED, resolved.match(target(OBJECT), false));
            assertEquals(receiver, UNRESOLVED, resolved.match(target(MANAGER), false));
            assertEquals(receiver, UNRESOLVED,
                resolved.match(target("Catalogs/QueryOrder/ManagerModule.bsl"), false));
        }
    }

    @Test
    public void unresolvedNestedReceiversStillLeaveManagerCompletenessUnknown()
    {
        var resolved = unavailable.resolve(managerCall("Unknown", "QueryOrder", "Probe1094"), () -> false);
        assertEquals(UNRESOLVED, resolved.match(target(MANAGER), false));
        assertEquals(UNRESOLVED, resolved.match(target(OBJECT), false));
    }

    @Test
    public void suppliedObjectIdentityIsMatchedOnceAcrossSameNameTargets()
    {
        // This seam supplies a resolved identity; it does not prove EDT infers a variable's type.
        AtomicInteger resolutions = new AtomicInteger();
        Method method = declaration(OBJECT);
        var resolver = new BslCallTargetResolver((access, expired) -> {
            resolutions.incrementAndGet(); return List.of(entry(method));
        });
        var call = variableCall("DocObject", "Probe1094");
        assertFalse(((DynamicFeatureAccess)call.getMethodAccess()).isSetFeatureEntries());
        var resolved = resolver.resolve(call, () -> false);
        assertEquals(MATCH, resolved.match(target(OBJECT), false));
        assertEquals(NO_MATCH, resolved.match(target(MANAGER), false));
        assertEquals(1, resolutions.get());
    }

    @Test
    public void emptyButSetCacheAlsoTriggersResolver()
    {
        var call = variableCall("DocObject", "Probe1094");
        ((DynamicFeatureAccess)call.getMethodAccess()).getFeatureEntries().clear();
        AtomicInteger resolutions = new AtomicInteger();
        var resolver = new BslCallTargetResolver((access, expired) -> {
            resolutions.incrementAndGet(); return List.of(entry(declaration(OBJECT)));
        });
        assertEquals(MATCH, resolver.resolve(call, () -> false).match(target(OBJECT), false));
        assertEquals(1, resolutions.get());
    }

    @Test
    public void populatedEntriesDoNotInvokeResolverAndSemanticNegativeOverridesShape()
    {
        var call = managerCall("Documents", "QueryOrder", "Probe1094");
        ((DynamicFeatureAccess)call.getMethodAccess()).getFeatureEntries().add(entry(declaration(OBJECT)));
        var resolver = new BslCallTargetResolver((access, expired) -> {
            throw new AssertionError("cached semantic answer must win");
        });
        var resolved = resolver.resolve(call, () -> false);
        assertEquals(NO_MATCH, resolved.match(target(MANAGER), false));
        assertEquals(MATCH, resolved.match(target(OBJECT), false));
    }

    @Test
    public void exportedWrapperUsesSourceUriIncludingProjectModuleAndFragment()
    {
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(target(MANAGER).uri());
        assertNotEquals(target(MANAGER).uri(), org.eclipse.emf.ecore.util.EcoreUtil.getURI(wrapper));
        var resolver = new BslCallTargetResolver((access, expired) -> List.of(entry(wrapper)));
        var call = variableCall("AnyReceiver", "Probe1094");
        var resolved = resolver.resolve(call, () -> false);
        assertEquals(MATCH, resolved.match(target(MANAGER), false));
        assertEquals(NO_MATCH, resolved.match(target(OBJECT), false));
        assertEquals(NO_MATCH, resolved.match(new Target(target(MANAGER).uri().trimFragment().appendFragment("other"),
            "Probe1094", MANAGER, true), false));
        assertEquals(NO_MATCH, resolved.match(new Target(URI.createPlatformResourceURI(
            "OtherProject/src/" + MANAGER, true).appendFragment("//@methods.0"), "Probe1094", MANAGER, true), false));
    }

    @Test
    public void missingWrapperSourceIsUnresolvedAndMixedEntriesKeepUncertainty()
    {
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        var resolver = new BslCallTargetResolver((access, expired) ->
            List.of(entry(wrapper), entry(declaration(OBJECT))));
        var resolved = resolver.resolve(variableCall("x", "Probe1094"), () -> false);
        assertEquals(UNRESOLVED, resolved.match(target(MANAGER), false));
        assertEquals(MATCH, resolved.match(target(OBJECT), false));
    }

    @Test
    public void uriConverterNormalizesWithoutDroppingMethodFragment()
    {
        var call = variableCall("obj", "Probe1094");
        var module = moduleWithCall(call);
        URI alias = URI.createURI("alias:/manager");
        module.eResource().getResourceSet().getURIConverter().getURIMap().put(alias, uri(MANAGER));
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(alias.appendFragment("//@methods.0"));
        var resolver = new BslCallTargetResolver((access, expired) -> List.of(entry(wrapper)));
        assertEquals(MATCH, resolver.resolve(call, () -> false).match(target(MANAGER), false));
    }

    @Test
    public void resolverAbsentOrFailedLeavesUnknownVariableUnresolved()
    {
        var call = variableCall("obj", "Probe1094");
        assertEquals(UNRESOLVED, new BslCallTargetResolver().resolve(call, () -> false).match(target(OBJECT), false));
        var failed = new BslCallTargetResolver((access, expired) -> {
            throw new IllegalStateException("unavailable");
        });
        assertEquals(UNRESOLVED, failed.resolve(call, () -> false).match(target(OBJECT), false));
        assertEquals(MATCH, failed.resolve(managerCall("Documents", "QueryOrder", "Probe1094"),
            () -> false).match(target(MANAGER), false));
    }

    @Test
    public void expiredBudgetDoesNotStartResolution()
    {
        var resolver = new BslCallTargetResolver((access, expired) -> { throw new AssertionError("expired"); });
        var call = variableCall("obj", "Probe1094");
        assertEquals(UNRESOLVED, resolver.resolve(call, () -> true).match(target(OBJECT), false));
    }

    @Test(expected = OperationCanceledException.class)
    public void cancellationEscapes()
    {
        var resolver = new BslCallTargetResolver((access, expired) -> { throw new OperationCanceledException(); });
        resolver.resolve(variableCall("obj", "Probe1094"), () -> false);
    }

    @Test
    public void deadlineCancellationCanReturnPartialTraversal()
    {
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var resolver = new BslCallTargetResolver((access, signal) -> {
            expired.set(true); throw new OperationCanceledException();
        });
        assertEquals(UNRESOLVED, resolver.resolve(variableCall("obj", "Probe1094"), expired::get)
            .match(target(OBJECT), false));
        assertTrue(expired.get());
    }

    @Test
    public void xtextDeadlineCancellationCanReturnPartialTraversal()
    {
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var resolver = new BslCallTargetResolver((access, signal) -> {
            expired.set(true);
            throw new OperationCanceledError(new OperationCanceledException());
        });
        var result = resolver.resolve(variableCall("obj", "Probe1094"), expired::get); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(UNRESOLVED, result.match(target(OBJECT), false));
        assertFalse(result.hasCompleteSemanticTargets());
        assertTrue(expired.get());
    }

    @Test
    public void xtextActualCancellationEscapesAsOperationCanceledExceptionEvenIfDeadlineAlsoExpires()
    {
        for (boolean interrupted : List.of(false, true))
        {
            var expired = new java.util.concurrent.atomic.AtomicBoolean();
            var error = new OperationCanceledError(new OperationCanceledException());
            var resolver = new BslCallTargetResolver((access, signal) -> {
                if (interrupted)
                {
                    expired.set(true);
                    Thread.currentThread().interrupt();
                }
                throw error;
            });
            try
            {
                var canceled = assertThrows(OperationCanceledException.class,
                    () -> resolver.resolve(variableCall("obj", "Probe1094"), expired::get)); //$NON-NLS-1$ //$NON-NLS-2$
                if (interrupted) { assertTrue(Thread.currentThread().isInterrupted()); }
                else { assertSame(error, canceled.getCause()); }
            }
            finally { Thread.interrupted(); }
        }
    }

    @Test
    public void nativeResolverDoesNotCatchOtherErrors()
    {
        var error = new AssertionError();
        var resolver = new BslCallTargetResolver((access, signal) -> { throw error; });
        assertSame(error, assertThrows(AssertionError.class,
            () -> resolver.resolve(variableCall("obj", "Probe1094"), () -> false))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void restartEscapesUnchanged()
    {
        var restart = HeadlessReadFixture.restartNpe();
        var resolver = new BslCallTargetResolver((access, expired) -> { throw restart; });
        try
        {
            resolver.resolve(variableCall("obj", "Probe1094"), () -> false);
            fail("restart must not turn into a missing caller");
        }
        catch (NullPointerException actual) { assertSame(restart, actual); }
    }

    @Test
    public void localAndCommonModuleFallbackRemainAvailable()
    {
        var access = BSL.createStaticFeatureAccess(); access.setName("Probe1094");
        var call = BSL.createInvocation(); call.setMethodAccess(access);
        var resolved = unavailable.resolve(call, () -> false);
        assertEquals(MATCH, resolved.match(target(OBJECT), true));
        assertEquals(UNRESOLVED, resolved.match(target(OBJECT), false));
        var common = "CommonModules/Calc/Module.bsl";
        assertEquals(MATCH, unavailable.resolve(variableCall("Calc", "Probe1094"), () -> false)
            .match(target(common), false));
    }

    @Test
    public void nativeServiceWiringUsesResourceProviderEnvironmentChainAndCancellation()
    {
        var call = variableCall("DocObject", "Probe1094");
        Module module = moduleWithCall(call);
        module.eResource().setURI(URI.createURI("memory:/caller.bsl1094"));
        AtomicInteger computations = new AtomicInteger();
        var expired = new java.util.concurrent.atomic.AtomicBoolean();
        var computer = new com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer()
        {
            @Override
            public List<EObject> dividedIntoParts(DynamicFeatureAccess access)
            {
                assertSame(call.getMethodAccess(), access);
                return List.of(access, access.getSource());
            }

            @Override
            public List<FeatureEntry> getObjectForPartByIndex(List<EObject> parts, int index,
                com._1c.g5.v8.dt.mcore.util.Environments environment, boolean resolve,
                org.eclipse.xtext.util.CancelIndicator cancellation)
            {
                computations.incrementAndGet();
                assertSame(call.getMethodAccess(), parts.get(1));
                assertEquals(1, index); assertTrue(resolve);
                assertEquals(module.getMethods().get(0).environments(), environment);
                assertFalse(cancellation.isCanceled());
                expired.set(true); assertTrue(cancellation.isCanceled());
                return List.of(entry(declaration(OBJECT)));
            }
        };
        var providerType = org.eclipse.xtext.resource.IResourceServiceProvider.class;
        var provider = java.lang.reflect.Proxy.newProxyInstance(providerType.getClassLoader(),
            new Class<?>[] {providerType}, (proxy, method, args) -> {
                if (method.getName().equals("get"))
                {
                    assertSame(computer.getClass().getSuperclass(), args[0]); return computer;
                }
                if (method.getReturnType() == boolean.class) { return true; }
                return null;
            });
        var registry = org.eclipse.xtext.resource.IResourceServiceProvider.Registry.INSTANCE.getExtensionToFactoryMap();
        Object previous = registry.put("bsl1094", provider);
        try
        {
            assertEquals(MATCH, new BslCallTargetResolver().resolve(call, expired::get).match(target(OBJECT), false));
            assertEquals(1, computations.get());
        }
        finally
        {
            if (previous == null) { registry.remove("bsl1094"); }
            else { registry.put("bsl1094", previous); }
        }
    }

    @Test
    public void absoluteModulePathsUseTheSameBoundedFallback()
    {
        var target = new Target(target(MANAGER).uri(), "Probe1094",
            "/stand/src/tests/TestConfiguration/src/" + MANAGER, true);
        assertEquals(MANAGER, target.modulePath());
        assertEquals(MATCH, unavailable.resolve(managerCall("Documents", "QueryOrder", "Probe1094"),
            () -> false).match(target, false));
    }

    @Test
    public void shadowedCollectionAndCommonModuleNamesDoNotProduceEdges()
    {
        var call = managerCall("Documents", "QueryOrder", "Probe1094");
        var module = moduleWithCall(call);
        var parameter = BSL.createFormalParam(); parameter.setName("Documents");
        module.getMethods().get(0).getFormalParams().add(parameter);
        assertEquals(UNRESOLVED, unavailable.resolve(call, () -> false).match(target(MANAGER), false));
        var common = variableCall("Calc", "Probe1094");
        var variable = BSL.createImplicitVariable(); variable.setName("Calc");
        ((StaticFeatureAccess)((DynamicFeatureAccess)common.getMethodAccess()).getSource())
            .getFeatureEntries().add(entry(variable));
        assertEquals(UNRESOLVED, unavailable.resolve(common, () -> false)
            .match(target("CommonModules/Calc/Module.bsl"), false));
    }
    @Test
    public void assignmentAndLoopBindImplicitLocalsEvenBeforeDerivedStateIsInstalled()
    {
        Target method = target("CommonModules/Calc/Module.bsl");
        var call = variableCall("CALC", method.name());
        var scope = moduleWithCall(call).getMethods().get(0);
        assertEquals(MATCH, unavailable.resolve(call, () -> false).match(method, false));

        var left = BSL.createStaticFeatureAccess();
        left.setName("Calc");
        var assignment = BSL.createSimpleStatement();
        assignment.setLeft(left);
        assignment.setRight(BSL.createUndefinedLiteral());
        scope.getStatements().add(0, assignment);
        assertEquals(UNRESOLVED, unavailable.resolve(call, () -> false).match(method, false));

        scope.getStatements().remove(0);
        var loop = BSL.createForEachStatement();
        loop.setVariableAccess(left);
        scope.getStatements().add(0, loop);
        assertEquals(UNRESOLVED, unavailable.resolve(call, () -> false).match(method, false));
        left.setName("Another");
        assertEquals(MATCH, unavailable.resolve(call, () -> false).match(method, false));
    }

    @Test
    public void topLevelEdtManagerKindsAreCoveredByTheFallbackCatalogue()
    {
        var configuration = com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage.eINSTANCE.getConfiguration();
        var kinds = new java.util.HashSet<String>();
        for (var reference : configuration.getEAllReferences())
        {
            var kind = reference.getEReferenceType();
            if (kind.getEStructuralFeature("managerModule") == null)
            {
                continue;
            }
            var type = MetadataTypeUtils.resolve(kind.getName());
            assertNotNull(kind.getName(), type);
            String module = type == MetadataTypeUtils.MetadataTypeInfo.CONSTANT
                ? "ValueManagerModule.bsl" : "ManagerModule.bsl";
            String path = type.getDirectoryName() + "/Заказ/" + module;
            for (String collection : List.of(type.getEnglishPlural()))
            {
                var call = managerCall(collection, "Заказ", "Probe1094");
                assertEquals(kind.getName(), MATCH, unavailable.resolve(call, () -> false)
                    .match(target(path), false));
            }
            kinds.add(kind.getName());
        }
        assertEquals("EDT top-level manager kind count changed; audit the catalogue", 19, kinds.size());
    }

    @Test
    public void constantsUseValueManagerAndDoNotProveTheOtherManagerAbsent()
    {
        for (String collection : List.of("Constants", "Константы"))
        {
            var resolved = unavailable.resolve(managerCall(collection, "Настройка", "Probe1094"), () -> false);
            assertEquals(MATCH, resolved.match(target("Constants/Настройка/ValueManagerModule.bsl"), false));
            assertEquals(UNRESOLVED, resolved.match(target("Constants/Настройка/ManagerModule.bsl"), false));
            assertEquals(NO_MATCH, resolved.match(target("Constants/Другая/ValueManagerModule.bsl"), false));
            assertEquals(NO_MATCH, resolved.match(target("Constants/Настройка/ObjectModule.bsl"), false));
            assertEquals(UNRESOLVED, resolved.match(target("Constants/Настройка/UnknownModule.bsl"), false));
        }
    }

    @Test
    public void nonstandardSourceRootPreservesRelativeAndAbsoluteTargetPaths()
    {
        for (String path : List.of(MANAGER, "CommonModules/Calc/Module.bsl"))
        {
            URI uri = URI.createPlatformResourceURI("Project/config/" + path, true).appendFragment("m");
            var call = path.equals(MANAGER) ? managerCall("Documents", "QueryOrder", "Probe1094")
                : variableCall("Calc", "Probe1094");
            for (String input : List.of(path, "/stand/Project/config/" + path))
            {
                var target = new Target(uri, "Probe1094", input, true);
                assertEquals(path, target.modulePath());
                assertEquals(MATCH, unavailable.resolve(call, () -> false).match(target, false));
            }
        }
    }

    @Test
    public void indexedManagerRequiresSemanticResolutionAndHasNoShapeShortcut()
    {
        var root = BSL.createStaticFeatureAccess(); root.setName("Documents");
        var index = BSL.createIndexAccess(); index.setSource(root);
        var access = BSL.createDynamicFeatureAccess(); access.setName("Probe1094"); access.setSource(index);
        var call = BSL.createInvocation(); call.setMethodAccess(access);
        assertEquals(UNRESOLVED, unavailable.resolve(call, () -> false).match(target(MANAGER), false));
    }

    @Test
    public void unsupportedNestedExternalDataManagersRemainUnresolved()
    {
        // EDT also has Table/Cube/DimensionTable managers under ExternalDataSources, not at
        // the configuration root. This three-part fallback cannot prove their receiver types.
        var resolved = unavailable.resolve(managerCall("Tables", "T", "Probe1094"), () -> false);
        assertEquals(UNRESOLVED, resolved.match(
            target("ExternalDataSources/Source/Tables/T/ManagerModule.bsl"), false));
    }

}
