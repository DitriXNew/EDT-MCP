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
            var projects = SemanticUi.projects();
            String project = projects.contains(SemanticUi.lastProject) ? SemanticUi.lastProject
                : projects.stream().findFirst().orElse(null);
            if (project == null) { return computeElements(); }
            var status = service.status(project);
            if (status.jobId() == null && status.coverage().sources().stream().filter(s -> s.source() == Source.methods)
                .allMatch(s -> s.indexed() == 0)) {
                return new QuickAccessElement[] { new Element(project, filter, 0, null) };
            }
            var abandoned = new java.util.concurrent.atomic.AtomicBoolean();
            var task = SemanticUi.WORK.submit(() -> service.search(SemanticUi.request(project, filter, 10), abandoned::get));
            SearchResult result;
            try {
                while (true) {
                    if (monitor.isCanceled()) { return computeElements(); }
                    try { result = task.get(50, java.util.concurrent.TimeUnit.MILLISECONDS); break; }
                    catch (java.util.concurrent.TimeoutException e) { /* Check cancellation. */ }
                }
            } catch (java.util.concurrent.ExecutionException e) { return computeElements(); }
            finally { if (!task.isDone()) { abandoned.set(true); SemanticUi.cancelSearch(task); } }
            if (monitor.isCanceled()) { return computeElements(); }
            var elements = new QuickAccessElement[result.hits().size()];
            for (int i = 0; i < elements.length; i++) { elements[i] = new Element(project, filter, i, result.hits().get(i)); }
            return elements;
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); return computeElements(); }
        catch (RuntimeException e) { return computeElements(); }
    }
    static final class Element extends QuickAccessElement {
        private final String project, query;
        private final int rank;
        private final Hit hit;
        Element(String project, String query, int rank, Hit hit) {
            this.project = project; this.query = query; this.rank = rank; this.hit = hit;
        }
        @Override public String getLabel() { return hit == null ? text("startProject", project) : SemanticUi.hitLabel(hit); }
        @Override public String getMatchLabel() { return getLabel() + " " + query; }
        @Override public String getSortLabel() { return String.format(Locale.ROOT, "%04d", rank); }
        @Override public String getId() {
            if (hit == null) { return project + "/start"; }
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
                if (service != null) { SemanticUi.async(window.getShell(), () -> service.start(project)); }
            }
        }
    }
}
