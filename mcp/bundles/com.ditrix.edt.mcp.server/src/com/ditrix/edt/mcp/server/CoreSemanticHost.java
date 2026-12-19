// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ProjectScope;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.util.tracker.ServiceTracker;

import com.ditrix.edt.mcp.server.execution.InFlightToolCalls;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.HeadlessLifetime;
import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotationClassifier;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticJobSource;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.UnknownArguments;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectStateResult;
import com.ditrix.edt.mcp.server.utils.SemanticJobs;
import com.ditrix.edt.mcp.server.utils.WorkspacePaths;

/** Owns the optional service connection and its registrations for one core lifetime. */
final class CoreSemanticHost implements SemanticHost, AutoCloseable
{
    private final HeadlessLifetime lifetime;
    private final boolean ownsLifetime;
    private final ServiceTracker<SemanticSearchService, SemanticSearchService> tracker;
    private final List<Registration> registrations = new ArrayList<>();
    private ServiceRegistration<SemanticHost> service;
    private boolean closing;
    private boolean closed;

    CoreSemanticHost(BundleContext context, HeadlessLifetime headless)
    {
        ownsLifetime = headless == null;
        lifetime = ownsLifetime ? HeadlessLifetime.windowed() : headless;
        tracker = new ServiceTracker<>(context, SemanticSearchService.class, null);
        try { tracker.open(); }
        catch (RuntimeException | Error e) {
            try { tracker.close(); }
            catch (RuntimeException | Error cleanup) { if (cleanup != e) { e.addSuppressed(cleanup); } }
            if (ownsLifetime) { lifetime.close(); }
            throw e;
        }
    }

    void publish(BundleContext context)
    {
        synchronized (this) { ensureAdmission(); }
        var registration = context.registerService(SemanticHost.class, this, null);
        synchronized (this) {
            if (!closing && !closed) {
                service = registration;
                return;
            }
        }
        // close() won the race; the framework may already have dropped the registration.
        try { registration.unregister(); }
        catch (IllegalStateException alreadyUnregistered) { /* Nothing left to withdraw. */ }
    }

    synchronized SemanticSearchService searchService() { ensureOpen(); return tracker.getService(); }

    private static IProject project(String projectName)
    {
        var context = ProjectContext.of(projectName);
        if (!context.isOpen()) { throw new IllegalArgumentException(ProjectContext.notFoundMessage(projectName)); }
        return context.project();
    }

    @Override public <T> T readBatch(String projectName, String taskName,
        BiFunction<IBmTransaction, IProgressMonitor, T> read)
    {
        ensureOpen();
        var resolved = BmModelResolver.resolve(project(projectName));
        if (!resolved.isAvailable())
        {
            throw new IllegalStateException("BM model unavailable for '" + projectName + "'. "
                + McpConstants.RETRY_SAME_CALL_LATER);
        }
        return BmTransactions.read(resolved.getModel(), taskName, read::apply);
    }

    @Override public List<String> workspaceProjects()
    {
        ensureOpen();
        return workspaceProjects(org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getProjects(),
            // Membership needs a registered V8 project, not idle derived data: every save makes a project BUILDING.
            ProjectStateChecker::hasBmModelProjectNature, p -> ExtensionOriginUtils.resolveV8Project(p) != null);
    }

    static List<String> workspaceProjects(IProject[] projects, java.util.function.Function<IProject, Boolean> nature,
        java.util.function.Predicate<IProject> ready)
    {
        var names = new ArrayList<String>();
        for (IProject project : projects) {
            if (!project.isOpen()) { continue; }
            Boolean edt;
            boolean determined;
            try {
                edt = nature.apply(project);
                determined = edt != null && (!edt || ready.test(project));
            } catch (RuntimeException unavailable) {
                throw new IllegalStateException("Cannot determine workspace projects: " + project.getName()
                    + ". " + McpConstants.RETRY_SAME_CALL_LATER, unavailable);
            }
            if (!determined) {
                throw new IllegalStateException("Cannot determine workspace projects: " + project.getName()
                    + ". " + McpConstants.RETRY_SAME_CALL_LATER);
            }
            if (edt) { names.add(project.getName()); }
        }
        names.sort(String::compareTo);
        return List.copyOf(names);
    }

