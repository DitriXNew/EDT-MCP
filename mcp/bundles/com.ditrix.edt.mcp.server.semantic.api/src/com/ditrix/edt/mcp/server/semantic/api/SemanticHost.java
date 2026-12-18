// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic.api;

import java.time.Duration;
import java.util.List;
import java.util.function.BiFunction;

import org.eclipse.core.runtime.IProgressMonitor;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;

/** Core-owned host operations; no dependency on core implementation packages. */
public interface SemanticHost
{
    enum Kind { GUI, HEADLESS }

    interface Registration extends AutoCloseable
    {
        @Override void close();
    }

    Duration DEFAULT_LEASE_DURATION = Duration.ofHours(6);

    /** Read one short batch; return only detached data, never transaction-owned objects. */
    <T> T readBatch(String projectName, String taskName, BiFunction<IBmTransaction, IProgressMonitor, T> read);

    /** All open EDT projects, sorted by name. */
    List<String> workspaceProjects();

    /** Saved module paths and project-local dialect/comment settings. */
    record ProjectModules(String codeLanguage, boolean oldCommentFormat, List<String> paths)
    {
        public ProjectModules { paths = List.copyOf(paths); }
    }

    ProjectModules enumerateModules(String projectName);

    /** Physical root of an open project; relative user folder settings resolve here. */
    default java.nio.file.Path projectRoot(String projectName) { throw new UnsupportedOperationException(); }

    /** Read the project-local BSL script variant. */
    String codeLanguage(String projectName);

    /** Read only the project-local comment format, without enumerating source files. */
    default boolean oldCommentFormat(String projectName) { return true; }

    /** Saved-byte and metadata fingerprints; null if a host cannot supply them. */
    record ModuleFingerprint(String sourceBytesHash, String sourceTextHash, String metadataHash) { }
    default ModuleFingerprint moduleFingerprint(String projectName, String modulePath) { return null; }

    /** Load a fresh module AST for a project-relative module path, or null if unavailable. */
    Module loadModule(String projectName, String modulePath);

    /**
     * A method declaration read from the saved text of a module EDT parsed with syntax errors. Lines are
     * 1-based; {@code model} is the EDT method declaring it, or null when the model dropped it.
     */
    record SourceMethod(String name, boolean function, boolean export, int declarationLine, int endLine,
        boolean complete, String signature, Method model) { }

    /**
     * Every method declaration of the saved text, when EDT's parse of the module has syntax errors and its
     * model may end a method early or drop the ones after the error; null, keeping the model's methods, when the
     * parse is clean or the text's layout leaves its method bounds in doubt.
     */
    default List<SourceMethod> sourceMethods(Module module, List<String> lines) { return null; } // NOSONAR null = keep the model

    /**
     * Why automatic indexing should wait now (a project loading or building, a model-changing tool running),
     * or null when EDT is idle. Cheap and non-blocking; never called on the UI thread.
     */
    default String busyReason() { return null; }

    /** Return the current host kind. */
    Kind kind();

    /** Register an indexing job source until the returned registration closes. */
    Registration registerJobSource(SemanticJobSource source);

    /**
     * Hold a headless host alive until the worker exits. At maximumDuration (headless only),
     * onExpiry must only signal checkpoint/stop and return. GUI leases do not expire.
     * Callbacks run on daemon threads, are never interrupted, and are awaited for at most three
     * seconds in total per stop phase. The worker closes its lease on exit; an unconfirmed
     * lease is force-released after the ten-second stop grace.
     */
    Registration acquireLease(Duration maximumDuration, Runnable onExpiry);

    /** Acquire a lease with the default six-hour headless maximum. */
    default Registration acquireLease(Runnable onExpiry)
    {
        return acquireLease(DEFAULT_LEASE_DURATION, onExpiry);
    }

    /**
     * Register a checkpoint/stop request before host shutdown or close, in either host kind.
     * The callback must only signal and return; it is never interrupted even on timeout.
     * The worker confirms exit by closing its lease, otherwise the host force-releases it
     * after the stop grace.
     */
    Registration registerPreDrain(Runnable callback);
}
