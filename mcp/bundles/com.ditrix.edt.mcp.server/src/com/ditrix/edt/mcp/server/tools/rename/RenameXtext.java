/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.ltk.core.refactoring.participants.CheckConditionsContext;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactPass;
import com.ditrix.edt.mcp.server.utils.EdtAccess;

/** Runs the two cancellable Xtext searches for exact references and BSL changes. */
final class RenameXtext
{
    private final MetadataRenameService service;

    RenameXtext(MetadataRenameService service)
    {
        this.service = service;
    }

    /** Xtext rename element context interface class name. */
    private static final String IRENAME_ELEMENT_CONTEXT_CLASS =
        "org.eclipse.xtext.ui.refactoring.ui.IRenameElementContext"; //$NON-NLS-1$

    /** EDT search-core SearchIn enum class name. */
    private static final String SEARCH_IN_CLASS = "com._1c.g5.v8.dt.search.core.SearchIn"; //$NON-NLS-1$

    /**
     * The exact-match pass: the plain Xtext rename plus EDT's text search, run with no BM read of
     * ours open (see {@link RenamePreview#buildPreview}). Returns EDT's raw matches; they are turned into
     * locations later, inside the render read, by {@link RenamePreview#exactMatchesOf}.
     */
    ExactPass exactMatchPass(IProject project, MdObject targetObject, String newName)
    {
        service.control.checkCanceled();
        try
        {
            Object bslInjector = RenameSearchers.getBslInjector();
            Object renameProvider = RenameReflection.invokeMethod(bslInjector, RenameSearchers.GET_INSTANCE, new Class<?>[] {Class.class},
                RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslBmRenameRefactoringProvider")); //$NON-NLS-1$
            Object renameContext = renameContextOf(project, targetObject);
            Object refactoring = RenameReflection.invokeMethod(renameProvider, "getRenameRefactoring", new Class<?>[] { //$NON-NLS-1$
                RenameReflection.getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            Object processor = refactoring != null ? RenameReflection.invokeNoArg(refactoring, "getProcessor") : null; //$NON-NLS-1$
            if (processor == null)
            {
                processor = RenameReflection.invokeMethod(renameProvider, "getRenameProcessor", new Class<?>[] { //$NON-NLS-1$
                RenameReflection.getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            }
            if (processor == null)
            {
                Log.warning("rename_metadata_object: exact match pipeline got null rename processor"); //$NON-NLS-1$
                return ExactPass.NONE;
            }

            Change normalChange = createRenameChange(refactoring, processor, newName);

            String oldName = (String) RenameReflection.invokeMethod(processor, "getOriginalName", new Class<?>[0]); //$NON-NLS-1$
            EObject contextElement = (EObject) RenameReflection.invokeMethod(processor, "getContextElement", new Class<?>[0]); //$NON-NLS-1$
            if (normalChange == null || oldName == null || contextElement == null)
            {
                Log.warning("rename_metadata_object: exact match pipeline missing base state: " //$NON-NLS-1$
                    + "normalChange=" + (normalChange != null) + ", oldName=" + oldName //$NON-NLS-1$ //$NON-NLS-2$
                    + ", contextElement=" + (contextElement != null)); //$NON-NLS-1$
                return ExactPass.NONE;
            }

            Object supplier = RenameReflection.invokeMethod(bslInjector, RenameSearchers.GET_INSTANCE, new Class<?>[] {Class.class},
                RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslTextSearchRefactoringSupplier")); //$NON-NLS-1$

            Object searchInjector = RenameSearchers.getSearchCoreInjector();
            Object factory = RenameReflection.invokeMethod(searchInjector, RenameSearchers.GET_INSTANCE, new Class<?>[] {Class.class},
                RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringParticipantFactory")); //$NON-NLS-1$
            Object participant = RenameReflection.invokeMethod(factory, "create", new Class<?>[] {String.class, EObject.class, //$NON-NLS-1$
                RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.ITextSearchRefactoringSupplier")}, //$NON-NLS-1$
                oldName, contextElement, supplier);

            Object collector = RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.refactoring.TextSearchRefactoringResultCollector") //$NON-NLS-1$
                .getConstructor(String.class)
                .newInstance(oldName);
            Object searchScopeSettings = RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.TextSearchScopeSettings") //$NON-NLS-1$
                .getConstructor()
                .newInstance();
            Object modules = RenameReflection.getEnumConstant(SEARCH_IN_CLASS, "MODULES"); //$NON-NLS-1$
            Object dcs = RenameReflection.getEnumConstant(SEARCH_IN_CLASS, "DCS"); //$NON-NLS-1$
            Object dynamicListQuery = RenameReflection.getEnumConstant(SEARCH_IN_CLASS, "DYNAMIC_LIST_QUERY"); //$NON-NLS-1$
            RenameReflection.invokeMethod(searchScopeSettings, "addSearchIn", new Class<?>[] {modules.getClass().arrayType()}, //$NON-NLS-1$
                RenameReflection.arrayOf(modules.getClass(), modules, dcs, dynamicListQuery));
            @SuppressWarnings("unchecked")
            Collection<IProject> projects = (Collection<IProject>) RenameReflection.invokeMethod(participant, "getProjects", //$NON-NLS-1$
                new Class<?>[] {IProject.class}, project);
            RenameReflection.invokeMethod(searchScopeSettings, "addProjects", new Class<?>[] {Collection.class}, projects); //$NON-NLS-1$

            @SuppressWarnings("unchecked")
            Collection<String> searchStrings = (Collection<String>) RenameReflection.invokeMethod(supplier, "getSearchStrings", //$NON-NLS-1$
                new Class<?>[] {EObject.class, String.class}, contextElement, oldName);
            // TextSearcher's constructor is NOT stable across EDT builds: search.core 13.0.0 takes
            // seven parameters, 14.0.0 those same seven plus a trailing IDerivedDataManagerProvider,
            // and NEITHER matches the eight-parameter shape (a boolean second) this code used to pin -
            // that pin had been dead for at least two releases without anything noticing.
            // Pinning any one signature is therefore wrong in both directions - and typing it is
            // wrong too, because we COMPILE against the target platform but RUN on whatever EDT the
            // user has, so the compiler would certify a signature the runtime does not have.
            //
            // So bind by TYPE instead of by position: take the widest public constructor whose every
            // parameter can be satisfied from the participant's own collaborators, and let a genuinely
            // unsatisfiable signature fail loudly below rather than degrade to "no exact matches".
            List<Object> collaborators = new ArrayList<>(RenameSearchers.reflectiveFieldValues(participant));
            collaborators.add(EdtAccess.projects().getBmModelManager());
            collaborators.add(searchScopeSettings);
            collaborators.add(collector);
            Class<?> textSearcherClass = RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.TextSearcher"); //$NON-NLS-1$
            searchAll(searchStrings,
                searchString -> RenameSearchers.newTextSearcher(textSearcherClass, searchString, collaborators));

            Collection<?> matches = (Collection<?>) RenameReflection.invokeMethod(supplier, "getMatches", //$NON-NLS-1$
                new Class<?>[] {Change.class, RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.search.core.SimpleSearchResultCollector")}, //$NON-NLS-1$
                normalChange, collector);
            return new ExactPass(matches);
        }
        catch (Exception e)
        {
            service.control.rethrowIfCanceled();
            Log.error("Error collecting exact rename matches", e); //$NON-NLS-1$
            return ExactPass.NONE;
        }
    }

    /**
     * The Xtext rename context of the target, built inside a short read of ours: it reads the
     * target's URI and EClass.
     */
    private Object renameContextOf(IProject project, MdObject targetObject) throws Exception // NOSONAR reflective boundary
    {
        Object[] context = new Object[1];
        Exception[] failure = new Exception[1];
        service.readBoundary(project, "Prepare metadata rename context", () -> {
            try
            {
                context[0] = RenameSearchers.createRenameElementContext(targetObject);
            }
            catch (Exception e)
            {
                failure[0] = e;
            }
            return null;
        });
        if (failure[0] != null)
        {
            throw failure[0];
        }
        return context[0];
    }

    /** Builds one {@code TextSearcher} for a search string; reflective because its constructor drifts. */
    @FunctionalInterface
    interface SearcherFactory
    {
        Object create(String searchString) throws Exception; // NOSONAR reflective construction
    }

    /**
     * Runs {@code TextSearcher.search(IProgressMonitor)} once per search string, handing each run a
     * monitor that follows this call's own, and stops between strings once that one is cancelled.
     *
     * @param searchStrings the strings EDT's supplier asks to search for
     * @param factory builds the searcher for one string
     * @throws Exception whatever the reflective call raises
     */
    void searchAll(Collection<String> searchStrings, SearcherFactory factory) throws Exception // NOSONAR reflective boundary
    {
        for (String searchString : searchStrings)
        {
            service.control.checkCanceled();
            Object searcher = factory.create(searchString);
            RenameReflection.invokeMethod(searcher, "search", //$NON-NLS-1$
                new Class<?>[] {RenameReflection.getClassOrThrow("org.eclipse.core.runtime.IProgressMonitor")}, service.control.passMonitor()); //$NON-NLS-1$
        }
    }

    /**
     * The EDT BSL rename pass, run with no BM read of ours open (see {@link RenamePreview#buildPreview}).
     *
     * @return EDT's BSL rename change, or {@code null} when there is none or the pass failed
     */
    Change edtBslPass(IProject project, MdObject targetObject, String newName)
    {
        service.control.checkCanceled();
        try
        {
            Object bslInjector = RenameSearchers.getBslInjector();
            Object renameProvider = RenameReflection.invokeMethod(bslInjector, RenameSearchers.GET_INSTANCE, new Class<?>[] {Class.class},
                RenameReflection.getClassOrThrow("com._1c.g5.v8.dt.bsl.bm.ui.refactoring.BslBmRenameRefactoringProvider")); //$NON-NLS-1$
            Object renameContext = renameContextOf(project, targetObject);
            Object refactoring = RenameReflection.invokeMethod(renameProvider, "getRenameRefactoring", new Class<?>[] { //$NON-NLS-1$
                RenameReflection.getClassOrThrow(IRENAME_ELEMENT_CONTEXT_CLASS)}, renameContext);
            if (refactoring == null)
            {
                return null;
            }
            Object processor = RenameReflection.invokeNoArg(refactoring, "getProcessor"); //$NON-NLS-1$
            if (processor == null)
            {
                return null;
            }
            return createRenameChange(refactoring, processor, newName);
        }
        catch (Exception e)
        {
            service.control.rethrowIfCanceled();
            Log.error("Error building EDT BSL preview changes", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Runs the Xtext rename's condition checks and change creation, handing them a monitor that
     * follows this call's own, so the reference search inside them stops when the preview is
     * stopped. Package-visible for the cancellation tests.
     */
    Change createRenameChange(Object refactoring, Object processor, String newName) throws Exception // NOSONAR reflective boundary
    {
        service.control.checkCanceled();
        RenameReflection.invokeMethod(processor, "setNewName", new Class<?>[] {String.class}, newName); //$NON-NLS-1$
        IProgressMonitor progressMonitor = service.control.passMonitor();
        Class<?> monitorClass = RenameReflection.getClassOrThrow("org.eclipse.core.runtime.IProgressMonitor"); //$NON-NLS-1$

        if (refactoring != null)
        {
            RenameReflection.invokeMethod(refactoring, "checkInitialConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
            RenameReflection.invokeMethod(refactoring, "checkFinalConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
            return (Change) RenameReflection.invokeMethod(refactoring, "createChange", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
        }

        RenameReflection.invokeMethod(processor, "checkInitialConditions", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
        RenameReflection.invokeMethod(processor, "checkFinalConditions", new Class<?>[] {monitorClass, CheckConditionsContext.class}, //$NON-NLS-1$
            progressMonitor, new CheckConditionsContext());
        return (Change) RenameReflection.invokeMethod(processor, "createChange", new Class<?>[] {monitorClass}, progressMonitor); //$NON-NLS-1$
    }
}
