/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.util.Dictionary;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import org.eclipse.ui.plugin.AbstractUIPlugin;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.core.event.IEventBroker;
import com._1c.g5.v8.dt.core.lifecycle.IDtProjectResourceLifecycleBootstrap;
import com._1c.g5.v8.dt.core.model.IModelObjectCollectionRuntimeOrderSorter;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IDerivedDataManagerProvider;
import com._1c.g5.v8.dt.core.platform.IDtProjectManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProjectManager;
import com._1c.g5.v8.dt.core.platform.IExternalObjectProjectManager;
import com._1c.g5.v8.dt.core.platform.IExtensionProjectManager;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com._1c.g5.v8.dt.core.platform.IWorkspaceOrchestrator;
import com._1c.g5.v8.dt.form.refactoring.IFormRefactoringService;
import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.navigator.providers.INavigatorContentProviderStateProvider;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com.ditrix.edt.mcp.server.groups.IGroupService;
import com.ditrix.edt.mcp.server.bridge.EdtMcpBridge;
import com.ditrix.edt.mcp.server.bridge.IEdtMcpBridge;
import com.ditrix.edt.mcp.server.history.McpCallHistoryFileLog;
import com.ditrix.edt.mcp.server.utils.BackgroundJobs;
import com.ditrix.edt.mcp.server.utils.QueryValidationJobs;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence;
import com.ditrix.edt.mcp.server.utils.ProjectRestartEvidence.ListenerRegistration;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.Log;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import com.e1c.g5.v8.dt.check.qfix.IFixManager;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/**
 * EDT MCP Server plugin activator.
 * Uses OSGi ServiceTracker to obtain EDT platform services.
 */
public class Activator extends AbstractUIPlugin
{
    /** Plugin ID */
    public static final String PLUGIN_ID = "com.ditrix.edt.mcp.server"; //$NON-NLS-1$

    /** Singleton instance */
    private static Activator plugin;

    /** MCP Server instance */
    private McpServer mcpServer;

    /**
     * The headless host's lifetime, set by {@link #startHeadlessCore} and taken back exactly once by
     * {@link #stop}; read from request threads.
     */
    private final AtomicReference<HeadlessLifetime> headlessLifetime = new AtomicReference<>();

    /** In-process bridge exposed to sibling OSGi bundles by string service name. */
    private ServiceRegistration<?> bridgeRegistration;

    /**
     * EDT platform service access (OSGi service trackers + their getters).
     * The activator delegates each {@code getXxx} convenience method to this.
     */
    private final EdtServices services = new EdtServices();

    /** Permanent event source, owned by this plugin lifetime. */
    private final RestartEvidenceOwner restartEvidence = new RestartEvidenceOwner();

    /** Owns one journal; failed listener/service releases stay owned across replacements and stop. */
    static final class RestartEvidenceOwner implements AutoCloseable
    {
        private volatile ProjectRestartEvidence journal;
        private ServiceTracker<IServicesOrchestrator, TrackedService> tracker;
        private final Set<ProjectRestartEvidence> journals = new HashSet<>();
        private final Set<TrackedService> serviceUses = new HashSet<>();
        private boolean stopped;

        /** @return the current journal without acquiring a lifecycle or tracker lock */
        ProjectRestartEvidence current()
        {
            return journal;
        }

        /** Tracks late arrivals and replacements without adding service lookup to evidence reads. */
        void start(BundleContext context)
        {
            ProjectRestartEvidence shared = start(() -> new ProjectRestartEvidence(null));
            var created = new ServiceTracker<>(context, IServicesOrchestrator.class,
                new ServiceTrackerCustomizer<IServicesOrchestrator, TrackedService>()
                {
                    @Override
                    public TrackedService addingService(ServiceReference<IServicesOrchestrator> reference)
                    {
                        IServicesOrchestrator service;
                        try
                        {
                            service = context.getService(reference);
                        }
                        catch (RuntimeException | Error e)
                        {
                            Log.warning("Could not obtain restart evidence service", e); //$NON-NLS-1$
                            return null;
                        }
                        if (service == null) { return null; }
                        var tracked = new TrackedService(context, reference, shared.attach(service));
                        boolean retire;
                        synchronized (RestartEvidenceOwner.this)
                        {
                            serviceUses.add(tracked);
                            retire = stopped;
                        }
                        if (retire) { tracked.close(); }
                        return tracked;
                    }

                    @Override
                    public void modifiedService(ServiceReference<IServicesOrchestrator> reference,
                        TrackedService tracked)
                    {
                        // Service property changes do not replace the listener's service instance.
                    }

                    @Override
                    public void removedService(ServiceReference<IServicesOrchestrator> reference,
                        TrackedService tracked)
                    {
                        tracked.close();
                    }
                });
            created.open();
            synchronized (this)
            {
                if (!stopped)
                {
                    tracker = created;
                    return;
                }
            }
            created.close();
        }

