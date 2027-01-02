/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server;

import java.lang.reflect.Constructor;
import java.util.Set;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.util.tracker.ServiceTracker;

import com._1c.g5.v8.dt.bm.xtext.BmAwareResourceSetProvider;
import com._1c.g5.v8.dt.compare.core.IComparisonManager;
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
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.form.service.extension.IFormExtensionService;
import com._1c.g5.v8.dt.lifecycle.IServicesOrchestrator;
import com._1c.g5.v8.dt.md.MdPlugin;
import com._1c.g5.v8.dt.md.refactoring.core.IMdRefactoringService;
import com._1c.g5.v8.dt.md.ui.presentation.IPresentationService;
import com._1c.g5.v8.dt.navigator.providers.INavigatorContentProviderStateProvider;
import com._1c.g5.v8.dt.platform.IRuntimeRegistry;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationManager;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseAssociationContextProvider;
import com._1c.g5.v8.dt.platform.services.core.infobases.IInfobaseManager;
import com._1c.g5.v8.dt.rights.IRightInfosService;
import com._1c.g5.v8.dt.rights.RightsPlugin;
import com._1c.g5.v8.dt.search.core.text.ITextSearchIndexProvider;
import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.wiring.ServiceProperties;
import com.e1c.g5.dt.applications.IApplicationManager;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;
import com.e1c.g5.v8.dt.check.qfix.IFixManager;
import com.e1c.g5.v8.dt.check.qfix.IFixRepository;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.compare.ComparisonEngine;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;
import com.google.inject.Injector;

/**
 * Holds the OSGi {@link ServiceTracker}s for the EDT platform services the MCP
 * tools consume, plus the typed getters around them.
 * <p>
 * Extracted from {@link Activator} so the activator only orchestrates lifecycle.
 * {@link Activator} keeps its static/instance {@code getXxx} convenience methods
 * and delegates each one to this class, so existing call sites are unchanged.
 */
public class EdtServices
{
    private static final String FORM_BUNDLE = "form bundle '"; //$NON-NLS-1$
    private static final String NOT_FOUND_IN_THE_RUNNING = "' not found in the running platform"; //$NON-NLS-1$

    /** Service trackers */
    private ServiceTracker<IRuntimeRegistry, IRuntimeRegistry> runtimeRegistryTracker;
    private ServiceTracker<IV8ProjectManager, IV8ProjectManager> v8ProjectManagerTracker;
    private ServiceTracker<IDtProjectManager, IDtProjectManager> dtProjectManagerTracker;
    private ServiceTracker<IWorkspaceOrchestrator, IWorkspaceOrchestrator> workspaceOrchestratorTracker;
    private ServiceTracker<IDtProjectResourceLifecycleBootstrap,
        IDtProjectResourceLifecycleBootstrap> dtProjectLifecycleBootstrapTracker;
    private ServiceTracker<IConfigurationProvider, IConfigurationProvider> configurationProviderTracker;
    private ServiceTracker<IMarkerManager, IMarkerManager> markerManagerTracker;
    private ServiceTracker<ICheckScheduler, ICheckScheduler> checkSchedulerTracker;
    private ServiceTracker<ICheckRepository, ICheckRepository> checkRepositoryTracker;
    private ServiceTracker<IDependenciesManager, IDependenciesManager> dependenciesManagerTracker;
    private ServiceTracker<IFixManager, IFixManager> fixManagerTracker;
    private ServiceTracker<IFixRepository, IFixRepository> fixRepositoryTracker;
    private ServiceTracker<IBmModelManager, IBmModelManager> bmModelManagerTracker;
    private ServiceTracker<IDerivedDataManagerProvider, IDerivedDataManagerProvider> derivedDataManagerProviderTracker;
    private ServiceTracker<ITextSearchIndexProvider, ITextSearchIndexProvider> textSearchIndexProviderTracker;
    private ServiceTracker<IServicesOrchestrator, IServicesOrchestrator> servicesOrchestratorTracker;
    private ServiceTracker<BmAwareResourceSetProvider, BmAwareResourceSetProvider> resourceSetProviderTracker;
    private ServiceTracker<IApplicationManager, IApplicationManager> applicationManagerTracker;
    private ServiceTracker<IInfobaseManager, IInfobaseManager> infobaseManagerTracker;
    private ServiceTracker<IInfobaseAssociationManager, IInfobaseAssociationManager> infobaseAssociationManagerTracker;
    private ServiceTracker<IInfobaseAssociationContextProvider, IInfobaseAssociationContextProvider> infobaseAssociationContextProviderTracker;
    private ServiceTracker<INavigatorContentProviderStateProvider, INavigatorContentProviderStateProvider> navigatorStateProviderTracker;
    private ServiceTracker<IMdRefactoringService, IMdRefactoringService> mdRefactoringServiceTracker;
    private ServiceTracker<IFormRefactoringService, IFormRefactoringService> formRefactoringServiceTracker;
    private ServiceTracker<IPresentationService, IPresentationService> presentationServiceTracker;
    private ServiceTracker<ITopObjectFqnGenerator, ITopObjectFqnGenerator> topObjectFqnGeneratorTracker;
    private ServiceTracker<IExtensionProjectManager, IExtensionProjectManager> extensionProjectManagerTracker;
    private ServiceTracker<IConfigurationProjectManager, IConfigurationProjectManager> configurationProjectManagerTracker;
    private ServiceTracker<IExternalObjectProjectManager, IExternalObjectProjectManager> externalObjectProjectManagerTracker;
    private ServiceTracker<IRightInfosService, IRightInfosService> rightInfosServiceTracker;
    private ServiceTracker<IEventBroker, IEventBroker> eventBrokerTracker;
    private ServiceTracker<IModelObjectCollectionRuntimeOrderSorter, IModelObjectCollectionRuntimeOrderSorter> collectionOrderSorterTracker;

    /**
     * EDT's configuration-comparison manager. Unlike every other tracker in this class it has NO
     * public getter, and that asymmetry is the point: {@code IComparisonManager} can both compare
     * and merge, and a getter would put the merging entry points one call away from any tool.
     * <p>
     * Java has no visibility that means "readable by one class in another package", so the
     * confinement is achieved by never declaring an accessor at all. The service leaves this class
     * only as the private {@link #trackedComparisonManager()} supplier handed to
     * {@link ComparisonEngine#install}, and that facade exposes the reading half. See the class
     * javadoc of {@code ComparisonEngine} for the three layers that make merging unreachable.
     */
    private ServiceTracker<IComparisonManager, IComparisonManager> comparisonManagerTracker;

