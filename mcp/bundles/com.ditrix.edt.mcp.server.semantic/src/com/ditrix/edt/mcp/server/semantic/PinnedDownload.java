// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;

final class PinnedDownload {
    private static final String DOWNLOAD_STOPPED = " download stopped";
    private static final String DOWNLOADING = "downloading ";

    private final String mirror, title, label, hint;
    private final HttpClient http;
    PinnedDownload(String mirror, HttpClient http, String title, String hint) {
        this.mirror = mirror.replaceAll("(?<!/)/+$", ""); this.http = http; // NOSONAR one mirror URL setting, bounded length
        this.title = title; this.label = title.toLowerCase(java.util.Locale.ROOT); this.hint = hint;
    }
    @FunctionalInterface interface Action { void run() throws IOException; }
    void locked(Path directory, BooleanSupplier cancelled, Consumer<String> progress, Action action) throws IOException {
        Files.createDirectories(directory);
        try (var channel = FileChannel.open(directory.resolve(".download.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lock = null;
            while (lock == null) {
                ModelStore.checkCancelled(cancelled);
                try { lock = channel.tryLock(); }
                catch (java.nio.channels.OverlappingFileLockException e) { /* Another workspace is downloading. */ }
                if (lock == null) {
                    progress.accept("downloading: waiting for " + label + " lock");
                    try { Thread.sleep(100); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(title + DOWNLOAD_STOPPED); }
                }
            }
            try {
                action.run();
            } finally { lock.release(); }
        }
    }

    void download(ModelStore.Asset asset, Path file, BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        Files.createDirectories(file.getParent());
        Path partial = file.resolveSibling(file.getFileName() + ".part");
        long offset = Files.exists(partial) ? Files.size(partial) : 0;
        if (offset > asset.size()) { Files.delete(partial); offset = 0; }
        long start = System.nanoTime();
        if (offset < asset.size()) {
            var request = HttpRequest.newBuilder(URI.create(mirror + "/" + asset.name().replace('/', '-')))
                .timeout(Duration.ofMinutes(30));
            if (offset > 0) { request.header("Range", "bytes=" + offset + "-"); }
            progress.accept(DOWNLOADING + asset.name() + ": " + offset + "/" + asset.size() + " bytes");
            var future = http.sendAsync(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            HttpResponse<InputStream> response = null;
            try {
                while (response == null) {
                    ModelStore.checkCancelled(cancelled);
                    response = pollResponse(future);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); throw new IOException(title + DOWNLOAD_STOPPED);
            } catch (java.util.concurrent.ExecutionException e) {
                for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                    if (cause instanceof ProviderFactory.ProxyConfigurationException proxy) { throw new IOException(proxy.getMessage()); }
                }
                throw new IOException(title + " download failed; check Eclipse proxy, JVM truststore or " + hint, e);
            } finally { if (!future.isDone()) { future.cancel(true); } }
            boolean restart = false;
            try (var in = response.body()) {
                if (response.statusCode() == 404) {
                    throw new IOException(title + " release or asset missing at " + mirror + "/" + asset.name().replace('/', '-')
                        + " (HTTP 404); set " + hint);
                }
                if (response.statusCode() == 200) { offset = 0; }
                else if (response.statusCode() == 206 && !response.headers().firstValue("Content-Range")
                    .orElse("").equals("bytes " + offset + "-" + (asset.size() - 1) + "/" + asset.size()) && offset > 0) {
                    Files.deleteIfExists(partial);
                    progress.accept("Unexpected Content-Range; restarting " + label + " download from 0");
                    restart = true;
                } else if (response.statusCode() != 206 || !response.headers().firstValue("Content-Range")
                    .orElse("").equals("bytes " + offset + "-" + (asset.size() - 1) + "/" + asset.size())) {
                    throw new IOException(title + " download HTTP " + response.statusCode() + "; check mirror and range support");
                }
                if (!restart) { transfer(in, partial, asset, offset, start, cancelled, progress); }
            }
            // The restart runs after the abandoned response body is closed.
            if (restart) {
                download(asset, file, cancelled, progress);
                return;
            }
        }
        if (Files.size(partial) != asset.size()) { throw new IOException("Incomplete " + label + " download; retry to resume"); }
        if (!ModelStore.sha256(partial).equals(asset.sha256())) {
            Files.delete(partial); throw new IOException(title + " SHA-256 mismatch; check mirror");
        }
        try (var channel = FileChannel.open(partial, StandardOpenOption.WRITE)) { channel.force(true); }
        Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Waits up to 100 ms for the response; null while it has not arrived. */
    private static HttpResponse<InputStream> pollResponse(Future<HttpResponse<InputStream>> future)
        throws InterruptedException, ExecutionException {
        try { return future.get(100, java.util.concurrent.TimeUnit.MILLISECONDS); }
        catch (java.util.concurrent.TimeoutException e) { return null; /* Check cancellation. */ }
    }

    /** Waits up to 100 ms for the transfer task; true once it has finished. */
    private static boolean transferFinished(Future<?> transfer) throws InterruptedException, ExecutionException {
        try { transfer.get(100, TimeUnit.MILLISECONDS); return true; }
        catch (TimeoutException e) { return false; /* Check stop, timeout and pending progress. */ }
    }

    private void transfer(InputStream in, Path partial, ModelStore.Asset asset, long offset, long start,
        BooleanSupplier cancelled, Consumer<String> progress) throws IOException {
        var executor = Executors.newSingleThreadExecutor(r -> SidecarProcess.daemon(r, "EDT " + label + " download"));
        var transferred = new AtomicLong(offset);
        var transfer = executor.submit(() -> {
            long done = offset;
            try (var out = Files.newOutputStream(partial, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                offset == 0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1;) {
                    ModelStore.checkCancelled(cancelled);
                    done += n;
                    if (done > asset.size()) { throw new IOException(title + " download exceeds pinned size"); }
                    out.write(buffer, 0, n);
                    transferred.set(done);
                }
            }
            return null;
        });
        try {
            long lastUpdate = 0;
            long published = offset;
            long observed = offset;
            long lastActivity = System.nanoTime();
            boolean stalled = false;
            while (true) {
                ModelStore.checkCancelled(cancelled);
                if (System.nanoTime() - start > Duration.ofMinutes(30).toNanos()) {
                    throw new IOException(title + " download timed out; retry to resume");
                }
                boolean finished = transferFinished(transfer);
                long now = System.nanoTime();
                long done = transferred.get();
                if (done != observed) {
                    observed = done;
                    lastActivity = now;
                }
                // Publish pending bytes even when the next read is blocked.
                // The waiter is the only publisher; preserve the first and
                // final byte counts as well as the one-second throttle.
                if (done != published && (lastUpdate == 0 || stalled || finished || done == asset.size()
                    || now - lastUpdate >= TimeUnit.SECONDS.toNanos(1))) {
                    lastUpdate = now;
                    published = done;
                    stalled = false;
                    long rate = (long)((done - offset) / Math.max(0.001, (now - start) / 1e9));
                    progress.accept(DOWNLOADING + asset.name() + ": " + done + "/" + asset.size() + " bytes; "
                        + rate + " bytes/s; ETA " + ((asset.size() - done) / Math.max(1, rate)) + " s");
                } else if (!finished && now - lastActivity >= TimeUnit.SECONDS.toNanos(5)
                    && (lastUpdate == 0 || now - lastUpdate >= TimeUnit.SECONDS.toNanos(5))) {
                    lastUpdate = now;
                    stalled = true;
                    progress.accept(DOWNLOADING + asset.name() + ": " + done + "/" + asset.size() + " bytes; stalled "
                        + TimeUnit.NANOSECONDS.toSeconds(now - lastActivity) + " s");
                }
                if (finished) { return; }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IOException(title + DOWNLOAD_STOPPED);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException failure) { throw new IOException(title + " download failed: " + failure.getMessage(), failure); }
            throw new IOException(title + " download failed", e);
        } finally {
            if (!transfer.isDone()) {
                transfer.cancel(true);
                in.close();
            }
            executor.shutdownNow();
            try { executor.awaitTermination(2, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

}