        /** Factory seam: registration can finish after stop, but its listener must then be removed. */
        ProjectRestartEvidence start(Supplier<ProjectRestartEvidence> factory)
        {
            ProjectRestartEvidence created = factory.get();
            synchronized (this)
            {
                // Keep cleanup ownership even after publication stops, including a late factory return.
                journals.add(created);
                if (!stopped)
                {
                    journal = created;
                    return created;
                }
            }
            created.close();
            return created;
        }

        @Override
        public void close()
        {
            ServiceTracker<IServicesOrchestrator, TrackedService> retiredTracker;
            synchronized (this)
            {
                stopped = true;
                journal = null;
                retiredTracker = tracker;
                tracker = null;
            }
            try
            {
                if (retiredTracker != null) { retiredTracker.close(); }
            }
            catch (RuntimeException | Error e)
            {
                Log.warning("Could not close restart evidence service tracker", e); //$NON-NLS-1$
            }
            finally
            {
                List<TrackedService> uses;
                List<ProjectRestartEvidence> retired;
                synchronized (this)
                {
                    uses = List.copyOf(serviceUses);
                    retired = List.copyOf(journals);
                }
                uses.forEach(TrackedService::close);
                retired.forEach(ProjectRestartEvidence::close);
            }
        }

        /** Tracker callbacks cannot abort cleanup; failed service releases remain retryable. */
        private final class TrackedService implements AutoCloseable
        {
            private final BundleContext context;
            private final ServiceReference<IServicesOrchestrator> reference;
            private final ListenerRegistration registration;
            private boolean releasing;
            private boolean released;

            TrackedService(BundleContext context, ServiceReference<IServicesOrchestrator> reference,
                ListenerRegistration registration)
            {
                this.context = context;
                this.reference = reference;
                this.registration = registration;
            }

            @Override
            public void close()
            {
                registration.close();
                synchronized (this)
                {
                    if (released || releasing) { return; }
                    releasing = true;
                }
                boolean success = false;
                try
                {
                    context.ungetService(reference);
                    success = true;
                }
                catch (RuntimeException | Error e)
                {
                    Log.warning("Could not release restart evidence service; close will retry", e); //$NON-NLS-1$
                }
                finally
                {
                    synchronized (this)
                    {
                        releasing = false;
                        released = success;
                    }
                    if (success)
                    {
                        synchronized (RestartEvidenceOwner.this) { serviceUses.remove(this); }
                    }
                }
            }
        }
    }

    /**
     * Startup/shutdown orchestration (group service, tag filter, navigator
     * toolbar, update checker scheduler). Owns the group service reference;
     * the activator delegates {@link #getGroupService()} to it.
     */
    private final StartupOrchestrator orchestrator = new StartupOrchestrator();