    /**
     * The FORM-model {@link IModelObjectFactory}, tracked with an LDAP filter on the EDT wiring
     * service-name property: {@code FormPlugin.start()} registers the form bundle's factory as an
     * OSGi {@code IModelObjectFactory} service with
     * {@code ServiceProperties.named("FormModelObjectFactory")} (= {@code service.name}); the filter
     * selects exactly that one among the many per-language {@code IModelObjectFactory} services. See
     * {@link #getFormModelObjectFactory()}.
     */
    private ServiceTracker<IModelObjectFactory, IModelObjectFactory> formModelObjectFactoryTracker;
    /**
     * EDT workspace CLI APIs are tracked by String class name and invoked via
     * reflection from the tools, keeping this bundle build-independent of
     * com._1c.g5.v8.dt.cli.api.
     */
    private ServiceTracker<Object, Object> exportConfigurationFilesApiTracker;
    private ServiceTracker<Object, Object> importConfigurationFilesApiTracker;

    /**
     * LanguageTool CLI APIs are tracked by String class name to keep this
     * bundle build-independent of the com.e1c.langtool.* bundles (LanguageTool
     * is installed separately via Help -&gt; Install New Software on both EDT
     * 2025.x and 2026.1; not bundled with the EDT base distribution). All
     * invocations on the returned services go through reflection — see
     * GenerateTranslationStringsTool, TranslateConfigurationTool, and
     * GetTranslationProjectInfoTool.
     */
    private ServiceTracker<Object, Object> generateTranslationStringsApiTracker;
    private ServiceTracker<Object, Object> synchronizeProjectApiTracker;
    private ServiceTracker<Object, Object> projectInformationApiTracker;
    private ServiceTracker<Object, Object> translatingProjectManagerTracker;

    /**
     * EDT's debug-server target manager, tracked by String class name and called
     * via reflection — keeps this bundle independent of the (possibly internal)
     * debug-core manager type and degrades gracefully when the service is not
     * registered. Enumerates 1C debug-server targets, including sessions started
     * from the EDT UI ("Debug As") that the generic {@code ILaunchManager} view
     * does not surface.
     */
    private ServiceTracker<Object, Object> runtimeDebugClientTargetManagerTracker;

    /**
     * Opens all service trackers in the same order the activator used to open
     * them. Behaviour-preserving extraction of the tracker initialization block
     * from {@code Activator.start(BundleContext)}.
     *
     * @param context the bundle context, must not be {@code null}
     */
    public void init(BundleContext context)
    {
        init(context, true);
    }

