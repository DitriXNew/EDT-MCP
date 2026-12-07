// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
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

    private static Process launch(List<String> command) throws IOException {
        var args = new ArrayList<>(command);
        args.add("--parent-pid"); args.add(Long.toString(ProcessHandle.current().pid()));
        return new ProcessBuilder(args).directory(new java.io.File(command.get(0)).getAbsoluteFile().getParentFile()).start();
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
            daemon(() -> {
                try (var in = new BufferedInputStream(process.getInputStream())) {
                    while (true) {
                        String line = line(in);
                        if (line == null || !replies.offer(line)) { break; }
                    }
                } catch (IOException e) { /* The waiting caller observes EOF. */ }
                finally { replies.offer(EOF); }
            }, "EDT sidecar stdout").start();
            daemon(() -> {
                try (var in = process.getErrorStream()) {
                    byte[] buffer = new byte[2048];
                    long last = 0;
                    boolean first = true;
                    for (int n; (n = in.read(buffer)) != -1;) {
                        long now = System.nanoTime();
                        if (first || now - last > TimeUnit.SECONDS.toNanos(5)) {
                            first = false;
                            try { log.accept(new String(buffer, 0, n, StandardCharsets.UTF_8)); }
                            catch (RuntimeException e) { /* Continue draining during host teardown. */ }
                            last = now;
                        }
                    }
                } catch (IOException e) { /* Process ended. */ }
            }, "EDT sidecar stderr").start();
        } catch (Throwable e) {
            if (requestExecutor != null) { requestExecutor.shutdownNow(); }
            process.destroyForcibly();
            try { job.close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
            closeStreams();
            throw e;
        }
    }

    static Thread daemon(Runnable run, String name) {
        Thread thread = new Thread(run, name); thread.setDaemon(true); return thread;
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

    JsonObject call(String method, Map<String, ?> params, Duration timeout, BooleanSupplier cancelled) throws IOException {
        return call(method, params, timeout, cancelled, false);
    }

    static final class RequestTimeout extends IOException {
        RequestTimeout() { super("Sidecar request timed out"); }
    }

    JsonObject call(String method, Map<String, ?> params, Duration timeout, BooleanSupplier cancelled,
        boolean drainInterrupted) throws IOException {
        if (drainInterrupted && Thread.currentThread().isInterrupted()) {
            throw new EmbeddingProvider.QueryNotReady("Embedding stopped");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        var future = requests.submit(() -> {
            long requestId = ++id;
            byte[] bytes = SidecarProtocol.request(requestId, method, params);
            if (bytes.length > SidecarProtocol.MAX_LINE) { throw new IOException("Sidecar request too large"); }
            var out = process.getOutputStream();
            try { out.write(bytes); out.write('\n'); out.flush(); }
            catch (IOException e) {
                if (!process.isAlive()) { throw new IOException(exitReason(), e); }
                throw e;
            }
            Object response = replies.take();
            if (response == EOF) { throw new IOException(exitReason()); }
            return SidecarProtocol.response((String)response, requestId);
        });
        try {
            while (true) {
                ModelStore.checkCancelled(cancelled);
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) { throw new RequestTimeout(); }
                try { return future.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS); }
                catch (TimeoutException e) { /* Check stop signal. */ }
            }
        } catch (InterruptedException e) {
            if (drainInterrupted) {
                try { drain(future, deadline, cancelled); }
                finally { Thread.currentThread().interrupt(); }
                throw new EmbeddingProvider.QueryNotReady("Embedding stopped");
            }
            Thread.currentThread().interrupt(); throw new IOException("Embedding stopped");
        } catch (IOException e) {
            // checkCancelled can see the interrupt before Future.get does.
            if (drainInterrupted && Thread.currentThread().isInterrupted() && !(e instanceof RequestTimeout)) {
                Thread.interrupted();
                try { drain(future, deadline, cancelled); }
                finally { Thread.currentThread().interrupt(); }
                throw new EmbeddingProvider.QueryNotReady("Embedding stopped");
            }
            throw e;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) { throw io; }
            throw new IOException("Sidecar request failed", e.getCause());
        } finally {
            if (!future.isDone()) { future.cancel(true); close(); }
        }
    }

    // Keep the slot leased until the outstanding reply is validated by request id.
    // If draining cannot complete within the original deadline, close in call's finally.
    private void drain(Future<JsonObject> future, long deadline, BooleanSupplier cancelled) {
        while (!cancelled.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 && !future.isDone()) { return; }
            remaining = Math.max(0, remaining);
            try {
                future.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS);
                return;
            } catch (InterruptedException | TimeoutException e) { /* Preserve the lease and remaining deadline. */ }
            catch (ExecutionException e) { close(); return; }
        }
    }

    private String exitReason() throws InterruptedException {
        String reason = "Sidecar exited without response";
        if (process.waitFor(100, TimeUnit.MILLISECONDS)) {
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