    @Override
    public void start(BundleContext context) throws Exception
    {
        super.start(context);
        QueryValidationJobs.startShared();
        if (HostKind.current() == HostKind.WINDOWED) { NativeRenderModeProbe.captureStartupModes(); }
        plugin = this; // NOSONAR Eclipse singleton/Activator init pattern; method cannot be static
        mcpServer = new McpServer();

        boolean headless = isHeadless();
        if (!headless)
        {
            // Register tools before publishing the bridge, so the service is never visible
            // with an empty catalogue at STARTUP. A later restart of the server re-runs
            // registerTools(), and that is safe for readers on its own: the registrar hands
            // the finished catalogue over in one step (McpToolRegistry.replaceAll), so a call
            // arriving mid-restart - through the bridge or through HTTP, both read the same
            // singleton - sees either the whole old catalogue or the whole new one.
            mcpServer.registerTools();
        }

        // In Tycho headless test runtime, avoid eager workspace/UI/platform initialization.
        // This prevents background platform startup races that can fail the test process.
        if (headless)
        {
            // The bridge is still published here: the headless test application has no EDT
            // services to wait for, and the bridge's own contract is what those tests exercise.
            if (HostKind.current() != HostKind.HEADLESS) { publishBridge(context); }
            logInfo("EDT MCP Server plugin started in headless mode (startup integrations skipped)"); //$NON-NLS-1$
            return;
        }

        // Initialize service trackers
        services.init(context);
        restartEvidence.start(context);

        // AFTER the trackers, never before: the bridge advertises the whole catalogue, and a
        // consumer that reacts to the service appearing - an OSGi listener, a sibling bundle -
        // would otherwise call tools whose EDT services (IBmModelManager, ICheckScheduler) are
        // still null and get transient "service unavailable" failures. Visibility of the
        // service has to mean the tools it advertises are usable.
        publishBridge(context);

        // Run startup orchestration (group service + UI integrations) in the
        // same order as before.
        orchestrator.start(headless);

        logInfo("EDT MCP Server plugin started"); //$NON-NLS-1$
    }

    void startHeadlessCore(HeadlessLifetime lifetime)
    {
        headlessLifetime.set(lifetime);
        mcpServer.registerTools();
        services.init(getBundle().getBundleContext(), false);
        restartEvidence.start(getBundle().getBundleContext());
        publishBridge(getBundle().getBundleContext());
        orchestrator.start(true);
        new McpCoreStartup(System::getenv).start();
    }

    /** @return the journal, or null before platform services start */
    public ProjectRestartEvidence getProjectRestartEvidence()
    {
        return restartEvidence.current();
    }

    public HeadlessLifetime getHeadlessLifetime() { return headlessLifetime.get(); }

    /**
     * Publishes the stable in-process bridge.
     * <p>
     * Registered under three names: the interface's STRING name (for consumers that resolve it
     * reflectively) plus the JDK function types, so a consumer that cannot see the bridge
     * package - an AI assistant running a JShell snippet, for instance - still gets a typed
     * handle. The service property tells those JDK-typed lookups apart from any other
     * BiFunction/Supplier service in the runtime.
     *
     * @param context the bundle context to register in
     */
    private void publishBridge(BundleContext context)
    {
        Dictionary<String, Object> bridgeProperties = new Hashtable<>();
        bridgeProperties.put(IEdtMcpBridge.SERVICE_PROPERTY, IEdtMcpBridge.SERVICE_PROPERTY_VALUE);
        bridgeRegistration = context.registerService(
            new String[] { IEdtMcpBridge.class.getName(), BiFunction.class.getName(),
                Supplier.class.getName() },
            new EdtMcpBridge(), bridgeProperties);
    }

    @Override
    public void stop(BundleContext context) throws Exception
    {
        // Stop query admission before clearing the lease source. A racing HTTP call must
        // not mistake a shutting-down headless host for a windowed host with no lease.
        QueryValidationJobs.shutdownShared();
        com.ditrix.edt.mcp.server.transport.StdioPluginSupport.stop();
        HeadlessLifetime lifetime = headlessLifetime.getAndSet(null);
        if (lifetime != null) { lifetime.close(); }
        if (bridgeRegistration != null)
        {
            bridgeRegistration.unregister();
            bridgeRegistration = null;
        }

        // Cancel Workmate conversations and stop their non-UI worker/deadline threads
        // before the bundle's services and class loader are torn down.
        BackgroundJobs.shutdownShared();

        if (mcpServer != null && mcpServer.isRunning())
        {
            mcpServer.stop();
        }

        // Flush and close the optional history file-log sink (releases its background
        // writer thread + file handle). No-op when the file log is off.
        McpCallHistoryFileLog.shutdown();

        com.ditrix.edt.mcp.server.utils.ListenerDisposables.disposeAll();

        restartEvidence.close();

        // Close service trackers
        services.dispose();

        // Run shutdown orchestration (UI teardown + group service + update
        // checker scheduler) in the same order as before.
        orchestrator.stop(isHeadless());

        logInfo("EDT MCP Server plugin stopped"); //$NON-NLS-1$
        plugin = null; // NOSONAR Eclipse singleton/Activator init pattern; method cannot be static
        super.stop(context);
    }