    public void init(BundleContext context, boolean windowed)
    {
        // Initialize service trackers
        runtimeRegistryTracker = new ServiceTracker<>(context, IRuntimeRegistry.class, null);
        runtimeRegistryTracker.open();

        v8ProjectManagerTracker = new ServiceTracker<>(context, IV8ProjectManager.class, null);
        v8ProjectManagerTracker.open();

        dtProjectManagerTracker = new ServiceTracker<>(context, IDtProjectManager.class, null);
        dtProjectManagerTracker.open();

        // The two halves of EDT's project lifecycle. import_configuration_from_xml needs them to
        // start a project the CLI import API leaves parked behind a blocked MANUAL start latch
        // (issue #647): the orchestrator issues and observes the start, the bootstrap releases the
        // latch. Both are Guice service-aware singletons in EDT's CoreModule, i.e. published as
        // OSGi services, so a plain tracker reaches them.
        workspaceOrchestratorTracker = new ServiceTracker<>(context, IWorkspaceOrchestrator.class, null);
        workspaceOrchestratorTracker.open();

        dtProjectLifecycleBootstrapTracker =
            new ServiceTracker<>(context, IDtProjectResourceLifecycleBootstrap.class, null);
        dtProjectLifecycleBootstrapTracker.open();

        configurationProviderTracker = new ServiceTracker<>(context, IConfigurationProvider.class, null);
        configurationProviderTracker.open();

        markerManagerTracker = new ServiceTracker<>(context, IMarkerManager.class, null);
        markerManagerTracker.open();

        checkSchedulerTracker = new ServiceTracker<>(context, ICheckScheduler.class, null);
        checkSchedulerTracker.open();

        checkRepositoryTracker = new ServiceTracker<>(context, ICheckRepository.class, null);
        checkRepositoryTracker.open();

        dependenciesManagerTracker = new ServiceTracker<>(context, IDependenciesManager.class, null);
        dependenciesManagerTracker.open();

        fixManagerTracker = new ServiceTracker<>(context, IFixManager.class, null);
        fixManagerTracker.open();

        fixRepositoryTracker = new ServiceTracker<>(context, IFixRepository.class, null);
        fixRepositoryTracker.open();

        bmModelManagerTracker = new ServiceTracker<>(context, IBmModelManager.class, null);
        bmModelManagerTracker.open();

        derivedDataManagerProviderTracker = new ServiceTracker<>(context, IDerivedDataManagerProvider.class, null);
        derivedDataManagerProviderTracker.open();

        textSearchIndexProviderTracker = new ServiceTracker<>(context, ITextSearchIndexProvider.class, null);
        textSearchIndexProviderTracker.open();

        servicesOrchestratorTracker = new ServiceTracker<>(context, IServicesOrchestrator.class, null);
        servicesOrchestratorTracker.open();

        resourceSetProviderTracker = new ServiceTracker<>(context, BmAwareResourceSetProvider.class, null);
        resourceSetProviderTracker.open();

        applicationManagerTracker = new ServiceTracker<>(context, IApplicationManager.class, null);
        applicationManagerTracker.open();

        infobaseManagerTracker = new ServiceTracker<>(context, IInfobaseManager.class, null);
        infobaseManagerTracker.open();

        infobaseAssociationManagerTracker =
            new ServiceTracker<>(context, IInfobaseAssociationManager.class, null);
        infobaseAssociationManagerTracker.open();
        infobaseAssociationContextProviderTracker =
            new ServiceTracker<>(context, IInfobaseAssociationContextProvider.class, null);
        infobaseAssociationContextProviderTracker.open();

        if (windowed)
        {
            navigatorStateProviderTracker = new ServiceTracker<>(context, INavigatorContentProviderStateProvider.class, null);
            navigatorStateProviderTracker.open();
        }

        mdRefactoringServiceTracker = new ServiceTracker<>(context, IMdRefactoringService.class, null);
        mdRefactoringServiceTracker.open();

        formRefactoringServiceTracker = new ServiceTracker<>(context, IFormRefactoringService.class, null);
        formRefactoringServiceTracker.open();

        if (windowed)
        {
            presentationServiceTracker = new ServiceTracker<>(context, IPresentationService.class, null);
            presentationServiceTracker.open();
        }

        topObjectFqnGeneratorTracker = new ServiceTracker<>(context, ITopObjectFqnGenerator.class, null);
        topObjectFqnGeneratorTracker.open();

        extensionProjectManagerTracker = new ServiceTracker<>(context, IExtensionProjectManager.class, null);
        extensionProjectManagerTracker.open();

        configurationProjectManagerTracker = new ServiceTracker<>(context, IConfigurationProjectManager.class, null);
        configurationProjectManagerTracker.open();

        externalObjectProjectManagerTracker = new ServiceTracker<>(context, IExternalObjectProjectManager.class, null);
        externalObjectProjectManagerTracker.open();

        rightInfosServiceTracker = new ServiceTracker<>(context, IRightInfosService.class, null);
        rightInfosServiceTracker.open();

        eventBrokerTracker = new ServiceTracker<>(context, IEventBroker.class, null);
        eventBrokerTracker.open();

        collectionOrderSorterTracker =
            new ServiceTracker<>(context, IModelObjectCollectionRuntimeOrderSorter.class, null);
        collectionOrderSorterTracker.open();

        try
        {
            Filter formFactoryFilter = context.createFilter("(&(objectClass=" //$NON-NLS-1$
                + IModelObjectFactory.class.getName() + ")(" + ServiceProperties.SERVICE_NAME //$NON-NLS-1$
                + "=" + FORM_MODEL_OBJECT_FACTORY_SERVICE_NAME + "))"); //$NON-NLS-1$ //$NON-NLS-2$
            formModelObjectFactoryTracker = new ServiceTracker<>(context, formFactoryFilter, null);
            formModelObjectFactoryTracker.open();
        }
        catch (InvalidSyntaxException e)
        {
            Activator.logError("Invalid form IModelObjectFactory service filter", e); //$NON-NLS-1$
        }

        exportConfigurationFilesApiTracker = new ServiceTracker<>(
            context, "com._1c.g5.v8.dt.cli.api.workspace.IExportConfigurationFilesApi", null); //$NON-NLS-1$
        exportConfigurationFilesApiTracker.open();

        importConfigurationFilesApiTracker = new ServiceTracker<>(
            context, "com._1c.g5.v8.dt.cli.api.workspace.IImportConfigurationFilesApi", null); //$NON-NLS-1$
        importConfigurationFilesApiTracker.open();

        generateTranslationStringsApiTracker = new ServiceTracker<>(
            context, "com.e1c.langtool.v8.dt.cli.api.IGenerateTranslationStringsApi", null); //$NON-NLS-1$
        generateTranslationStringsApiTracker.open();

        synchronizeProjectApiTracker = new ServiceTracker<>(
            context, "com.e1c.langtool.v8.dt.cli.api.ISynchronizeProjectApi", null); //$NON-NLS-1$
        synchronizeProjectApiTracker.open();

        projectInformationApiTracker = new ServiceTracker<>(
            context, "com.e1c.langtool.v8.dt.cli.api.IProjectInformationApi", null); //$NON-NLS-1$
        projectInformationApiTracker.open();

        translatingProjectManagerTracker = new ServiceTracker<>(
            context, "com.e1c.langtool.platform.ITranslatingProjectManager", null); //$NON-NLS-1$
        translatingProjectManagerTracker.open();

        runtimeDebugClientTargetManagerTracker = new ServiceTracker<>(
            context, "com._1c.g5.v8.dt.debug.core.model.IRuntimeDebugClientTargetManager", null); //$NON-NLS-1$
        runtimeDebugClientTargetManagerTracker.open();

        comparisonManagerTracker = new ServiceTracker<>(context, IComparisonManager.class, null);
        comparisonManagerTracker.open();
        // The supplier - not the service - is what leaves this class, so the facade can answer
        // "not available" instead of holding a stale reference across an unregister/register cycle.
        ComparisonEngine.install(this::trackedComparisonManager);
    }

