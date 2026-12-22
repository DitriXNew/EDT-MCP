// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import com.google.gson.JsonObject;

final class SidecarProcess implements AutoCloseable {
    private final Process process;
    private final AutoCloseable job;
    private final ExecutorService requests;
    private final BlockingQueue<Object> replies = new ArrayBlockingQueue<>(2);
    private long id;
    private volatile boolean closed;
    private static final Object EOF = new Object();

    SidecarProcess(List<String> command, boolean windows, java.util.function.Consumer<String> log) throws IOException {
        this(launch(command), windows, log);
    }

    SidecarProcess(List<String> command, boolean windows, java.util.function.Consumer<String> log, Runnable release) throws IOException {
        this(launchLeased(command, release), windows, log);
    }

    private static Process launch(List<String> command) throws IOException {
        var args = new ArrayList<>(command);
        args.add("--parent-pid"); args.add(Long.toString(ProcessHandle.current().pid()));
        return new ProcessBuilder(args).directory(new java.io.File(command.get(0)).getAbsoluteFile().getParentFile()).start();
    }

    private static Process launchLeased(List<String> command, Runnable release) throws IOException {
        Process child;
        try { child = launch(command); }
        catch (IOException | RuntimeException | Error e) { release.run(); throw e; }
        // Bind the lease before Windows job/pipe setup: even a constructor
        // failure must not release it until the just-launched child exits.
        child.onExit().thenRun(release);
        return child;
    }

