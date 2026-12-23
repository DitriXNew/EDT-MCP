// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.util.*;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.quickaccess.*;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.*;
import static com.ditrix.edt.mcp.server.semantic.UiMessages.text;

public final class SemanticQuickAccess implements IQuickAccessComputerExtension {
    @Override public QuickAccessElement[] computeElements() { return new QuickAccessElement[0]; }
    @Override public void resetState() {}
    @Override public boolean needsRefresh() { return true; }
    @Override public QuickAccessElement[] computeElements(String filter, IProgressMonitor monitor) {
        if (filter.strip().length() < 3 || monitor.isCanceled()) { return computeElements(); }
        try {
            for (int i = 0; i < 8; i++) {
                if (monitor.isCanceled()) { return computeElements(); }
                Thread.sleep(50);
            }
            var service = SemanticUi.service();
            if (service == null || monitor.isCanceled()) { return computeElements(); }
            if (notStarted(service.status())) {
                return new QuickAccessElement[] { new Element(filter, 0, null) };
            }
            var abandoned = new java.util.concurrent.atomic.AtomicBoolean();
            var task = SemanticUi.WORK.submit(() -> service.search(SemanticUi.request(filter, 10), abandoned::get));
            SearchResult result = awaitResult(task, abandoned, monitor);
            if (result == null || monitor.isCanceled()) { return computeElements(); }
            return elements(filter, result);
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return computeElements(); }
        catch (RuntimeException e) { return computeElements(); }
    }
    /** No indexing job runs and no method is indexed yet. */
    private static boolean notStarted(IndexStatus status) {
        return status.jobId() == null && status.coverage().sources().stream().filter(s -> s.source() == Source.methods)
            .allMatch(s -> s.indexed() == 0);
    }
    private static QuickAccessElement[] elements(String filter, SearchResult result) {
        var elements = new QuickAccessElement[result.hits().size()];
        for (int i = 0; i < elements.length; i++) { elements[i] = new Element(filter, i, result.hits().get(i)); }
        return elements;
    }
    /** The search's result; null when the monitor cancels first or the search fails. Abandons an unfinished search. */
    private static SearchResult awaitResult(java.util.concurrent.Future<SearchResult> task,
        java.util.concurrent.atomic.AtomicBoolean abandoned, IProgressMonitor monitor) throws InterruptedException {
        try {
            return poll(task, monitor);
        } catch (java.util.concurrent.ExecutionException e) { return null; }
        finally { if (!task.isDone()) { abandoned.set(true); SemanticUi.cancelSearch(task); } }
    }
    /** Waits for the search in short steps; null when the monitor cancels first. */
    private static SearchResult poll(java.util.concurrent.Future<SearchResult> task, IProgressMonitor monitor)
        throws InterruptedException, java.util.concurrent.ExecutionException {
        while (true) {
            if (monitor.isCanceled()) { return null; }
            try { return task.get(50, java.util.concurrent.TimeUnit.MILLISECONDS); }
            catch (java.util.concurrent.TimeoutException e) { /* Check cancellation. */ }
        }
    }
    static final class Element extends QuickAccessElement {
        private final String query;
        private final int rank;
        private final Hit hit;
        Element(String query, int rank, Hit hit) {
            this.query = query; this.rank = rank; this.hit = hit;
        }
        @Override public String getLabel() { return hit == null ? text("startWorkspace") : hit.location().projectName() + ": " + SemanticUi.hitLabel(hit); }
        @Override public String getMatchLabel() { return getLabel() + " " + query; }
        @Override public String getSortLabel() { return String.format(Locale.ROOT, "%04d", rank); }
        @Override public String getId() {
            if (hit == null) { return "workspace/start"; }
            var location = hit.location();
            return location.projectName() + "/" + location.path() + "::" + (hit instanceof MethodHit m
                ? m.methodName() + "#" + m.declarationOrdinal() : location.startLine());
        }
        @Override public ImageDescriptor getImageDescriptor() { return null; }
        @Override public void execute() {
            if (!PlatformUI.isWorkbenchRunning()) { return; }
            var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
            if (window == null) { return; }
            if (hit != null) { SemanticUi.open(window, hit); }
            else {
                var service = SemanticUi.service();
                if (service != null) { SemanticUi.async(window.getShell(), () -> SemanticUi.confirmedStart(service, false)); }
            }
        }
    }
}