    /**
     * Closes all service trackers in the same order and the same way the
     * activator used to close them. Behaviour-preserving extraction of the
     * tracker close block from {@code Activator.stop(BundleContext)}.
     */
    public void dispose()
    {
        // BEFORE the trackers close: a live comparison holds a virtual project and a private BM
        // store that only cancel/stop give back, and cancelling needs the very service that is
        // about to go away. Closing first would strand those resources for the life of EDT.
        ComparisonEngine.uninstall();

        // Close service trackers (each closeTracker() closes when non-null and returns null,
        // exactly reproducing the former "if (t != null) { t.close(); t = null; }" per-field block). // NOSONAR explanatory comment, not commented-out code
        runtimeRegistryTracker = closeTracker(runtimeRegistryTracker);
        v8ProjectManagerTracker = closeTracker(v8ProjectManagerTracker);
        dtProjectManagerTracker = closeTracker(dtProjectManagerTracker);
        workspaceOrchestratorTracker = closeTracker(workspaceOrchestratorTracker);
        dtProjectLifecycleBootstrapTracker = closeTracker(dtProjectLifecycleBootstrapTracker);
        configurationProviderTracker = closeTracker(configurationProviderTracker);
        markerManagerTracker = closeTracker(markerManagerTracker);
        checkSchedulerTracker = closeTracker(checkSchedulerTracker);
        checkRepositoryTracker = closeTracker(checkRepositoryTracker);
        dependenciesManagerTracker = closeTracker(dependenciesManagerTracker);
        fixManagerTracker = closeTracker(fixManagerTracker);
        fixRepositoryTracker = closeTracker(fixRepositoryTracker);
        bmModelManagerTracker = closeTracker(bmModelManagerTracker);
        derivedDataManagerProviderTracker = closeTracker(derivedDataManagerProviderTracker);
        textSearchIndexProviderTracker = closeTracker(textSearchIndexProviderTracker);
        servicesOrchestratorTracker = closeTracker(servicesOrchestratorTracker);
        resourceSetProviderTracker = closeTracker(resourceSetProviderTracker);
        applicationManagerTracker = closeTracker(applicationManagerTracker);
        infobaseManagerTracker = closeTracker(infobaseManagerTracker);
        infobaseAssociationManagerTracker = closeTracker(infobaseAssociationManagerTracker);
        infobaseAssociationContextProviderTracker = closeTracker(infobaseAssociationContextProviderTracker);
        navigatorStateProviderTracker = closeTracker(navigatorStateProviderTracker);
        mdRefactoringServiceTracker = closeTracker(mdRefactoringServiceTracker);
        formRefactoringServiceTracker = closeTracker(formRefactoringServiceTracker);
        presentationServiceTracker = closeTracker(presentationServiceTracker);
        topObjectFqnGeneratorTracker = closeTracker(topObjectFqnGeneratorTracker);
        extensionProjectManagerTracker = closeTracker(extensionProjectManagerTracker);
        configurationProjectManagerTracker = closeTracker(configurationProjectManagerTracker);
        externalObjectProjectManagerTracker = closeTracker(externalObjectProjectManagerTracker);
        rightInfosServiceTracker = closeTracker(rightInfosServiceTracker);
        eventBrokerTracker = closeTracker(eventBrokerTracker);
        collectionOrderSorterTracker = closeTracker(collectionOrderSorterTracker);
        formModelObjectFactoryTracker = closeTracker(formModelObjectFactoryTracker);
        exportConfigurationFilesApiTracker = closeTracker(exportConfigurationFilesApiTracker);
        importConfigurationFilesApiTracker = closeTracker(importConfigurationFilesApiTracker);
        generateTranslationStringsApiTracker = closeTracker(generateTranslationStringsApiTracker);
        synchronizeProjectApiTracker = closeTracker(synchronizeProjectApiTracker);
        projectInformationApiTracker = closeTracker(projectInformationApiTracker);
        translatingProjectManagerTracker = closeTracker(translatingProjectManagerTracker);
        runtimeDebugClientTargetManagerTracker = closeTracker(runtimeDebugClientTargetManagerTracker);
        comparisonManagerTracker = closeTracker(comparisonManagerTracker);
    }

    /**
     * The comparison manager, for {@link ComparisonEngine} only.
     * <p>
     * Private, and handed out only as a method reference at install time. It returns {@code null}
     * before {@link #init} has opened the tracker and after {@link #dispose} has closed it, which
     * is what lets the facade report "not available" rather than throw.
     *
     * @return the tracked service, or {@code null} when it is not (yet) there
     */
    private IComparisonManager trackedComparisonManager()
    {
        if (comparisonManagerTracker == null)
        {
            return null;
        }
        return comparisonManagerTracker.getService();
    }

    /**
     * Closes the given service tracker when it is non-{@code null} and returns {@code null} so the
     * caller can clear its field. Behaviour-identical to the former inline
     * {@code if (tracker != null) { tracker.close(); tracker = null; }} block.
     *
     * @param <S> the tracker's tracked-service type
     * @param <T> the tracker's tracked-object type
     * @param tracker the tracker to close, may be {@code null}
     * @return {@code null} always
     */
    private static <S, T> ServiceTracker<S, T> closeTracker(ServiceTracker<S, T> tracker)
    {
        if (tracker != null)
        {
            tracker.close();
        }
        return null;
    }

    /** @return supported platform runtimes, or {@code null} when the service is unavailable */
    public IRuntimeRegistry getRuntimeRegistry()
    {
        return runtimeRegistryTracker == null ? null : runtimeRegistryTracker.getService();
    }

    /**
     * Returns the IV8ProjectManager service.
     *
     * @return project manager or null if not available
     */
    public IV8ProjectManager getV8ProjectManager()
    {
        if (v8ProjectManagerTracker == null)
        {
            return null;
        }
        return v8ProjectManagerTracker.getService();
    }

    /**
     * Returns the IDtProjectManager service.
     *
     * @return DT project manager or null if not available
     */
    public IDtProjectManager getDtProjectManager()
    {
        if (dtProjectManagerTracker == null)
        {
            return null;
        }
        return dtProjectManagerTracker.getService();
    }

    /**
     * Returns the IWorkspaceOrchestrator service - the entry point that starts a project's context
     * and answers whether it is started.
     *
     * @return workspace orchestrator or null if not available
     */
    public IWorkspaceOrchestrator getWorkspaceOrchestrator()
    {
        if (workspaceOrchestratorTracker == null)
        {
            return null;
        }
        return workspaceOrchestratorTracker.getService();
    }

    /**
     * Returns the IDtProjectResourceLifecycleBootstrap service - the owner of the project start
     * latches, whose {@code permitImport} releases the one the CLI import API parks.
     *
     * @return the project resource lifecycle bootstrap or null if not available
     */
    public IDtProjectResourceLifecycleBootstrap getDtProjectLifecycleBootstrap()
    {
        if (dtProjectLifecycleBootstrapTracker == null)
        {
            return null;
        }
        return dtProjectLifecycleBootstrapTracker.getService();
    }

    /**
     * Returns the IConfigurationProvider service.
     *
     * @return configuration provider or null if not available
     */
    public IConfigurationProvider getConfigurationProvider()
    {
        if (configurationProviderTracker == null)
        {
            return null;
        }
        return configurationProviderTracker.getService();
    }

    /**
     * Returns the IMarkerManager service for accessing EDT configuration problems.
     *
     * @return marker manager or null if not available
     */
    public IMarkerManager getMarkerManager()
    {
        if (markerManagerTracker == null)
        {
            return null;
        }
        return markerManagerTracker.getService();
    }

    /**
     * Returns the ICheckScheduler service for scheduling EDT validations.
     *
     * @return check scheduler or null if not available
     */
    public ICheckScheduler getCheckScheduler()
    {
        if (checkSchedulerTracker == null)
        {
            return null;
        }
        return checkSchedulerTracker.getService();
    }

    /**
     * Returns the ICheckRepository service for accessing check registry.
     * Used for converting short UIDs to symbolic check IDs.
     *
     * @return check repository or null if not available
     */
    public ICheckRepository getCheckRepository()
    {
        if (checkRepositoryTracker == null)
        {
            return null;
        }
        return checkRepositoryTracker.getService();
    }