    SidecarProcess(Process process, boolean windows, java.util.function.Consumer<String> log) throws IOException {
        this.process = process;
        try { job = windows ? new WindowsSidecarJob(process) : () -> {}; }
        catch (Throwable e) {
            process.destroyForcibly();
            closeStreams();
            if (e instanceof Error fatal && !(e instanceof LinkageError)) { throw fatal; }
            throw new IOException("Cannot bind Windows sidecar lifetime", e);
        }
        ExecutorService requestExecutor = null;
        try {
            requestExecutor = Executors.newSingleThreadExecutor(r -> daemon(r, "EDT sidecar request"));
            requests = requestExecutor;
            daemon(this::readReplies, "EDT sidecar stdout").start();
            daemon(() -> drainStderr(process, log), "EDT sidecar stderr").start();
        } catch (Throwable e) { // NOSONAR stop the half-started sidecar, then rethrow
            if (requestExecutor != null) { requestExecutor.shutdownNow(); }
            process.destroyForcibly();
            try { job.close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
            closeStreams();
            throw e;
        }
    }

    // On the stdout thread: queues reply lines until EOF, then always queues EOF.
    private void readReplies() {
        try (var in = new BufferedInputStream(process.getInputStream())) {
            while (true) {
                String line = line(in);
                if (line == null || !replies.offer(line)) { break; }
            }
        } catch (IOException e) { /* The waiting caller observes EOF. */ }
        finally {
            // EOF must reach a waiting request; a full queue means the sidecar broke the protocol, so drop the oldest line.
            while (!replies.offer(EOF)) { replies.poll(); }
        }
    }

    // On the stderr thread: logs the lines the filter lets through until the process ends.
    private static void drainStderr(Process child, java.util.function.Consumer<String> log) {
        try (var in = new BufferedInputStream(child.getErrorStream())) {
            var filter = new StderrFilter();
            for (String line; (line = stderrLine(in)) != null;) {
                if (filter.accept(line, System.nanoTime())) { logIgnoringFailure(log, line); }
            }
        } catch (IOException e) { /* Process ended. */ }
    }

    private static void logIgnoringFailure(java.util.function.Consumer<String> log, String line) {
        try { log.accept(line); }
        catch (RuntimeException e) { /* Continue draining during host teardown. */ }
    }

    /** An error line always reaches the log, up to 100 per process; any other line at most once per 5 s. */
    static final class StderrFilter {
        private static final java.util.regex.Pattern ROUTINE = java.util.regex.Pattern.compile("\\b(WARN|INFO|DEBUG|TRACE)\\b");
        private static final java.util.regex.Pattern ERROR = java.util.regex.Pattern.compile("(?i)\\b(error|panicked|fatal)\\b");
        private long last;
        private boolean routineLogged;
        private int errors;

        boolean accept(String line, long nanos) {
            if (!ROUTINE.matcher(line).find() && ERROR.matcher(line).find()) { return errors++ < 100; }
            if (routineLogged && nanos - last <= TimeUnit.SECONDS.toNanos(5)) { return false; }
            routineLogged = true;
            last = nanos;
            return true;
        }
    }

    static Thread daemon(Runnable run, String name) {
        Thread thread = new Thread(run, name); thread.setDaemon(true); return thread;
    }

    static final int MAX_STDERR_LINE = 2048;

    /** One stderr line, cut to MAX_STDERR_LINE bytes; the rest of a longer line is drained, not kept. */
    static String stderrLine(InputStream in) throws IOException {
        var bytes = new ByteArrayOutputStream();
        boolean cut = false;
        int b;
        while ((b = in.read()) != -1 && b != '\n') {
            if (bytes.size() < MAX_STDERR_LINE) { bytes.write(b); } else { cut = true; }
        }
        if (b == -1 && bytes.size() == 0 && !cut) { return null; }
        String line = new String(bytes.toByteArray(), StandardCharsets.UTF_8).stripTrailing();
        return cut ? line + " [truncated]" : line;
    }

    private static String line(InputStream in) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int b; (b = in.read()) != -1;) {
            if (b == '\n') {
                return StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())).toString();
            }
            if (bytes.size() == SidecarProtocol.MAX_LINE) { throw new IOException("Sidecar response too large"); }
            bytes.write(b);
        }
        return null;
    }

    boolean alive() { return !closed && process.isAlive(); }

    static final class ProcessExited extends IOException {
        private static final long serialVersionUID = 1L;

        ProcessExited(String reason, Throwable cause) { super(reason, cause); }
    }

    static final class RequestTimeout extends IOException {
        private static final long serialVersionUID = 1L;

        RequestTimeout() { super("Sidecar request timed out"); }
    }

    // Exactly one request may be outstanding on a slot. The async reader owns its
    // request id even if the original query caller has already left.
    static final class Request {
        final long id;
        final CompletableFuture<JsonObject> reply = new CompletableFuture<>();
        final LongSupplier nanoClock;
        final long stallNanos;
        volatile Long sentAt, completedAt;

        Request(long id, Duration stall, LongSupplier nanoClock) {
            this.id = id; this.stallNanos = stall.toNanos(); this.nanoClock = nanoClock;
        }

        boolean stalled() {
            Long sent = sentAt, completed = completedAt;
            return sent != null && (completed == null ? nanoClock.getAsLong() : completed) - sent >= stallNanos;
        }

        JsonObject await(long deadline, BooleanSupplier cancelled) throws IOException {
            try {
                return awaitReply(deadline, cancelled);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); throw new EmbeddingProvider.QueryNotReady("Embedding stopped");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException io) { throw io; }
                throw new IOException("Sidecar request failed", e.getCause());
            }
        }

        private JsonObject awaitReply(long deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException, ExecutionException {
            while (true) {
                ModelStore.checkCancelled(cancelled);
                if (stalled()) { throw new RequestTimeout(); }
                long remaining = deadline - nanoClock.getAsLong();
                if (remaining <= 0) { throw new EmbeddingProvider.QueryNotReady("Embedding query budget exhausted; retry later"); }
                try {
                    var result = reply.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                    if (stalled()) { throw new RequestTimeout(); }
                    if (completedAt - deadline > 0) {
                        throw new EmbeddingProvider.QueryNotReady("Embedding query budget exhausted; retry later");
                    }
                    return result;
                } catch (TimeoutException e) { /* Recheck caller and send-time deadlines. */ }
            }
        }
    }

    Request send(String method, Map<String, ?> params, Duration stall, LongSupplier nanoClock) throws IOException {
        var request = new Request(++id, stall, nanoClock);
        byte[] bytes = SidecarProtocol.request(request.id, method, params);
        if (bytes.length > SidecarProtocol.MAX_LINE) { throw new IOException("Sidecar request too large"); }
        requests.execute(() -> {
            try {
                var out = process.getOutputStream();
                request.sentAt = nanoClock.getAsLong();
                writeRequestLine(out, bytes);
                Object response = replies.take();
                if (response == EOF) { throw new ProcessExited(exitReason(), null); }
                var result = SidecarProtocol.response((String)response, request.id);
                request.completedAt = nanoClock.getAsLong();
                request.reply.complete(result);
            } catch (Throwable e) {
                // The request worker is interrupted only by close(); keep the flag for the pool to see.
                if (e instanceof InterruptedException) { Thread.currentThread().interrupt(); }
                request.completedAt = nanoClock.getAsLong();
                request.reply.completeExceptionally(e);
                if (e instanceof Error fatal) { throw fatal; }
            }
        });
        return request;
    }

    private void writeRequestLine(OutputStream out, byte[] bytes) throws IOException, InterruptedException {
        try { out.write(bytes); out.write('\n'); out.flush(); }
        catch (IOException e) {
            throw new ProcessExited(exitReason(), e);
        }
    }

    JsonObject call(String method, Map<String, ?> params, Duration timeout, BooleanSupplier cancelled) throws IOException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var request = send(method, params, timeout, System::nanoTime);
        try { return request.await(deadline, cancelled); }
        catch (EmbeddingProvider.QueryNotReady e) {
            if (Thread.currentThread().isInterrupted()) { throw new EmbeddingProvider.Stopped("Embedding stopped", e); }
            throw new RequestTimeout();
        } finally { if (!request.reply.isDone()) { close(); } }
    }

    private String exitReason() throws InterruptedException {
        String reason = "Sidecar exited without response";
        // The streams close before the process has ended: on a loaded machine the exit code comes noticeably later.
        if (process.waitFor(2, TimeUnit.SECONDS)) {
            int code = process.exitValue();
            reason += " (exit " + String.format("0x%08X", code) + ")";
            if (code == 0xC0000135 || code == 0xC0000139) {
                return reason + "; install the Microsoft Visual C++ x64 2015-2022 redistributable";
            }
        }
        return reason + "; check model, VC++ runtime, AV, AppLocker/WDAC or glibc >= 2.28";
    }

    @Override public synchronized void close() {
        if (closed) { return; }
        closed = true;
        requests.shutdownNow();
        // Kill before closing the pipe: a writer may be blocked inside a native write.
        process.destroyForcibly();
        try { job.close(); } catch (Exception e) { /* Process already terminated. */ }
        closeStreams();
    }

    private void closeStreams() {
        for (var stream : List.<java.io.Closeable>of(process.getOutputStream(), process.getInputStream(), process.getErrorStream())) {
            try { stream.close(); } catch (IOException e) { /* Process already terminated. */ }
        }
    }

    synchronized void idleClose() {
        try {
            process.getOutputStream().close();
            process.waitFor(500, TimeUnit.MILLISECONDS);
        } catch (IOException e) { /* Force termination below. */ }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        finally { close(); }
    }
}