    /**
     * Returns the singleton activator instance.
     * 
     * @return activator
     */
    public static Activator getDefault()
    {
        return plugin;
    }

    /** @return supported platform runtimes, or {@code null} when the service is unavailable */
    public IRuntimeRegistry getRuntimeRegistry()
    {
        return services.getRuntimeRegistry();
    }

    /**
     * Returns the IV8ProjectManager service.
     * 
     * @return project manager or null if not available
     */
    public IV8ProjectManager getV8ProjectManager()
    {
        return services.getV8ProjectManager();
    }

    /**
     * Returns the IDtProjectManager service.
     * 
     * @return DT project manager or null if not available
     */
    public IDtProjectManager getDtProjectManager()
    {
        return services.getDtProjectManager();
    }

    /**
     * Returns the IWorkspaceOrchestrator service - the entry point that starts a project's
     * context and answers whether it is started.
     *
     * @return workspace orchestrator or null if not available
     */
    public IWorkspaceOrchestrator getWorkspaceOrchestrator()
    {
        return services.getWorkspaceOrchestrator();
    }

    /**
     * Returns the IDtProjectResourceLifecycleBootstrap service - the owner of the project start
     * latches, whose {@code permitImport} releases the one the CLI import API parks.
     *
     * @return the project resource lifecycle bootstrap or null if not available
     */
    public IDtProjectResourceLifecycleBootstrap getDtProjectLifecycleBootstrap()
    {
        return services.getDtProjectLifecycleBootstrap();
    }

    /**
     * Returns the IConfigurationProvider service.
     * 
     * @return configuration provider or null if not available
     */
    public IConfigurationProvider getConfigurationProvider()
    {
        return services.getConfigurationProvider();
    }

    /**
     * Returns the MCP Server.
     * 
     * @return MCP server
     */
    public McpServer getMcpServer()
    {
        return mcpServer;
    }
    
    /**
     * Returns the IMarkerManager service for accessing EDT configuration problems.
     * 
     * @return marker manager or null if not available
     */
    public IMarkerManager getMarkerManager()
    {
        return services.getMarkerManager();
    }
    
    /**
     * Returns the ICheckScheduler service for scheduling EDT validations.
     * 
     * @return check scheduler or null if not available
     */
    public ICheckScheduler getCheckScheduler()
    {
        return services.getCheckScheduler();
    }
    
    /**
     * Returns the ICheckRepository service for accessing check registry.
     * Used for converting short UIDs to symbolic check IDs.
     * 
     * @return check repository or null if not available
     */
    public ICheckRepository getCheckRepository()
    {
        return services.getCheckRepository();
    }

    /**
     * Returns the IFixManager service that applies EDT's official quick-fixes for a
     * validation marker. Used by apply_quick_fix.
     *
     * @return fix manager or null if not available
     */
    public IFixManager getFixManager()
    {
        return services.getFixManager();
    }

    /**
     * Returns the IFixRepository service used to test whether a check has a registered
     * quick-fix. Used by get_project_errors and apply_quick_fix.
     *
     * @return fix repository or null if not available
     */
    public IFixRepository getFixRepository()
    {
        return services.getFixRepository();
    }

    /**
     * Returns the IBmModelManager service for BM model operations.
     * 
     * @return BM model manager or null if not available
     */
    public IBmModelManager getBmModelManager()
    {
        return services.getBmModelManager();
    }
    
    /**
     * Returns the IDerivedDataManagerProvider service for derived data operations.
     * Used for waiting for validation and other derived data computations.
     * 
     * @return derived data manager provider or null if not available
     */
    public IDerivedDataManagerProvider getDerivedDataManagerProvider()
    {
        return services.getDerivedDataManagerProvider();
    }
    
    /**
     * Returns the IServicesOrchestrator service for lifecycle management.
     * Used for waiting for project context lifecycle events.
     * 
     * @return services orchestrator or null if not available
     */
    public IServicesOrchestrator getServicesOrchestrator()
    {
        return services.getServicesOrchestrator();
    }
    