    /**
     * Returns the {@link IDependenciesManager} service that names the nested objects and modules a check covers.
     *
     * @return dependencies manager or null if not available
     */
    public IDependenciesManager getDependenciesManager()
    {
        return dependenciesManagerTracker == null ? null : dependenciesManagerTracker.getService();
    }

    /**
     * Returns the {@link IFixManager} service that drives EDT's official quick-fixes for a
     * validation marker (prepare -&gt; list variants -&gt; select -&gt; execute -&gt; finish).
     * Used by apply_quick_fix.
     *
     * @return fix manager or null if not available
     */
    public IFixManager getFixManager()
    {
        if (fixManagerTracker == null)
        {
            return null;
        }
        return fixManagerTracker.getService();
    }

    /**
     * Returns the {@link IFixRepository} service used to test whether a check has any
     * registered quick-fix ({@code hasFixes(CheckUid)}). Used by get_project_errors to flag
     * fixable markers and by apply_quick_fix.
     *
     * @return fix repository or null if not available
     */
    public IFixRepository getFixRepository()
    {
        if (fixRepositoryTracker == null)
        {
            return null;
        }
        return fixRepositoryTracker.getService();
    }

    /**
     * Returns the IBmModelManager service for BM model operations.
     *
     * @return BM model manager or null if not available
     */
    public IBmModelManager getBmModelManager()
    {
        if (bmModelManagerTracker == null)
        {
            return null;
        }
        return bmModelManagerTracker.getService();
    }

    /**
     * Returns the IDerivedDataManagerProvider service for derived data operations.
     * Used for waiting for validation and other derived data computations.
     *
     * @return derived data manager provider or null if not available
     */
    public IDerivedDataManagerProvider getDerivedDataManagerProvider()
    {
        if (derivedDataManagerProviderTracker == null)
        {
            return null;
        }
        return derivedDataManagerProviderTracker.getService();
    }

    /**
     * Returns the provider of the text index EDT keeps for each project.
     *
     * @return the provider or null if not available
     */
    public ITextSearchIndexProvider getTextSearchIndexProvider()
    {
        if (textSearchIndexProviderTracker == null)
        {
            return null;
        }
        return textSearchIndexProviderTracker.getService();
    }

    /**
     * Returns the IServicesOrchestrator service for lifecycle management.
     * Used for waiting for project context lifecycle events.
     *
     * @return services orchestrator or null if not available
     */
    public IServicesOrchestrator getServicesOrchestrator()
    {
        if (servicesOrchestratorTracker == null)
        {
            return null;
        }
        return servicesOrchestratorTracker.getService();
    }

    /**
     * Returns the BmAwareResourceSetProvider service for resolving EMF proxies.
     * Used for resolving platform type proxies in content assist.
     *
     * @return resource set provider or null if not available
     */
    public BmAwareResourceSetProvider getResourceSetProvider()
    {
        if (resourceSetProviderTracker == null)
        {
            return null;
        }
        return resourceSetProviderTracker.getService();
    }

    /**
     * Returns the IApplicationManager service for managing applications.
     * Used for application lifecycle operations (update, start, etc.).
     *
     * @return application manager or null if not available
     */
    public IApplicationManager getApplicationManager()
    {
        if (applicationManagerTracker == null)
        {
            return null;
        }
        return applicationManagerTracker.getService();
    }

    /**
     * Returns the IInfobaseManager service for managing the global infobases list.
     * Used by create_infobase and delete_infobase to generate names and
     * deregister infobases from the EDT Infobases list.
     *
     * @return infobase manager or null if not available
     */
    public IInfobaseManager getInfobaseManager()
    {
        if (infobaseManagerTracker == null)
        {
            return null;
        }
        return infobaseManagerTracker.getService();
    }

    /** Returns EDT's current-context provider, or null while platform services are unavailable. */
    public IInfobaseAssociationContextProvider getInfobaseAssociationContextProvider()
    {
        return infobaseAssociationContextProviderTracker == null ? null
            : infobaseAssociationContextProviderTracker.getService();
    }

    /** Returns the service for binding and unbinding project infobases, or null if unavailable. */
    public IInfobaseAssociationManager getInfobaseAssociationManager()
    {
        if (infobaseAssociationManagerTracker == null)
        {
            return null;
        }
        return infobaseAssociationManagerTracker.getService();
    }

    /**
     * Returns the INavigatorContentProviderStateProvider service.
     * Used for controlling navigator content filtering state.
     *
     * @return navigator state provider or null if not available
     */
    public INavigatorContentProviderStateProvider getNavigatorStateProvider()
    {
        if (navigatorStateProviderTracker == null)
        {
            return null;
        }
        return navigatorStateProviderTracker.getService();
    }

    /**
     * Returns the IMdRefactoringService for metadata rename/delete refactoring.
     *
     * @return refactoring service or null if not available
     */
    public IMdRefactoringService getMdRefactoringService()
    {
        if (mdRefactoringServiceTracker == null)
        {
            return null;
        }
        return mdRefactoringServiceTracker.getService();
    }

    /**
     * Returns the {@link IFormRefactoringService} that renames / deletes FORM-model elements - the
     * twin of {@link #getMdRefactoringService()} for everything that lives on a form's content model
     * (a form attribute, an attribute column, a field, a button, a group, a table, a form command)
     * rather than in the mdclass tree. It is EDT's own refactoring, so it carries the cascade the
     * designer's rename carries: the form's internal references and the {@code Items.<Name>} /
     * {@code Элементы.<Имя>} occurrences in the form module (issue #381).
     * <p>
     * Like {@link #getFormModelObjectFactory()} this must survive a COLD form bundle: the bundle is
     * lazily activated and registers this service in {@code FormPlugin.start()}, so an empty tracker
     * is not proof of absence - the bundle's activation is tripped and the tracker re-read before
     * giving up. Without that, the first rename after a fresh EDT start would fail spuriously.
     *
     * @return the form refactoring service, or {@code null} if unavailable
     */
    public IFormRefactoringService getFormRefactoringService()
    {
        if (formRefactoringServiceTracker == null)
        {
            return null;
        }
        IFormRefactoringService service = formRefactoringServiceTracker.getService();
        if (service == null)
        {
            Bundle formBundle = Platform.getBundle(FORM_BUNDLE_ID);
            if (formBundle == null)
            {
                Activator.logError(FORM_BUNDLE + FORM_BUNDLE_ID
                    + NOT_FOUND_IN_THE_RUNNING, null);
                return null;
            }
            ensureFormBundleActive(formBundle);
            service = formRefactoringServiceTracker.getService();
        }
        return service;
    }