    @Override public String codeLanguage(String projectName)
    {
        ensureOpen();
        IProject requested = project(projectName);
        var v8Project = ExtensionOriginUtils.resolveV8Project(requested);
        var variant = v8Project == null ? null : v8Project.getScriptVariant();
        if (variant == null && ExtensionOriginUtils.isExtensionProject(requested)) {
            var base = ExtensionOriginUtils.resolveV8Project(ExtensionOriginUtils.resolveBaseProject(requested));
            variant = base == null ? null : base.getScriptVariant();
        }
        if (variant == null) {
            throw new IllegalStateException("Configuration script variant unavailable for " + projectName);
        }
        return variant.getName();
    }

    @Override public java.nio.file.Path projectRoot(String projectName) {
        var location = project(projectName).getLocation();
        if (location == null) { throw new IllegalStateException("Project root unavailable for " + projectName); }
        return location.toFile().toPath();
    }

    @Override public ProjectModules enumerateModules(String projectName)
    {
        IProject project = project(projectName);
        String language = codeLanguage(projectName);
        // Path B enumerates saved workspace resources, outside the BM read.
        var paths = new ArrayList<String>();
        var src = project.findMember(BslModuleUtils.SOURCE_FOLDER);
        if (src == null) {
            throw new IllegalStateException("Source folder unavailable for " + projectName);
        }
        try {
            src.accept(resource -> {
                if (resource.getType() != IResource.FILE ? WorkspacePaths.leavesProject(resource) : resource.isLinked()) {
                    // Source outside the project never reaches the index or an embedding provider.
                    Log.warning("Semantic index skipped '" + resource.getFullPath() + "': " + WorkspacePaths.LEAVES_PROJECT);
                    return false;
                }
                if (resource instanceof IFile file && "bsl".equalsIgnoreCase(file.getFileExtension())) {
                    paths.add(file.getProjectRelativePath().removeFirstSegments(1).toPortableString());
                }
                return true;
            });
        } catch (CoreException e) {
            throw new IllegalStateException("Cannot enumerate modules for " + projectName, e);
        }
        paths.sort(String::compareTo);
        return new ProjectModules(language, oldCommentFormat(projectName), paths);
    }

    @Override public boolean oldCommentFormat(String projectName) {
        // EDT DocumentationCommentProperties.read uses this project preference and default.
        return new ProjectScope(project(projectName)).getNode("DocumentationCommentProperties")
            .getBoolean("oldCommentFormat", true);
    }

    @Override public ModuleFingerprint moduleFingerprint(String projectName, String modulePath)
    {
        ensureOpen();
        // Only a hash leaves this method, and enumerateModules skipped folders outside the project; the module text
        // itself is loaded through loadModule, which checks its real location.
        var file = BslModuleFiles.resolveModuleFileForListing(project(projectName), modulePath);
        if (file == null || !file.exists()) { throw new IllegalStateException("Saved module disappeared: " + modulePath); }
        if (WorkspacePaths.leavesProject(file)) { throw new IllegalStateException("Saved module " + modulePath + ": " + WorkspacePaths.LEAVES_PROJECT); }
        try (var in = file.getContents()) {
            byte[] bytes = in.readAllBytes();
            String source = new String(bytes, java.nio.charset.Charset.forName(file.getCharset()));
            if (source.startsWith("\uFEFF")) { source = source.substring(1); }
            String metadata = "";
            var parent = file.getParent();
            var mdo = parent.getFile(new org.eclipse.core.runtime.Path(parent.getName() + ".mdo"));
            if (mdo.exists()) {
                try (var meta = mdo.getContents()) { metadata = sha256(meta.readAllBytes()); }
            }
            return new ModuleFingerprint(sha256(bytes),
                sha256(source.getBytes(java.nio.charset.StandardCharsets.UTF_8)), metadata);
        } catch (java.io.IOException | CoreException e) {
            throw new IllegalStateException("Cannot fingerprint saved module: " + modulePath, e);
        }
    }