    /**
     * Returns the BmAwareResourceSetProvider service for resolving EMF proxies.
     * Used for resolving platform type proxies in content assist.
     * 
     * @return resource set provider or null if not available
     */
    public BmAwareResourceSetProvider getResourceSetProvider()
    {
        return services.getResourceSetProvider();
    }
    
    /**
     * Returns the IApplicationManager service for managing applications.
     * Used for application lifecycle operations (update, start, etc.).
     *
     * @return application manager or null if not available
     */
    public IApplicationManager getApplicationManager()
    {
        return services.getApplicationManager();
    }

    /**
     * Returns the IInfobaseManager service for managing the global infobases list.
     * Used by create_infobase and delete_infobase.
     *
     * @return infobase manager or null if not available
     */
    public IInfobaseManager getInfobaseManager()
    {
        return services.getInfobaseManager();
    }

    /** Returns EDT's current-context provider, or null while platform services are unavailable. */
    public IInfobaseAssociationContextProvider getInfobaseAssociationContextProvider()
    {
        return services.getInfobaseAssociationContextProvider();
    }

    /** Returns the service for binding and unbinding project infobases, or null if unavailable. */
    public IInfobaseAssociationManager getInfobaseAssociationManager()
    {
        return services.getInfobaseAssociationManager();
    }

    /**
     * Returns the INavigatorContentProviderStateProvider service.
     * Used for controlling navigator content filtering state.
     * 
     * @return navigator state provider or null if not available
     */
    public INavigatorContentProviderStateProvider getNavigatorStateProvider()
    {
        return services.getNavigatorStateProvider();
    }
    
    /**
     * Returns the IMdRefactoringService for metadata rename/delete refactoring.
     * 
     * @return refactoring service or null if not available
     */
    public IMdRefactoringService getMdRefactoringService()
    {
        return services.getMdRefactoringService();
    }

    /**
     * Returns the IFormRefactoringService for FORM-element rename/delete refactoring - the twin of
     * {@link #getMdRefactoringService()} for elements that live on a form's content model.
     *
     * @return form refactoring service or null if not available
     */
    public IFormRefactoringService getFormRefactoringService()
    {
        return services.getFormRefactoringService();
    }

    /** Returns EDT's form-attribute management service, including its column-support predicate. */
    public FormAttributeManagementService getFormAttributeManagementService()
    {
        return services.getFormAttributeManagementService();
    }

    /** Returns the designer's attribute delete and its read-only prediction, or null if unavailable. */
    public FormAttributeDeletion getFormAttributeDeletion()
    {
        return services.getFormAttributeDeletion();
    }

    /**
     * Returns the moxel IPresentationService for off-screen SpreadsheetDocument rendering.
     *
     * @return the presentation service or null if not available
     */
    public com._1c.g5.v8.dt.md.ui.presentation.IPresentationService getPresentationService()
    {
        return services.getPresentationService();
    }

    /**
     * Returns the {@link IExtensionProjectManager} service used to create
     * 1C configuration extension projects programmatically.
     *
     * @return extension project manager or null if not available
     */
    public IExtensionProjectManager getExtensionProjectManager()
    {
        return services.getExtensionProjectManager();
    }

    /**
     * Returns the {@link IConfigurationProjectManager} service used to create
     * 1C standalone configuration projects programmatically.
     *
     * @return configuration project manager or null if not available
     */
    public IConfigurationProjectManager getConfigurationProjectManager()
    {
        return services.getConfigurationProjectManager();
    }

    /**
     * Returns the {@link IExternalObjectProjectManager} service used to create
     * 1C external data processors/reports projects programmatically.
     *
     * @return external object project manager or null if not available
     */
    public IExternalObjectProjectManager getExternalObjectProjectManager()
    {
        return services.getExternalObjectProjectManager();
    }