    /** The form bundle's activator, internal (not exported) - reached reflectively for its injector. */
    private static final String FORM_PLUGIN_CLASS = "com._1c.g5.v8.dt.internal.form.FormPlugin"; //$NON-NLS-1$

    /** EDT's collector of the items an attribute delete removes - a private nested class. */
    private static final String DELETE_ITEM_COLLECTOR_CLASS =
        FormAttributeManagementService.class.getName() + "$DeleteDataItemByPathDathPrefixCommand"; //$NON-NLS-1$

    /**
     * Returns EDT's own form-attribute delete - {@link FormAttributeManagementService}, the service the
     * form designer's "delete attribute" runs ({@code DeleteFormAttributeTask}) - together with the
     * platform pieces that predict it without mutating: the data-source association and extension
     * services and the delete's own item collector.
     * <p>
     * The services are Guice singletons of the form bundle and the management service is NOT an OSGi
     * service; the bundle's activator ({@code FormPlugin}) sits in a non-exported package, so its
     * injector is reached reflectively, and so is the collector, a private nested class of the
     * management service. The instances are the ones the platform itself uses.
     *
     * @return the deletion, or {@code null} (logged as an ERROR) when any piece is unavailable
     */
    public FormAttributeDeletion getFormAttributeDeletion()
    {
        try
        {
            Injector injector = formInjector();
            return injector == null ? null : new FormAttributeDeletion(
                injector.getInstance(FormAttributeManagementService.class),
                injector.getInstance(IDataSourceInfoAssociationService.class),
                injector.getInstance(IFormExtensionService.class), deleteItemCollectorConstructor());
        }
        catch (Exception | LinkageError e) // NOSONAR preserve the service-unavailable contract
        {
            Activator.logError("Failed to obtain EDT's form-attribute delete from the form injector", e); //$NON-NLS-1$
            return null;
        }
    }

    /** EDT's complete column-support predicate uses the same injector as the designer's delete. */
    public FormAttributeManagementService getFormAttributeManagementService()
    {
        try
        {
            Injector injector = formInjector();
            return injector == null ? null : injector.getInstance(FormAttributeManagementService.class);
        }
        catch (Exception | LinkageError e) // NOSONAR a missing service is a readiness refusal
        {
            Activator.logError("Failed to obtain EDT's form-attribute management service", e); //$NON-NLS-1$
            return null;
        }
    }

    private Injector formInjector()
    {
        Bundle formBundle = Platform.getBundle(FORM_BUNDLE_ID);
        if (formBundle == null)
        {
            Activator.logError(FORM_BUNDLE + FORM_BUNDLE_ID + NOT_FOUND_IN_THE_RUNNING, null);
            return null;
        }
        try
        {
            ensureFormBundleActive(formBundle);
            Class<?> pluginClass = formBundle.loadClass(FORM_PLUGIN_CLASS);
            Object plugin = pluginClass.getMethod("getDefault").invoke(null); //$NON-NLS-1$
            Object injector = plugin == null ? null : pluginClass.getMethod("getInjector").invoke(plugin); //$NON-NLS-1$
            if (injector instanceof Injector)
            {
                return (Injector)injector;
            }
            Activator.logError("form bundle injector is not available", null); //$NON-NLS-1$
        }
        catch (Exception | LinkageError e) // NOSONAR an EDT that moved this internal API must answer null, not throw
        {
            Activator.logError("Failed to obtain EDT's form injector", e); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The constructor of EDT's {@code DeleteDataItemByPathDathPrefixCommand(Set<DataItem>,
     * AbstractDataPath, IDataSourceInfoAssociationService, Form)}, made accessible. It only resolves
     * each item's path and adds the matches to the set; the delete removes them afterwards.
     *
     * @return the accessible constructor
     * @throws ReflectiveOperationException when this EDT no longer has it
     */
    public static Constructor<?> deleteItemCollectorConstructor() throws ReflectiveOperationException // NOSONAR reflective EDT type, unknown at compile time
    {
        Class<?> collectorClass = Class.forName(DELETE_ITEM_COLLECTOR_CLASS, false,
            FormAttributeManagementService.class.getClassLoader());
        Constructor<?> constructor = collectorClass.getDeclaredConstructor(Set.class, AbstractDataPath.class,
            IDataSourceInfoAssociationService.class, Form.class);
        constructor.setAccessible(true); // NOSONAR the platform's own collector is private; no public twin exists
        return constructor;
    }

    /**
     * Returns the moxel {@link IPresentationService} used to build a SpreadsheetDocument render
     * control (style/picture lookup). It is the md.ui Guice singleton, registered as an OSGi service
     * by the EDT wiring framework. Used by the template screenshot to render a SpreadsheetDocument
     * off-screen without opening an editor.
     *
     * @return the presentation service, or {@code null} if not available
     */
    public IPresentationService getPresentationService()
    {
        if (presentationServiceTracker == null)
        {
            return null;
        }
        return presentationServiceTracker.getService();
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
        try
        {
            MdPlugin mdPlugin = MdPlugin.getDefault();
            if (mdPlugin != null)
            {
                Injector injector = mdPlugin.getInjector();
                if (injector != null)
                {
                    return injector.getInstance(IModelObjectFactory.class);
                }
            }
        }
        catch (Exception e)
        {
            Activator.logError("Failed to obtain MD IModelObjectFactory from MdPlugin injector", e); //$NON-NLS-1$
        }
        return null;
    }

    /** Symbolic name of the EDT form bundle that contributes the form-model object factory. */
    private static final String FORM_BUNDLE_ID = "com._1c.g5.v8.dt.form"; //$NON-NLS-1$

    /**
     * The wiring service name ({@code service.name} OSGi property / Guice binding annotation) the
     * form bundle registers its {@link IModelObjectFactory} under (see
     * {@code FormRuntimeModule.configureIModelObjectFactory} and {@code FormPlugin.start()}).
     */
    private static final String FORM_MODEL_OBJECT_FACTORY_SERVICE_NAME = "FormModelObjectFactory"; //$NON-NLS-1$

