// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.LifetimeFixture;
import com.ditrix.edt.mcp.server.bridge.IEdtMcpBridge;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.NotReadyReason;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectStateResult;

public class CoreSemanticHostTest
{
    @Test public void serviceIsPublishedAndProviderIsTrackedDynamically()
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var host = new CoreSemanticHost(context, null);
        try (host) {
            host.publish(context);
            var reference = context.getServiceReference(SemanticHost.class);
            assertNotNull(reference);
            assertSame(host, context.getService(reference));
            context.ungetService(reference);
            assertNull(host.searchService());

            var provider = mock(SemanticSearchService.class);
            var registration = context.registerService(SemanticSearchService.class, provider, null);
            try { assertSame(provider, host.searchService()); }
            finally { registration.unregister(); }
            assertNull(host.searchService());
        }
        assertNull(context.getServiceReference(SemanticHost.class));
    }
    @Test public void closeQuiescesBeforeUnregisterAndReleasesJobSourcesInBothHostKinds()
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        for (boolean headless : new boolean[] { false, true }) {
            try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { });
                 var host = new CoreSemanticHost(context, headless ? lifetime : null)) {
                host.publish(context);
                var source = mock(com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource.class);
                var registration = host.registerJobSource(source);
                var lease = host.acquireLease(() -> fail("Unexpected expiry"));
                var calls = new java.util.concurrent.atomic.AtomicInteger();
                var callback = host.registerPreDrain(() -> {
                    assertNotNull(context.getServiceReference(SemanticHost.class));
                    calls.incrementAndGet();
                    lease.close();
                });
                host.close();
                assertEquals(1, calls.get());
                assertNull(context.getServiceReference(SemanticHost.class));
                com.ditrix.edt.mcp.server.utils.SemanticJobs.await("closed-source", 0);
                org.mockito.Mockito.verifyZeroInteractions(source);
                assertThrows(IllegalStateException.class, () -> host.acquireLease(() -> { }));
                assertThrows(IllegalStateException.class, () -> host.registerJobSource(source));
                assertThrows(IllegalStateException.class, () -> host.registerPreDrain(() -> { }));
                assertThrows(IllegalStateException.class, () -> host.readBatch("P", "read", (tx, monitor) -> null));
                assertThrows(IllegalStateException.class, () -> host.loadModule("P", "module"));
                assertThrows(IllegalStateException.class, () -> host.moduleFingerprint("P", "module"));
                assertThrows(IllegalStateException.class, host::kind);
                assertThrows(IllegalStateException.class, host::searchService);
                host.close(); callback.close(); callback.close(); registration.close(); registration.close();
                assertEquals(1, calls.get());
            }
        }
    }

    @Test public void closeWaitsForForceReleaseBeforeUnregistering() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var timers = new java.util.concurrent.LinkedBlockingQueue<Runnable>();
        var warnings = new java.util.concurrent.CopyOnWriteArrayList<String>();
        HeadlessLifetime.Timer timer = (task, delay) -> { timers.add(task); return () -> { }; };
        try (var lifetime = LifetimeFixture.withCallbackBudget(timer,
                 java.time.Duration.ofMillis(30), warnings::add);
             var host = new CoreSemanticHost(context, lifetime)) {
            host.publish(context);
            var lease = host.acquireLease(() -> fail("Unexpected expiry"));
            assertNotNull(timers.poll());
            var callback = new java.util.concurrent.CountDownLatch(1);
            host.registerPreDrain(callback::countDown);
            var closed = new java.util.concurrent.CountDownLatch(1);
            var closer = new Thread(() -> { host.close(); closed.countDown(); });
            closer.start();
            try {
                assertTrue(callback.await(5, java.util.concurrent.TimeUnit.SECONDS));
                var grace = timers.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(grace);
                assertNotNull(context.getServiceReference(SemanticHost.class));
                assertEquals(1, closed.getCount());
                grace.run();
                assertTrue(closed.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertNull(context.getServiceReference(SemanticHost.class));
                assertEquals(1, warnings.size());
            } finally { lease.close(); closer.join(5000); }
        }
    }
    private static BundleContext registrationStub(
        java.util.concurrent.Callable<org.osgi.framework.ServiceRegistration<SemanticHost>> register)
    {
        return (BundleContext) Proxy.newProxyInstance(BundleContext.class.getClassLoader(),
            new Class<?>[] { BundleContext.class }, (proxy, method, args) -> {
                assertEquals("registerService", method.getName());
                assertEquals(SemanticHost.class, args[0]);
                return register.call();
            });
    }

    @Test public void publicationAllowsProviderActivationOnAnotherThread() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var check = new FutureTask<>(host::searchService);
                var thread = new Thread(check);
                thread.setDaemon(true);
                thread.start();
                check.get(5, TimeUnit.SECONDS);
                return context.registerService(SemanticHost.class, host, null);
            });
            host.publish(stub);
            assertNotNull(context.getServiceReference(SemanticHost.class));
        }
        assertNull(context.getServiceReference(SemanticHost.class));
    }

    @Test public void closeRacingPublicationUnregistersTheLateService() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var registration = context.registerService(SemanticHost.class, host, null);
                var close = new FutureTask<Void>(host::close, null);
                var thread = new Thread(close);
                thread.setDaemon(true);
                thread.start();
                try {
                    close.get(5, TimeUnit.SECONDS);
                    return registration;
                } catch (Exception e) {
                    registration.unregister();
                    throw e;
                }
            });
            host.publish(stub);
            assertNull(context.getServiceReference(SemanticHost.class));
        }
    }

    @Test public void lateRegistrationAlreadyWithdrawnByTheFrameworkDoesNotFailPublish() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        try (var host = new CoreSemanticHost(context, null)) {
            var stub = registrationStub(() -> {
                var registration = context.registerService(SemanticHost.class, host, null);
                host.close();
                registration.unregister();
                return registration;
            });
            host.publish(stub);
            assertNull(context.getServiceReference(SemanticHost.class));
        }
    }

    @Test public void bothStartupEntryPointsUseTheSemanticBridgeOwner() throws Exception
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        String relative = "bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/Activator.java";
        while (root != null && !Files.isRegularFile(root.resolve(relative))) {
            root = root.getParent();
        }
        assertNotNull("Cannot locate Activator source", root);
        String source = Files.readString(root.resolve(relative));
        String gui = source.substring(source.indexOf("public void start(BundleContext context)"),
            source.indexOf("void startHeadlessCore("));
        String headless = source.substring(source.indexOf("void startHeadlessCore("),
            source.indexOf("public ProjectRestartEvidence getProjectRestartEvidence()"));
        assertTrue(gui.contains("startSemanticBridge(context, null, () -> orchestrator.start(headless), true)"));
        assertTrue(headless.contains("startSemanticBridge(context, lifetime, () -> orchestrator.start(true), true)"));
        assertTrue(headless.contains("rollbackSemanticBridge(e)"));
        assertFalse(gui.contains("publishBridge("));
        assertFalse(headless.contains("publishBridge("));
    }

    @Test public void bridgePublicationSeesTrackedProviderAndFailedStartupRollsBack() throws Exception
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var provider = mock(SemanticSearchService.class);
        var providerRegistration = context.registerService(SemanticSearchService.class, provider, null);
        try {
            for (boolean headless : new boolean[] { false, true }) {
                try (var lifetime = new HeadlessLifetime(java.time.Duration.ZERO, () -> { })) {
                    var activator = new Activator();
                    var seen = new java.util.concurrent.atomic.AtomicReference<SemanticSearchService>();
                    var bridge = new java.util.concurrent.atomic.AtomicReference<ServiceReference<?>>();
                    org.osgi.framework.ServiceListener listener = event -> {
                        if (event.getType() == org.osgi.framework.ServiceEvent.REGISTERED) {
                            bridge.set(event.getServiceReference());
                            seen.set(activator.getSemanticSearchService());
                        }
                    };
                    context.addServiceListener(listener, "(objectClass=" + IEdtMcpBridge.class.getName() + ")");
                    try {
                        assertThrows(IllegalStateException.class, () -> activator.startSemanticBridge(context,
                            headless ? lifetime : null, () -> { throw new IllegalStateException("startup"); }, true));
                        assertSame(provider, seen.get());
                        assertNull(activator.getSemanticSearchService());
                        assertNotNull(bridge.get());
                        assertNull("Failed bridge must be unregistered", bridge.get().getBundle());
                        assertNull("Failed host must not be registered", context.getServiceReference(SemanticHost.class));
                    } finally { context.removeServiceListener(listener); }
                }
            }
        } finally { providerRegistration.unregister(); }
    }
    @Test public void canonicalScriptVariantAndSavedPathsForBothLanguagesAndExtensions() throws Exception
    {
        var workspace = org.eclipse.core.resources.ResourcesPlugin.getWorkspace();
        var base = workspace.getRoot().getProject("semantic-test-base-" + java.util.UUID.randomUUID());
        var ext = workspace.getRoot().getProject("semantic-test-ext-" + java.util.UUID.randomUUID());
        var external = workspace.getRoot().getProject("semantic-test-external-" + java.util.UUID.randomUUID());
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var dtManager = mock(com._1c.g5.v8.dt.core.platform.IDtProjectManager.class);
        var v8Manager = mock(com._1c.g5.v8.dt.core.platform.IV8ProjectManager.class);
        var baseDt = mock(com._1c.g5.v8.dt.core.platform.IDtProject.class);
        var extDt = mock(com._1c.g5.v8.dt.core.platform.IDtProject.class);
        var externalDt = mock(com._1c.g5.v8.dt.core.platform.IDtProject.class);
        var baseV8 = mock(com._1c.g5.v8.dt.core.platform.IV8Project.class);
        var extV8 = mock(com._1c.g5.v8.dt.core.platform.IExtensionProject.class);
        var externalV8 = mock(com._1c.g5.v8.dt.core.platform.IV8Project.class);
        var bmManager = mock(com._1c.g5.v8.dt.core.platform.IBmModelManager.class);
        var model = mock(com._1c.g5.v8.bm.integration.IBmModel.class);
        var tx = mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        org.mockito.Mockito.when(bmManager.getModel(base)).thenReturn(model);
        org.mockito.Mockito.when(model.executeReadonlyTask(org.mockito.Mockito.any())).thenAnswer(inv -> {
            com._1c.g5.v8.bm.integration.IBmTask<?> task = inv.getArgument(0);
            return task.execute(tx, null);
        });
        var provider = mock(com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider.class);
        var resourceSet = mock(org.eclipse.emf.ecore.resource.ResourceSet.class);
        var resource = mock(org.eclipse.emf.ecore.resource.Resource.class);
        var moduleAst = mock(com._1c.g5.v8.dt.bsl.model.Module.class);
        var contents = new org.eclipse.emf.common.util.BasicEList<org.eclipse.emf.ecore.EObject>();
        contents.add(moduleAst);
        org.mockito.Mockito.when(resource.getContents()).thenReturn(contents);
        org.mockito.Mockito.when(resourceSet.getResource(org.mockito.Mockito.any(), org.mockito.Mockito.eq(true))).thenReturn(resource);
        org.mockito.Mockito.when(provider.get(base)).thenReturn(resourceSet);
        org.mockito.Mockito.when(provider.get(external)).thenReturn(resourceSet);
        org.mockito.Mockito.when(dtManager.getDtProject(base)).thenReturn(baseDt);
        org.mockito.Mockito.when(dtManager.getDtProject(ext)).thenReturn(extDt);
        org.mockito.Mockito.when(dtManager.getDtProject(external)).thenReturn(externalDt);
        org.mockito.Mockito.when(v8Manager.getProject(baseDt)).thenReturn(baseV8);
        org.mockito.Mockito.when(v8Manager.getProject(extDt)).thenReturn(extV8);
        org.mockito.Mockito.when(v8Manager.getProject(externalDt)).thenReturn(externalV8);
        org.mockito.Mockito.when(extV8.getParentProject()).thenReturn(base);
        try (var swap = ActivatorSwap.install(a -> {
            org.mockito.Mockito.when(a.getDtProjectManager()).thenReturn(dtManager);
            org.mockito.Mockito.when(a.getV8ProjectManager()).thenReturn(v8Manager);
            org.mockito.Mockito.when(a.getBmModelManager()).thenReturn(bmManager);
            org.mockito.Mockito.when(a.getResourceSetProvider()).thenReturn(provider);
        }); var host = new CoreSemanticHost(context, null)) {
            for (var project : java.util.List.of(base, ext, external)) {
                project.create(null);
                project.open(null);
                var src = project.getFolder("src");
                src.create(true, true, null);
                var modules = src.getFolder(project.equals(external) ? "ExternalDataProcessors" : "CommonModules");
                modules.create(true, true, null);
                var module = modules.getFolder("Module");
                module.create(true, true, null);
                module.getFile(project.equals(external) ? "ObjectModule.bsl" : "Module.bsl").create(new java.io.ByteArrayInputStream(new byte[0]), true, null);
                module.getFile("Module.mdo").create(new java.io.ByteArrayInputStream(new byte[0]), true, null);
            }
            for (var variant : java.util.List.of(com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant.ENGLISH,
                com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant.RUSSIAN)) {
                org.mockito.Mockito.when(baseV8.getScriptVariant()).thenReturn(variant);
                org.mockito.Mockito.when(externalV8.getScriptVariant()).thenReturn(variant);
                assertEquals(variant.getName(), host.codeLanguage(base.getName()));
                // The extension's own variant is absent; inherit the base's canonical variant.
                assertEquals(variant.getName(), host.codeLanguage(ext.getName()));
                for (var project : java.util.List.of(base, ext, external)) {
                    var preferences = new org.eclipse.core.resources.ProjectScope(project).getNode("DocumentationCommentProperties");
                    preferences.putBoolean("oldCommentFormat", true);
                    var modules = host.enumerateModules(project.getName());
                    assertEquals(variant.getName(), modules.codeLanguage());
                    assertTrue(modules.oldCommentFormat());
                    assertEquals(java.util.List.of(project.equals(external) ? "ExternalDataProcessors/Module/ObjectModule.bsl"
                        : "CommonModules/Module/Module.bsl"), modules.paths());
                    preferences.putBoolean("oldCommentFormat", false);
                    assertFalse(host.enumerateModules(project.getName()).oldCommentFormat());
                }
            }
            org.mockito.Mockito.verifyZeroInteractions(bmManager);
            assertEquals("read", host.readBatch(base.getName(), "Test read", (actual, monitor) -> {
                assertSame(tx, actual);
                return "read";
            }));
            org.mockito.Mockito.verify(model).executeReadonlyTask(org.mockito.Mockito.any());
            org.mockito.Mockito.verify(model, org.mockito.Mockito.never()).execute(org.mockito.Mockito.any());
            var logs = new java.util.ArrayList<String>();
            var log = org.eclipse.core.runtime.Platform.getLog(FrameworkUtil.getBundle(CoreSemanticHost.class));
            org.eclipse.core.runtime.ILogListener listener = (status, plugin) -> {
                if (status.getMessage().startsWith("Loading BSL module:")) { logs.add(status.getMessage()); }
            };
            log.addLogListener(listener);
            try {
                String path = "CommonModules/Module/Module.bsl";
                assertSame(moduleAst, host.loadModule(base.getName(), path));
                String externalPath = "ExternalDataProcessors/Module/ObjectModule.bsl";
                assertSame(moduleAst, host.loadModule(external.getName(), externalPath));
                assertNotNull(host.moduleFingerprint(external.getName(), externalPath));
                assertTrue("Index loads must not log per module", logs.isEmpty());
                assertSame(moduleAst, com.ditrix.edt.mcp.server.utils.BslModuleModels.loadModule(base, path));
                assertEquals("Interactive load still reports INFO", 1, logs.size());
            } finally { log.removeLogListener(listener); }
        } finally {
            for (var project : java.util.List.of(external, ext, base)) {
                if (project.exists()) { project.delete(true, true, null); }
            }
        }
    }
    @Test public void optionalFeatureAndCoreRepositoryModelAreSeparated() throws Exception
    {
        Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (root != null && !Files.isRegularFile(root.resolve("mcp/pom.xml"))) { root = root.getParent(); }
        assertNotNull(root);
        var factory = com.ditrix.edt.mcp.server.utils.SecureXml.documentBuilderFactory();
        var parser = factory.newDocumentBuilder();
        var feature = parser.parse(root.resolve("mcp/features/com.ditrix.edt.mcp.server.semantic.feature/feature.xml").toFile());
        var include = (org.w3c.dom.Element) feature.getElementsByTagName("includes").item(0);
        assertEquals("com.ditrix.edt.mcp.server.feature", include.getAttribute("id"));
        assertEquals("0.0.0", include.getAttribute("version"));
        var category = parser.parse(root.resolve("mcp/repositories/com.ditrix.edt.mcp.server.repository/category.xml").toFile());
        // The optional feature is listed in the server category: the oldest supported EDT runs it.
        var listed = category.getElementsByTagName("feature");
        boolean inServerCategory = false;
        for (int i = 0; i < listed.getLength(); i++) {
            var element = (org.w3c.dom.Element) listed.item(i);
            if ("com.ditrix.edt.mcp.server.semantic.feature".equals(element.getAttribute("id"))) {
                inServerCategory = "edt-mcp".equals(
                    ((org.w3c.dom.Element) element.getElementsByTagName("category").item(0)).getAttribute("name"));
            }
        }
        assertTrue(inServerCategory);
        assertEquals(1, category.getElementsByTagName("category-def").getLength());
        var core = parser.parse(root.resolve("mcp/repositories/com.ditrix.edt.mcp.server.core.repository/category.xml").toFile());
        var features = core.getElementsByTagName("feature");
        assertEquals(1, features.getLength());
        assertEquals("com.ditrix.edt.mcp.server.feature", ((org.w3c.dom.Element) features.item(0)).getAttribute("id"));
        try (var input = Files.newInputStream(root.resolve("mcp/bundles/com.ditrix.edt.mcp.server.semantic/META-INF/MANIFEST.MF"))) {
            var manifest = new java.util.jar.Manifest(input);
            var clauses = org.eclipse.osgi.util.ManifestElement.parseHeader("Require-Bundle",
                manifest.getMainAttributes().getValue("Require-Bundle"));
            var versions = new java.util.HashMap<String, String>();
            for (var clause : clauses) { versions.put(clause.getValue(), clause.getAttribute("bundle-version")); }
            assertEquals("[10.3,10.4)", versions.get("org.apache.lucene.core"));
            assertEquals("[10.3,10.4)", versions.get("org.apache.lucene.analysis-common"));
        }
    }
    @Test public void workspaceIncludesAllOpenEdtNaturesWithoutRequiringABase() {
        var projects = new org.eclipse.core.resources.IProject[6];
        String[] names = {"other", "external", "extension", "base", "closed", "plain"};
        String[] natures = {"V8ConfigurationNature", "V8ExternalObjectsNature", "V8ExtensionNature",
            "V8ConfigurationNature", "V8ConfigurationNature", "plain"};
        for (int i = 0; i < projects.length; i++) {
            projects[i] = mock(org.eclipse.core.resources.IProject.class);
            org.mockito.Mockito.when(projects[i].getName()).thenReturn(names[i]);
            org.mockito.Mockito.when(projects[i].isOpen()).thenReturn(i != 4);
            var description = mock(org.eclipse.core.resources.IProjectDescription.class);
            try { org.mockito.Mockito.when(projects[i].getDescription()).thenReturn(description); }
            catch (org.eclipse.core.runtime.CoreException e) { throw new AssertionError(e); }
            org.mockito.Mockito.when(description.getNatureIds()).thenReturn(new String[] {"com._1c.g5.v8.dt.core." + natures[i]});
        }
        assertEquals(java.util.List.of("base", "extension", "external", "other"),
            CoreSemanticHost.workspaceProjects(projects, com.ditrix.edt.mcp.server.utils.ProjectStateChecker::hasBmModelProjectNature, p -> true));
        var failure = assertThrows(IllegalStateException.class,
            () -> CoreSemanticHost.workspaceProjects(projects, com.ditrix.edt.mcp.server.utils.ProjectStateChecker::hasBmModelProjectNature, p -> !p.getName().equals("external")));
        assertTrue(failure.getMessage().contains("external"));
        assertTrue(failure.getMessage().contains(com.ditrix.edt.mcp.server.protocol.McpConstants.RETRY_SAME_CALL_LATER));
    }

    private static org.eclipse.core.resources.IProject project(String name, boolean open)
    {
        var project = mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(project.getName()).thenReturn(name);
        org.mockito.Mockito.when(project.isOpen()).thenReturn(open);
        return project;
    }

    private static com.ditrix.edt.mcp.server.execution.InFlightToolCalls.Snapshot call(String tool)
    {
        return new com.ditrix.edt.mcp.server.execution.InFlightToolCalls.Snapshot(tool, null, 0, 0, false, null);
    }

    @Test public void busyReasonNamesARunningModelChangingToolButIgnoresReadOnlyOnes()
    {
        var none = new org.eclipse.core.resources.IProject[0];
        java.util.function.Predicate<String> readOnly = name -> name.startsWith("get_");
        java.util.function.Function<org.eclipse.core.resources.IProject, Boolean> nature = p -> true;
        java.util.function.Function<org.eclipse.core.resources.IProject, ProjectStateResult> ready =
            p -> new ProjectStateResult(ProjectState.READY, "ready");
        assertNull(CoreSemanticHost.busyReason(java.util.List.of(call("get_markers")), readOnly, none, nature, ready));
        assertEquals("tool modify_metadata is running", CoreSemanticHost.busyReason(
            java.util.List.of(call("get_markers"), call("modify_metadata")), readOnly, none, nature, ready));
    }

    @Test public void busyReasonNamesALoadingOrBuildingEdtProjectOnly()
    {
        var closed = project("Closed", false);
        var plain = project("Plain", true);
        var idle = project("Idle", true);
        var building = project("Erp", true);
        var starting = project("Ext", true);
        var states = java.util.Map.of(
            idle, new ProjectStateResult(ProjectState.READY, "ready"),
            building, new ProjectStateResult(ProjectState.BUILDING, "building"),
            starting, new ProjectStateResult(ProjectState.NOT_AVAILABLE, NotReadyReason.CONTEXT_STARTING, "starting"),
            closed, new ProjectStateResult(ProjectState.BUILDING, "building"),
            plain, new ProjectStateResult(ProjectState.BUILDING, "building"));
        java.util.function.Function<org.eclipse.core.resources.IProject, Boolean> nature = p -> p != plain;
        java.util.List<com.ditrix.edt.mcp.server.execution.InFlightToolCalls.Snapshot> calls = java.util.List.of();
        assertNull(CoreSemanticHost.busyReason(calls, t -> true,
            new org.eclipse.core.resources.IProject[] { closed, plain, idle }, nature, states::get));
        assertEquals("project Erp is building", CoreSemanticHost.busyReason(calls, t -> true,
            new org.eclipse.core.resources.IProject[] { idle, building }, nature, states::get));
        assertEquals("project Ext is loading", CoreSemanticHost.busyReason(calls, t -> true,
            new org.eclipse.core.resources.IProject[] { idle, starting }, nature, states::get));
        assertFalse(CoreSemanticHost.loadingOrBuilding(
            new ProjectStateResult(ProjectState.UNKNOWN, "state unknown")));
        assertFalse(CoreSemanticHost.loadingOrBuilding(
            new ProjectStateResult(ProjectState.NOT_AVAILABLE, NotReadyReason.NOT_EDT_PROJECT, "plain")));
    }

    @Test public void savedSourceMethodsCoverAModuleEdtCannotParseInBothDialects()
    {
        for (var lines : java.util.List.of(com.ditrix.edt.mcp.server.utils.BslTestModules.RUSSIAN_MARKERS,
            com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS)) {
            var module = com.ditrix.edt.mcp.server.utils.BslTestModules.parse(lines);
            var methods = CoreSemanticHost.savedSourceMethods(module, lines);
            assertNotNull(methods);
            assertEquals(java.util.List.of(12, 24, 35, 43, 46), methods.stream().map(SemanticHost.SourceMethod::endLine).toList());
            assertEquals(java.util.List.of(3, 15, 27, 38, 45),
                methods.stream().map(SemanticHost.SourceMethod::declarationLine).toList());
            assertTrue(methods.stream().allMatch(SemanticHost.SourceMethod::complete));
            assertEquals(lines.get(2), methods.get(0).signature());
            assertEquals(lines.get(44), methods.get(4).signature());
            assertTrue(methods.get(4).export());
            assertNotNull("EDT keeps the method it stopped inside", methods.get(0).model());
            assertEquals(methods.get(0).name(), methods.get(0).model().getName());
        }
        var clean = java.util.List.of("Procedure Clean() Export", "EndProcedure");
        assertNull(CoreSemanticHost.savedSourceMethods(com.ditrix.edt.mcp.server.utils.BslTestModules.parse(clean), clean));
    }

    @Test public void savedSourceMethodsKeepTheModelWhenAnInlineTerminatorHidesABoundaryInBothDialects()
    {
        var english = java.util.List.of("Procedure Target() EndProcedure Procedure Other()", "EndProcedure",
            "Procedure Broken()", "\tX = ;", "EndProcedure");
        for (var lines : java.util.List.of(english, com.ditrix.edt.mcp.server.utils.BslMethodRecoveryTest.russian(english))) {
            var module = com.ditrix.edt.mcp.server.utils.BslTestModules.parse(lines);
            assertTrue(com.ditrix.edt.mcp.server.utils.BslMethodRecovery.isParseUnverified(module.eResource()));
            // The text scan would end Target at Other's terminator; the model's bounds stand instead.
            assertNull(CoreSemanticHost.savedSourceMethods(module, lines));
        }
    }

    @Test public void savedSourceMethodsReportAMethodWithoutItsTerminatorIncompleteInBothDialects()
    {
        for (var lines : java.util.List.of(com.ditrix.edt.mcp.server.utils.BslTestModules.RUSSIAN_MARKERS,
            com.ditrix.edt.mcp.server.utils.BslTestModules.ENGLISH_MARKERS)) {
            // Line 46 closes the last method (45-46); without it the saved text never ends that method.
            var cut = new java.util.ArrayList<>(lines.subList(0, 45));
            var methods = CoreSemanticHost.savedSourceMethods(com.ditrix.edt.mcp.server.utils.BslTestModules.parse(cut), cut);
            assertNotNull(methods);
            assertEquals(java.util.List.of(true, true, true, true, false),
                methods.stream().map(SemanticHost.SourceMethod::complete).toList());
            assertEquals(45, methods.get(4).declarationLine());
        }
    }
}