    /**
     * Returns the IModelObjectFactory used to create metadata (mdclass) objects
     * with EDT default content (the same factory the "New" wizards use).
     * <p>
     * IMPORTANT: {@link IModelObjectFactory} is contributed by several language
     * plugins (one factory per language/EPackage). A plain OSGi service lookup
     * (ServiceTracker / ServiceAccess) returns an arbitrary implementation —
     * in practice the GeographicalSchemaObjectFactory — which cannot create
     * mdclass objects (Catalog, Document, CommonModule, ...) and throws an
     * uncaught "not a valid classifier" exception. We therefore resolve the
     * factory strictly from the MD language Guice injector, which binds
     * IModelObjectFactory to com._1c.g5.v8.dt.md.model.MdObjectFactory.
     *
     * @return MD model object factory or null if not available
     */
    public IModelObjectFactory getModelObjectFactory()
    {
        return services.getModelObjectFactory();
    }

    /**
     * Returns the IModelObjectFactory that creates form-model objects (the content
     * {@code Form}, {@code AutoCommandBar}, …) with EDT default content — the same
     * factory the "New form" wizard uses. Distinct from
     * {@link #getModelObjectFactory()} (which only knows the mdclass EPackage).
     *
     * @return form-model object factory or null if not available
     */
    public IModelObjectFactory getFormModelObjectFactory()
    {
        return services.getFormModelObjectFactory();
    }

    /**
     * Returns the {@link ITopObjectFqnGenerator} used to compute the canonical BM
     * top-object FQN for external-property objects (e.g. a {@code BasicForm}'s
     * content {@code Form}).
     *
     * @return the top-object FQN generator, or null if not available
     */
    public ITopObjectFqnGenerator getTopObjectFqnGenerator()
    {
        return services.getTopObjectFqnGenerator();
    }

    /**
     * Returns the com._1c.g5.v8.dt.cli.api.workspace.IExportConfigurationFilesApi
     * (EDT "Export → Configuration to XML Files" action) — typed as
     * {@code Object}, callers invoke via reflection. Returns null when
     * the underlying CLI API plugin is not installed.
     */
    public Object getExportConfigurationFilesApi()
    {
        return services.getExportConfigurationFilesApi();
    }

    /**
     * Returns the com._1c.g5.v8.dt.cli.api.workspace.IImportConfigurationFilesApi
     * (EDT "Import → Configuration from XML Files" action) — typed as
     * {@code Object}, callers invoke via reflection. Returns null when
     * the underlying CLI API plugin is not installed.
     */
    public Object getImportConfigurationFilesApi()
    {
        return services.getImportConfigurationFilesApi();
    }

    /**
     * Returns the com.e1c.langtool.v8.dt.cli.api.IGenerateTranslationStringsApi
     * used to invoke the LanguageTool translation-strings generator. The
     * action is invoked on the configuration project (V8ConfigurationNature)
     * and writes placeholder keys into the .lstr/.trans/.dict storages
     * declared on the project (each storage routes to either an external
     * dictionary storage project — a plain Eclipse project with the
     * dependentProjectNature — or to the configuration itself).
     *
     * <p>Typed as {@code Object} — callers invoke via reflection so this bundle
     * has no build-time dependency on com.e1c.langtool.*, which is not shipped
     * with EDT 2026.1. Returns null when LanguageTool is not installed.
     *
     * @return generator API (as Object) or null if not available
     */
    public Object getGenerateTranslationStringsApi()
    {
        return services.getGenerateTranslationStringsApi();
    }

    /**
     * Returns the com.e1c.langtool.v8.dt.cli.api.ISynchronizeProjectApi used to
     * invoke the LanguageTool "Translate configuration" action (propagates
     * dictionary changes from the source project to all its dependent
     * translation projects, producing the translated artifacts).
     *
     * <p>Typed as {@code Object} — callers invoke via reflection so this bundle
     * has no build-time dependency on com.e1c.langtool.*, which is not shipped
     * with EDT 2026.1. Returns null when LanguageTool is not installed.
     *
     * @return synchronize project API (as Object) or null if not available
     */
    public Object getSynchronizeProjectApi()
    {
        return services.getSynchronizeProjectApi();
    }

    /**
     * Returns the com.e1c.langtool.v8.dt.cli.api.IProjectInformationApi —
     * typed as {@code Object}, callers invoke via reflection. Returns null
     * when LanguageTool is not installed.
     */
    public Object getProjectInformationApi()
    {
        return services.getProjectInformationApi();
    }