    /**
     * Public, exported service class that lives in the form bundle. Loading it
     * <em>through the form bundle</em> trips the bundle's lazy activation
     * ({@code Bundle-ActivationPolicy: lazy}), so {@code FormPlugin.start()} runs
     * and registers the form services (including the form-model object factory).
     */
    private static final String FORM_SERVICE_CLASS =
        "com._1c.g5.v8.dt.form.service.FormItemInformationService"; //$NON-NLS-1$

    /**
     * Returns the {@link IModelObjectFactory} that creates <em>form-model</em>
     * objects (everything under {@code com._1c.g5.v8.dt.form.model}: the content
     * {@code Form}, {@code AutoCommandBar}, {@code FormCommandInterface}, …) with
     * EDT default content — the same factory
     * ({@code com._1c.g5.v8.dt.form.FormObjectFactory}) the "New form" wizard uses.
     * <p>
     * This is a <strong>different</strong> factory from
     * {@link #getModelObjectFactory()}: that one is bound in the MD language
     * injector and only knows the {@code mdclass} EPackage (Catalog, Document, …);
     * it cannot create form-model objects. A {@code Form} built with the MD factory
     * (or a bare EFactory create on the form EPackage) is missing the
     * predefined {@code autoCommandBar} that EDT's WYSIWYG layout generator
     * ({@code HippoGenerator.readElement}) unconditionally reads for a
     * {@code CommandBarHolder}; when it is {@code null} the generator throws and the
     * form never renders. Creating the form through this factory (or, as a fallback,
     * seeding the command bar manually — see {@code FormObjectWriter.createForm})
     * makes it render.
     * <p>
     * The factory is resolved as the OSGi {@code IModelObjectFactory} service carrying
     * {@code service.name=FormModelObjectFactory} (the property {@code FormPlugin.start()}
     * registers it with) via the filtered {@link #formModelObjectFactoryTracker}. The form
     * injector binds {@code IModelObjectFactory} <em>only</em> with the
     * {@code Names.named("FormModelObjectFactory")} annotation — a plain
     * {@code injector.getInstance(IModelObjectFactory.class)} throws
     * {@code ConfigurationException}, which is why the previous injector-based lookup always
     * failed and the manual command-bar fallback was used for every created form. The service
     * route needs no reflection on the internal {@code FormPlugin} at all. Returns {@code null}
     * when the tracker is not initialized or the form bundle/service is not available.
     *
     * @return the form-model object factory, or {@code null} if unavailable
     */
    public IModelObjectFactory getFormModelObjectFactory()
    {
        if (formModelObjectFactoryTracker == null)
        {
            return null;
        }
        IModelObjectFactory factory = formModelObjectFactoryTracker.getService();
        if (factory == null)
        {
            // The form bundle is lazily activated and registers its services in start(); // NOSONAR explanatory comment, not commented-out code
            // trip the activation, then re-read the tracker.
            Bundle formBundle = Platform.getBundle(FORM_BUNDLE_ID);
            if (formBundle == null)
            {
                Activator.logError(FORM_BUNDLE + FORM_BUNDLE_ID
                    + NOT_FOUND_IN_THE_RUNNING, null);
                return null;
            }
            ensureFormBundleActive(formBundle);
            factory = formModelObjectFactoryTracker.getService();
        }
        if (factory == null)
        {
            Activator.logError("Form IModelObjectFactory service (" + ServiceProperties.SERVICE_NAME //$NON-NLS-1$
                + "=" + FORM_MODEL_OBJECT_FACTORY_SERVICE_NAME + ") is not available", null); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return factory;
    }

    /**
     * Ensures the lazily-activated form bundle is started. First loads an exported
     * class through the bundle (the standard lazy-activation trigger), then, if the
     * bundle is still not {@code ACTIVE}, calls {@code start(START_TRANSIENT)}.
     *
     * @param formBundle the form bundle
     */
    private static void ensureFormBundleActive(Bundle formBundle)
    {
        try
        {
            // Touch an exported class to trip Bundle-ActivationPolicy: lazy.
            formBundle.loadClass(FORM_SERVICE_CLASS);
        }
        catch (Throwable e)
        {
            // Fall through to the explicit start below.
        }
        if (formBundle.getState() != Bundle.ACTIVE)
        {
            try
            {
                formBundle.start(Bundle.START_TRANSIENT);
            }
            catch (Throwable e)
            {
                // Best-effort: getFormModelObjectFactory reports a clear null below.
            }
        }
    }

    /**
     * Returns the {@link ITopObjectFqnGenerator} service used to compute the
     * canonical BM top-object FQN for external-property objects (e.g. the content
     * {@code Form} referenced by a {@code BasicForm}).
     * <p>
     * This is the same generator EDT's own form infrastructure uses (see
     * {@code com._1c.g5.v8.dt.form.service.common.impl.ExtInfoManagementService}).
     * Using it guarantees the content form is attached under the FQN the BM
     * namespace/store layer expects, so the object resolves on subsequent lookups
     * instead of failing with "No store with '&lt;id&gt;' is assigned to namespace".
     *
     * @return the top-object FQN generator, or {@code null} if not available
     */
    public ITopObjectFqnGenerator getTopObjectFqnGenerator()
    {
        if (topObjectFqnGeneratorTracker == null)
        {
            return null;
        }
        return topObjectFqnGeneratorTracker.getService();
    }

    /**
     * Returns the {@link IExtensionProjectManager} service used to create
     * 1C configuration extension projects programmatically (the MCP counterpart
     * of the EDT "New Extension" wizard).
     *
     * @return extension project manager or null if not available
     */
    public IExtensionProjectManager getExtensionProjectManager()
    {
        if (extensionProjectManagerTracker == null)
        {
            return null;
        }
        return extensionProjectManagerTracker.getService();
    }

    /**
     * Returns the {@link IConfigurationProjectManager} service used to create
     * 1C standalone configuration projects programmatically (the MCP counterpart
     * of the EDT "New Configuration" wizard).
     *
     * @return configuration project manager or null if not available
     */
    public IConfigurationProjectManager getConfigurationProjectManager()
    {
        if (configurationProjectManagerTracker == null)
        {
            return null;
        }
        return configurationProjectManagerTracker.getService();
    }

    /**
     * Returns the {@link IExternalObjectProjectManager} service used to create
     * 1C external data processors/reports projects programmatically (the MCP
     * counterpart of the EDT "New External Data Processor" wizard).
     *
     * @return external object project manager or null if not available
     */
    public IExternalObjectProjectManager getExternalObjectProjectManager()
    {
        if (externalObjectProjectManagerTracker == null)
        {
            return null;
        }
        return externalObjectProjectManagerTracker.getService();
    }

    /**
     * Returns the {@link IRightInfosService} used to enumerate the rights that are valid for a given
     * metadata object (an EObject), so a role's right value / RLS can be resolved by its bilingual
     * name. Consumed by the role branch of {@code get_metadata_details} and by the role-rights writer
     * of {@code modify_metadata}.
     * <p>
     * The service is first looked up as a plain OSGi service (the EDT wiring framework registers its
     * Guice singletons as OSGi services). If the tracker is not initialized or the OSGi registration
     * is not present in the running platform, it falls back to the rights bundle's Guice injector
     * ({@code RightsPlugin.getDefault().getInjector().getInstance(IRightInfosService.class)}), which
     * is the injector that binds the service in the first place. Returns {@code null} when neither
     * route resolves it (e.g. a headless test runtime with no rights bundle activated).
     *
     * @return the right-infos service, or {@code null} if not available
     */
    public IRightInfosService getRightInfosService()
    {
        if (rightInfosServiceTracker != null)
        {
            IRightInfosService service = rightInfosServiceTracker.getService();
            if (service != null)
            {
                return service;
            }
        }
        // Fallback: the OSGi service may not be registered even though the rights bundle binds the
        // service in its Guice injector. Resolve it directly from the rights injector.
        try
        {
            RightsPlugin rightsPlugin = RightsPlugin.getDefault();
            if (rightsPlugin != null)
            {
                Injector injector = rightsPlugin.getInjector();
                if (injector != null)
                {
                    return injector.getInstance(IRightInfosService.class);
                }
            }
        }
        catch (Exception e)
        {
            Activator.logError("Failed to obtain IRightInfosService from RightsPlugin injector", e); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * Returns the {@link IEventBroker} EDT-model event broker required by the rights write tasks
     * ({@code AddRightValuesTask}, {@code AddRlsTask}, {@code EditRlsTask}, the RLS-template tasks and
     * the role-property tasks) to publish model-change events. Consumed by the role-rights writer of
     * {@code modify_metadata}.
     *
     * @return the event broker, or {@code null} if not available
     */
    public IEventBroker getEventBroker()
    {
        if (eventBrokerTracker == null)
        {
            return null;
        }
        return eventBrokerTracker.getService();
    }

    /**
     * Returns the {@link IModelObjectCollectionRuntimeOrderSorter} used by the rights write tasks
     * ({@code AddRightValuesTask}, {@code AddRlsTask}, {@code SetSetRightsForNewObjectsTask}) to keep
     * the rights collections in their canonical runtime order. Consumed by the role-rights writer of
     * {@code modify_metadata}.
     *
     * @return the collection order sorter, or {@code null} if not available
     */
    public IModelObjectCollectionRuntimeOrderSorter getCollectionOrderSorter()
    {
        if (collectionOrderSorterTracker == null)
        {
            return null;
        }
        return collectionOrderSorterTracker.getService();
    }

    /**
     * Returns the com._1c.g5.v8.dt.cli.api.workspace.IExportConfigurationFilesApi
     * (EDT "Export → Configuration to XML Files" action) — typed as
     * {@code Object}, callers invoke via reflection. Returns null when
     * the underlying CLI API plugin is not installed.
     *
     * @return export configuration files API (as Object) or null if not available
     */
    public Object getExportConfigurationFilesApi()
    {
        if (exportConfigurationFilesApiTracker == null)
        {
            return null;
        }
        return exportConfigurationFilesApiTracker.getService();
    }

    /**
     * Returns the com._1c.g5.v8.dt.cli.api.workspace.IImportConfigurationFilesApi
     * (EDT "Import → Configuration from XML Files" action) — typed as
     * {@code Object}, callers invoke via reflection. Returns null when
     * the underlying CLI API plugin is not installed.
     *
     * @return import configuration files API (as Object) or null if not available
     */
    public Object getImportConfigurationFilesApi()
    {
        if (importConfigurationFilesApiTracker == null)
        {
            return null;
        }
        return importConfigurationFilesApiTracker.getService();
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
        if (generateTranslationStringsApiTracker == null)
        {
            return null;
        }
        return generateTranslationStringsApiTracker.getService();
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
        if (synchronizeProjectApiTracker == null)
        {
            return null;
        }
        return synchronizeProjectApiTracker.getService();
    }

    /**
     * Returns the com.e1c.langtool.v8.dt.cli.api.IProjectInformationApi —
     * typed as {@code Object}, callers invoke via reflection. Returns null
     * when LanguageTool is not installed.
     *
     * @return project information API (as Object) or null if not available
     */
    public Object getProjectInformationApi()
    {
        if (projectInformationApiTracker == null)
        {
            return null;
        }
        return projectInformationApiTracker.getService();
    }

    /** LanguageTool's optional project and target language registry. */
    public Object getTranslatingProjectManager()
    {
        return translatingProjectManagerTracker == null ? null : translatingProjectManagerTracker.getService();
    }

    /**
     * Returns the EDT {@code IRuntimeDebugClientTargetManager} — typed as
     * {@code Object} to avoid a compile-time / Import-Package dependency on the
     * (possibly internal) debug-core manager type — looked up as an OSGi service
     * by class name and called via reflection ({@code listDebugTargets()}).
     * <p>
     * EDT's wiring framework registers its Guice singletons as OSGi services, so
     * the state-bearing manager singleton is reachable via the service tracker
     * without touching the non-exported {@code DebugCorePlugin} (which, unlike
     * {@code FormPlugin}/{@code MdPlugin}, exposes no {@code getInjector()}). This
     * manager enumerates debug-server targets, including sessions a user started
     * from the EDT UI ("Debug As"), which the generic
     * {@link org.eclipse.debug.core.ILaunchManager} view does not surface.
     *
     * @return the manager instance (as Object), or {@code null} if the service is
     *         not registered (e.g. headless test runtime or an EDT build that does
     *         not register it)
     */
    public Object getRuntimeDebugClientTargetManager()
    {
        if (runtimeDebugClientTargetManagerTracker == null)
        {
            return null;
        }
        return runtimeDebugClientTargetManagerTracker.getService();
    }
}
