// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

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
import com._1c.g5.v8.dt.search.core.text.ITextSearchIndexProvider;
import com.e1c.g5.dt.applications.IApplicationManager;

/** Capabilities of the live EDT trackers. Clients resolve only the group they use. */
public final class EdtAccess
{
    private EdtAccess() { }

    public interface Projects
    {
        ProjectRestartEvidence getProjectRestartEvidence();

        IV8ProjectManager getV8ProjectManager();

        IDtProjectManager getDtProjectManager();

        IWorkspaceOrchestrator getWorkspaceOrchestrator();

        IDtProjectResourceLifecycleBootstrap getDtProjectLifecycleBootstrap();

        IConfigurationProvider getConfigurationProvider();

        IBmModelManager getBmModelManager();

        IDerivedDataManagerProvider getDerivedDataManagerProvider();

        ITextSearchIndexProvider getTextSearchIndexProvider();

        IServicesOrchestrator getServicesOrchestrator();

        BmAwareResourceSetProvider getResourceSetProvider();

        IExtensionProjectManager getExtensionProjectManager();

        IConfigurationProjectManager getConfigurationProjectManager();

        IExternalObjectProjectManager getExternalObjectProjectManager();

        IModelObjectFactory getModelObjectFactory();

        IModelObjectFactory getFormModelObjectFactory();

        ITopObjectFqnGenerator getTopObjectFqnGenerator();

        Object getExportConfigurationFilesApi();

        Object getImportConfigurationFilesApi();

        Object getSynchronizeProjectApi();

        Object getProjectInformationApi();

        Object getTranslatingProjectManager();

        IEventBroker getEventBroker();

        IModelObjectCollectionRuntimeOrderSorter getCollectionOrderSorter();
    }

    public interface Applications
    {
        IRuntimeRegistry getRuntimeRegistry();

        IApplicationManager getApplicationManager();

        IInfobaseManager getInfobaseManager();

        IInfobaseAssociationContextProvider getInfobaseAssociationContextProvider();

        IInfobaseAssociationManager getInfobaseAssociationManager();

        Object getRuntimeDebugClientTargetManager();
    }

    public interface Editors
    {
        INavigatorContentProviderStateProvider getNavigatorStateProvider();

        IMdRefactoringService getMdRefactoringService();

        IFormRefactoringService getFormRefactoringService();

        FormAttributeManagementService getFormAttributeManagementService();

        FormAttributeDeletion getFormAttributeDeletion();

        com._1c.g5.v8.dt.md.ui.presentation.IPresentationService getPresentationService();

        IRightInfosService getRightInfosService();
    }

    public interface Integration
    {
        com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService getSemanticSearchService();

        Object getGenerateTranslationStringsApi();
    }

    public interface Services extends Projects, Applications, EdtValidationServices, Editors, Integration { }

    private static final AtomicReference<Supplier<Services>> PROVIDER = new AtomicReference<>(() -> null);

    public static void install(Supplier<Services> source)
    {
        PROVIDER.set(source);
    }

    public static Projects projects()
    {
        return PROVIDER.get().get();
    }

    public static Applications applications()
    {
        return PROVIDER.get().get();
    }

    public static EdtValidationServices validation()
    {
        return PROVIDER.get().get();
    }

    public static Editors editors()
    {
        return PROVIDER.get().get();
    }

    public static Integration integration()
    {
        return PROVIDER.get().get();
    }
}