    /**
     * Returns the EDT {@code IRuntimeDebugClientTargetManager} — typed as
     * {@code Object}, callers invoke {@code listDebugTargets()} via reflection.
     * Used by {@code DebugServerTargetSupport} to surface 1C debug-server targets
     * (including EDT-UI-started "Debug As" sessions) that the generic
     * {@link org.eclipse.debug.core.ILaunchManager} view does not expose. Returns
     * {@code null} when the service is not registered.
     *
     * @return the manager instance (as Object), or {@code null} if not available
     */
    public Object getRuntimeDebugClientTargetManager()
    {
        return services.getRuntimeDebugClientTargetManager();
    }

    /**
     * Returns the {@link IRightInfosService} used to resolve the access rights valid for a metadata
     * object (so a role's right value / RLS can be resolved by its bilingual name). Consumed by the
     * role branch of {@code get_metadata_details} and by the role-rights writer of
     * {@code modify_metadata}.
     *
     * @return the right-infos service, or null if not available
     */
    public IRightInfosService getRightInfosService()
    {
        return services.getRightInfosService();
    }

    /**
     * Returns the {@link IEventBroker} EDT-model event broker required by the rights write tasks
     * to publish model-change events. Consumed by the role-rights writer of {@code modify_metadata}.
     *
     * @return the event broker, or null if not available
     */
    public IEventBroker getEventBroker()
    {
        return services.getEventBroker();
    }

    /**
     * Returns the {@link IModelObjectCollectionRuntimeOrderSorter} used by the rights write tasks to
     * keep the rights collections in their canonical runtime order. Consumed by the role-rights writer
     * of {@code modify_metadata}.
     *
     * @return the collection order sorter, or null if not available
     */
    public IModelObjectCollectionRuntimeOrderSorter getCollectionOrderSorter()
    {
        return services.getCollectionOrderSorter();
    }

    /**
     * Returns the IGroupService for group operations.
     * Used for virtual folder groups in the Navigator.
     * 
     * @return group service or null if not available
     */
    public IGroupService getGroupService()
    {
        return orchestrator.getGroupService();
    }
    
    /**
     * Static convenience method to get the group service.
     * 
     * @return group service or null if not available
     */
    public static IGroupService getGroupServiceStatic()
    {
        Activator activator = getDefault();
        return activator != null ? activator.getGroupService() : null;
    }

    /**
     * Logs an info message.
     * 
     * @param message the message
     */
    public static void logInfo(String message)
    {
        Log.info(message);
    }
    
    /**
     * Logs a debug message.
     * Only logs if debug mode is enabled (via .options file or preference).
     * 
     * @param message the debug message
     */
    public static void logDebug(String message)
    {
        Log.debug(message);
    }

    /**
     * Logs a warning message.
     * 
     * @param message the warning message
     */
    public static void logWarning(String message)
    {
        Log.warning(message);
    }

    /**
     * Logs an error.
     * 
     * @param message the message
     * @param e the exception
     */
    public static void logError(String message, Throwable e)
    {
        Log.error(message, e);
    }

    /**
     * Checks if the application is running in headless mode (no UI).
     * 
     * @return true if headless, false otherwise
     */
    private static boolean isHeadless()
    {
        // Check headless indicators without accessing Display.
        // (Display.getDefault() initializes GTK and fails in headless environments.)

        if (HostKind.current() == HostKind.HEADLESS) { return true; }

        // 1) Eclipse test mode property
        String testSuite = System.getProperty("org.eclipse.ui.testsuite"); //$NON-NLS-1$
        if ("true".equals(testSuite)) //$NON-NLS-1$
        {
            return true;
        }

        // 2) Eclipse application type (Tycho uses headlesstest)
        String eclipseApplication = System.getProperty("eclipse.application"); //$NON-NLS-1$
        if (eclipseApplication != null && eclipseApplication.contains("headless")) //$NON-NLS-1$
        {
            return true;
        }

        // 3) Standard AWT headless flag (if provided by runtime)
        String awtHeadless = System.getProperty("java.awt.headless"); //$NON-NLS-1$
        // Default to false (assume UI is available) unless the AWT headless flag is set.
        return "true".equalsIgnoreCase(awtHeadless); //$NON-NLS-1$
    }
}