    private static String sha256(byte[] bytes)
    {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    @Override public Module loadModule(String projectName, String modulePath)
    {
        ensureOpen();
        return BslModuleModels.loadModuleForIndex(project(projectName), modulePath);
    }

    @Override public List<SourceMethod> sourceMethods(Module module, List<String> lines)
    {
        return savedSourceMethods(module, lines);
    }

    /**
     * The saved-text declarations through the shared recovery scan; null, keeping the model's methods, when EDT
     * parsed the module cleanly or the text has a layout the line scanner cannot delimit.
     */
    static List<SourceMethod> savedSourceMethods(Module module, List<String> lines) // NOSONAR null = keep the model
    {
        if (module == null || !BslMethodRecovery.isParseUnverified(module.eResource()))
        {
            return null; // NOSONAR null (not empty) means keep the model's methods
        }
        BslMethodRecovery.TextScan text = BslMethodRecovery.scan(lines);
        if (!text.addressable())
        {
            return null; // NOSONAR null (not empty) means keep the model's methods
        }
        List<Method> models = new ArrayList<>(module.allMethods());
        List<SourceMethod> methods = new ArrayList<>();
        for (BslModuleUtils.MethodSpan span : text.spans())
        {
            Method model = null;
            for (Method candidate : models)
            {
                if (text.matching(candidate.getName(), BslSourceLocations.getStartLine(candidate)) == span)
                {
                    model = candidate;
                    break;
                }
            }
            models.remove(model);
            methods.add(new SourceMethod(span.name, span.isFunction, text.exported(span), span.declarationLine + 1,
                span.endLine + 1, span.complete, text.signature(span), model));
        }
        return methods;
    }

    @Override public String busyReason()
    {
        synchronized (this) { if (closing || closed) { return null; } }
        return busyReason(InFlightToolCalls.report(null).calls(), CoreSemanticHost::readOnlyTool,
            org.eclipse.core.resources.ResourcesPlugin.getWorkspace().getRoot().getProjects(),
            ProjectStateChecker::hasBmModelProjectNature, ProjectStateChecker::checkProjectState);
    }

    /** A running model-changing tool first, then the first EDT project that is loading or building. */
    static String busyReason(List<InFlightToolCalls.Snapshot> calls, java.util.function.Predicate<String> readOnly,
        IProject[] projects, java.util.function.Function<IProject, Boolean> nature,
        java.util.function.Function<IProject, ProjectStateResult> state)
    {
        for (var call : calls) {
            if (!readOnly.test(call.tool())) { return "tool " + call.tool() + " is running"; }
        }
        for (IProject project : projects) {
            if (!project.isOpen() || !Boolean.TRUE.equals(nature.apply(project))) { continue; }
            var verdict = state.apply(project);
            if (loadingOrBuilding(verdict)) {
                return "project " + project.getName() + " is " + (verdict.getState() == ProjectState.BUILDING ? "building" : "loading");
            }
        }
        return null;
    }

    static boolean loadingOrBuilding(ProjectStateResult verdict)
    {
        if (verdict.getState() == ProjectState.BUILDING) { return true; }
        var reason = verdict.getReason();
        return reason != null && switch (reason) {
            case CONTEXT_NOT_STARTED, CONTEXT_STARTING, CONTEXT_RESTARTING, MODEL_NOT_REGISTERED -> true;
            default -> false;
        };
    }

    private static boolean readOnlyTool(String name)
    {
        IMcpTool tool = McpToolRegistry.getInstance().getTool(name);
        return tool != null ? UnknownArguments.isReadOnly(tool)
            : Boolean.TRUE.equals(ToolAnnotationClassifier.classify(name).getReadOnlyHint());
    }

    @Override public Kind kind() { ensureOpen(); return HostKind.current() == HostKind.HEADLESS ? Kind.HEADLESS : Kind.GUI; }

    @Override public synchronized Registration registerJobSource(SemanticJobSource source)
    {
        ensureAdmission();
        return remember(SemanticJobs.register(source));
    }

    @Override public synchronized Registration acquireLease(Duration maximumDuration, Runnable onExpiry)
    {
        ensureAdmission();
        return remember(lifetime.boundedLease(maximumDuration, onExpiry)::close);
    }

    @Override public synchronized Registration registerPreDrain(Runnable callback)
    {
        ensureAdmission();
        return remember(lifetime.registerPreDrain(callback)::close);
    }

    private void ensureAdmission()
    {
        if (closing) { throw new IllegalStateException("Semantic host is stopping"); }
        ensureOpen();
    }

    private synchronized void ensureOpen()
    {
        if (closed) { throw new IllegalStateException("Semantic host is stopping"); }
    }

    private Registration remember(Registration registration)
    {
        registrations.add(registration);
        return () -> {
            synchronized (this) {
                if (!registrations.remove(registration)) { return; }
            }
            registration.close();
        };
    }

    @Override public void close()
    {
        List<Registration> pending;
        synchronized (this) {
            if (closing) { return; }
            closing = true;
        }
        lifetime.quiesce();
        synchronized (this) {
            closed = true;
            pending = List.copyOf(registrations);
            registrations.clear();
        }
        try {
            if (service != null) { service.unregister(); }
        } finally {
            try { tracker.close(); }
            finally {
                for (var registration : pending) {
                    try { registration.close(); }
                    catch (RuntimeException e) { Activator.logError("Cannot close semantic host registration", e); }
                }
                if (ownsLifetime) { lifetime.close(); }
            }
        }
    }
}
