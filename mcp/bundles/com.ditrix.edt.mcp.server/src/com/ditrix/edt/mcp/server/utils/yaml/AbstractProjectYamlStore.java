/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.yaml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.Constructor;
import org.yaml.snakeyaml.error.YAMLException;

import com.ditrix.edt.mcp.server.host.Log;

/** Project-scoped YAML persistence with detached reads and serialized mutations. */
public abstract class AbstractProjectYamlStore<S> {
    private final Class<S> storageType;
    private final IPath path;
    private final Map<IProject, Entry<S>> projects = new ConcurrentHashMap<>();

    protected AbstractProjectYamlStore(Class<S> storageType, IPath path) {
        this.storageType = storageType;
        this.path = path;
    }

    protected abstract S emptyStorage();
    protected abstract S copy(S storage);
    public abstract String dump(S storage);

    protected boolean omitEmpty(S storage) { // NOSONAR overridable hook: subclasses inspect storage
        return false;
    }

    /** The writers emit plain mappings; no Java class tags are part of the format. */
    public final S readYaml(Reader reader) {
        LoaderOptions options = new LoaderOptions();
        options.setTagInspector(tag -> false);
        Constructor constructor = new Constructor(storageType, options);
        S storage = new Yaml(constructor).load(reader);
        return storage != null ? storage : emptyStorage();
    }

    public final S snapshot(IProject project) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            S current = cached(project, entry);
            return current != null ? copy(current) : emptyStorage();
        } finally {
            entry.lock.unlock();
        }
    }

    /**
     * The callback and disk write share the project lock; results never alias the cache. A change that
     * could not be saved - or made over a file that could not be read or parsed, or that another writer
     * holds - is not published and answers {@code false} (a Boolean result) or {@code null}. The file
     * itself stays locked from the read the change applies to until the write, so the change applies to
     * what is on disk, also when another process changed it. {@code operation} may run more than once on
     * fresh copies (when another writer creates the file meanwhile), so it must change only the storage it
     * is given; side effects such as change events belong after {@code update} returns.
     */
    public final <R> R update(IProject project, Function<S, R> operation, Predicate<R> changed) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            IFile file = project.getFile(path);
            java.nio.file.Path location = localPath(file);
            return location != null
                ? updateOnDisk(project, file, location, entry, operation, changed)
                : updateInWorkspace(project, entry, operation, changed);
        } finally {
            entry.lock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    static <R> R refused(R result) {
        return result instanceof Boolean ? (R) Boolean.FALSE : null;
    }

    /**
     * Lock-free: resource listeners call this while the workspace holds a scheduling rule, and a writer
     * holding the project lock may be waiting for that rule in {@code refreshLocal}.
     */
    public final void invalidate(IProject project) {
        entry(project).stale.set(true);
    }

    public final void clear() {
        projects.keySet().forEach(this::invalidate);
    }

    /**
     * A detached storage and, from the same read, whether the file could not be parsed or could not be read
     * at all (both answer an empty storage).
     */
    public record Current<S>(S storage, boolean unparseable, boolean unreadable) {
    }

    /**
     * Like {@link #snapshot}, but first re-reads a file that changed on disk without a workspace delta,
     * and answers the parse status of the same read under the same lock. For callers that read rarely
     * and must see the file as it is now, such as the MCP read tools.
     */
    public final Current<S> currentRead(IProject project) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            if (entry.storage != null && changedOnDisk(project, entry)) {
                entry.storage = null;
            }
            S current = cached(project, entry);
            return new Current<>(current != null ? copy(current) : emptyStorage(), entry.unparseable,
                current == null);
        } finally {
            entry.lock.unlock();
        }
    }

    public final S load(IProject project) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            S loaded = loadUnlocked(project, null);
            return loaded != null ? loaded : emptyStorage();
        } finally {
            entry.lock.unlock();
        }
    }

    public final boolean save(IProject project, S storage) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            S detached = copy(storage);
            IFile file = project.getFile(path);
            java.nio.file.Path location = localPath(file);
            boolean saved;
            if (location == null) {
                saved = saveInWorkspace(project, file, detached, entry);
            } else {
                boolean write = !omitEmpty(detached);
                try {
                    if (write) {
                        createFolder(project);
                    }
                    try (Held held = Held.open(location, write)) {
                        saved = held != Held.BUSY && writeHeld(held, location, detached, entry);
                    }
                } catch (IOException | CoreException e) {
                    Log.error("Failed to save associations for project " + project.getName(), e);
                    saved = false;
                }
                refresh(file);
            }
            entry.storage = saved ? detached : null;
            return saved;
        } finally {
            entry.lock.unlock();
        }
    }

    public final boolean exists(IProject project) {
        return project.getFile(path).exists();
    }

    public final boolean delete(IProject project) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            IFile file = project.getFile(path);
            java.nio.file.Path location = localPath(file);
            boolean deleted;
            if (location == null) {
                deleted = deleteInWorkspace(file);
            } else {
                try (Held held = Held.open(location, false)) {
                    deleted = held != Held.BUSY && deleteHeld(held, location);
                } catch (IOException e) {
                    Log.error("Failed to delete association file " + location, e);
                    deleted = false;
                }
                refresh(file);
            }
            if (deleted) {
                entry.storage = emptyStorage();
                entry.unparseable = false;
                entry.loadedBytes = null;
            }
            return deleted;
        } finally {
            entry.lock.unlock();
        }
    }

    private Entry<S> entry(IProject project) {
        return projects.computeIfAbsent(project, key -> new Entry<>());
    }

    /** {@code null} when the file could not be read; nothing is cached then, so the next call retries. */
    private S cached(IProject project, Entry<S> entry) {
        if (entry.stale.getAndSet(false)) {
            entry.storage = null;
        }
        if (entry.storage == null) {
            entry.storage = loadUnlocked(project, entry);
        }
        return entry.storage;
    }

    /**
     * The edit of a local file. The file is opened and locked before it is read, and everything up to the
     * write goes through that one handle: Windows applies the lock to this process's other handles too. A
     * file that does not exist yet has nothing to lock, so the edit is computed first and the file created
     * only to save it; when another writer created it meanwhile, it is not empty under the lock and the
     * edit is applied again, to that content.
     */
    private <R> R updateOnDisk(IProject project, IFile file, java.nio.file.Path location, Entry<S> entry,
            Function<S, R> operation, Predicate<R> changed) {
        Held held = null;
        boolean written = false;
        try {
            held = Held.open(location, false);
            if (held == Held.BUSY) {
                return refuseChange(operation.apply(copyOrEmpty(cached(project, entry))), changed);
            }
            adopt(entry, file, held != null ? held.read() : null);
            if (entry.unparseable) {
                return refuseChange(operation.apply(emptyStorage()), changed);
            }
            S working = copy(entry.storage);
            R result = operation.apply(working);
            if (!changed.test(result)) {
                entry.storage = copy(working);
                return result;
            }
            if (held == null && !omitEmpty(working)) {
                createFolder(project);
                held = Held.open(location, true);
                if (held == Held.BUSY) {
                    return refused(result);
                }
                byte[] created = held.read();
                Reapplied<S, R> again = reapplyToCreated(entry, file, created, working, result, operation, changed);
                if (again.done()) {
                    return again.result();
                }
                working = again.working();
                result = again.result();
            }
            written = writeHeld(held, location, working, entry);
            if (!written) {
                entry.storage = null;
                return refused(result);
            }
            entry.storage = copy(working);
            return result;
        } catch (IOException | CoreException e) {
            Log.error("Failed to save associations for project " + project.getName(), e);
            entry.storage = null;
            return refuseChange(operation.apply(emptyStorage()), changed);
        } finally {
            if (held != null) {
                held.close();
            }
            if (written) {
                refresh(file);
            }
        }
    }

    /** A copy of {@code storage}, or an empty storage for {@code null}. */
    private S copyOrEmpty(S storage) {
        return storage != null ? copy(storage) : emptyStorage();
    }

    /**
     * The edit and its result after a file was created to save it: when another writer created it meanwhile
     * ({@code created} is not empty), the edit applied again to that content. {@code done}: the update ends
     * with {@code result} and writes nothing.
     */
    private record Reapplied<T, U>(T working, U result, boolean done) {
    }

    private <R> Reapplied<S, R> reapplyToCreated(Entry<S> entry, IFile file, byte[] created, S working, R result,
            Function<S, R> operation, Predicate<R> changed) {
        if (created.length == 0) {
            return new Reapplied<>(working, result, false);
        }
        adopt(entry, file, created);
        if (entry.unparseable) {
            return new Reapplied<>(working, refused(result), true);
        }
        S again = copy(entry.storage);
        R againResult = operation.apply(again);
        if (!changed.test(againResult)) {
            entry.storage = copy(again);
            return new Reapplied<>(again, againResult, true);
        }
        return new Reapplied<>(again, againResult, false);
    }

    /** A file without a local location (another file system): written through the workspace only. */
    private <R> R updateInWorkspace(IProject project, Entry<S> entry, Function<S, R> operation,
            Predicate<R> changed) {
        S current = cached(project, entry);
        if (current == null || entry.unparseable) {
            return refuseChange(operation.apply(emptyStorage()), changed);
        }
        S working = copy(current);
        R result = operation.apply(working);
        if (changed.test(result) && !saveInWorkspace(project, project.getFile(path), working, entry)) {
            entry.storage = null;
            return refused(result);
        }
        entry.storage = copy(working);
        return result;
    }

    private static <R> R refuseChange(R result, Predicate<R> changed) {
        return changed.test(result) ? refused(result) : result;
    }

    /** Takes {@code bytes} (read under the file's lock; {@code null}: no file) unless the cache holds them. */
    private void adopt(Entry<S> entry, IFile file, byte[] bytes) {
        boolean stale = entry.stale.getAndSet(false);
        if (stale || entry.storage == null || !Arrays.equals(bytes, entry.loadedBytes)) {
            entry.storage = parse(entry, file, bytes);
        }
    }

    /**
     * Whether the file on disk differs from the bytes the cache was read from or last wrote. A change made
     * outside Eclipse without a workspace refresh (a command-line git pull) sends no resource delta, so
     * {@link #invalidate} alone cannot catch it. Without a local location there is nothing to compare.
     */
    private boolean changedOnDisk(IProject project, Entry<S> entry) {
        java.nio.file.Path location = localPath(project.getFile(path));
        if (location == null) {
            return false;
        }
        try {
            byte[] onDisk = Files.exists(location) ? Files.readAllBytes(location) : null;
            return !Arrays.equals(onDisk, entry.loadedBytes);
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * An unreadable file answers {@code null}, so a mutation cannot overwrite it with an empty store;
     * unparseable content (including refused global tags) reads as empty and marks {@code entry}
     * unparseable, which refuses mutations the same way. The bytes are read from disk even when the
     * workspace tree is out of sync, without a refresh or a scheduling rule.
     */
    private S loadUnlocked(IProject project, Entry<S> entry) {
        IFile file = project.getFile(path);
        boolean inTree = file.exists();
        if (!inTree && !existsOnDisk(file)) {
            return parse(entry, file, null);
        }
        // Read fully before parsing: SnakeYAML wraps a read failure into YAMLException, which would
        // make an unreadable file look like an empty one.
        byte[] bytes;
        try {
            bytes = inTree ? readContents(file) : Files.readAllBytes(localPath(file));
        } catch (CoreException | IOException e) {
            Log.error("Failed to read associations from " + file.getFullPath(), e);
            if (entry != null) {
                entry.unparseable = false;
                entry.loadedBytes = null;
            }
            return null;
        }
        return parse(entry, file, bytes);
    }

    private S parse(Entry<S> entry, IFile file, byte[] bytes) {
        if (entry != null) {
            entry.unparseable = false;
            entry.loadedBytes = bytes;
        }
        if (bytes == null) {
            return emptyStorage();
        }
        try {
            return readYaml(new java.io.StringReader(new String(bytes, StandardCharsets.UTF_8)));
        } catch (YAMLException e) {
            // A user's file in a state we cannot read (an unresolved merge conflict), not a server
            // fault: the read tools report it and every edit is refused, so a warning is enough.
            Log.warning("Failed to parse associations from " + file.getFullPath()
                + "; edits are refused until the file is fixed", e);
            if (entry != null) {
                entry.unparseable = true;
            }
            return emptyStorage();
        }
    }

    private static byte[] readContents(IFile file) throws CoreException, IOException {
        try (var input = file.getContents(true)) {
            return input.readAllBytes();
        }
    }

    private static java.nio.file.Path localPath(IFile file) {
        IPath location = file.getLocation();
        return location != null ? location.toFile().toPath() : null;
    }

    /** A file that arrived on disk without a workspace refresh is still the project's file. */
    private static boolean existsOnDisk(IFile file) {
        java.nio.file.Path location = localPath(file);
        return location != null && Files.isRegularFile(location);
    }

    private void createFolder(IProject project) throws CoreException {
        IFolder folder = project.getFolder(path.removeLastSegments(1));
        if (!folder.exists()) {
            folder.create(true, true, null);
        }
    }

    /**
     * Writes {@code storage} in place through the locked handle, so a symbolic link keeps pointing at the
     * file it names and the file keeps its permissions; an empty storage the subclass omits deletes the
     * file instead. {@code held} is {@code null} only when there is no file and nothing to write.
     */
    private boolean writeHeld(Held held, java.nio.file.Path location, S storage, Entry<S> entry)
            throws IOException {
        if (omitEmpty(storage)) {
            boolean deleted = deleteHeld(held, location);
            if (deleted) {
                entry.loadedBytes = null;
                entry.unparseable = false;
            }
            return deleted;
        }
        byte[] content = dump(storage).getBytes(StandardCharsets.UTF_8);
        held.write(content);
        if (!held.stillAt()) {
            Log.warning("Association file was replaced while it was being written: " + location);
            return false;
        }
        entry.loadedBytes = content;
        entry.unparseable = false;
        return true;
    }

    /**
     * Deletes the file only while it still holds the bytes the edit read. Windows does not delete a file a
     * {@link RandomAccessFile} has open, so that handle is closed and the file locked again through a channel,
     * which allows the delete; a writer that changed the file in between makes the bytes differ, and the
     * delete is refused rather than discarding its edit.
     */
    private static boolean deleteHeld(Held held, java.nio.file.Path location) {
        if (held == null) {
            return true;
        }
        try {
            byte[] expected = held.read();
            held.close();
            return deleteIfUnchanged(location, expected);
        } catch (IOException e) {
            Log.error("Failed to delete empty association file " + location, e);
            return false;
        }
    }

    private static boolean deleteIfUnchanged(java.nio.file.Path location, byte[] expected) throws IOException {
        try (FileChannel channel = FileChannel.open(location, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            return deleteIfUnchanged(channel, location, expected);
        } catch (NoSuchFileException e) {
            return true;
        }
    }

    /** Deletes {@code location}, open as {@code channel}, if the lock is free and the bytes are {@code expected}. */
    static boolean deleteIfUnchanged(FileChannel channel, java.nio.file.Path location, byte[] expected)
            throws IOException {
        Lock lock = Lock.take(channel, location);
        if (lock.busy()) {
            return false;
        }
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(channel.size(), Integer.MAX_VALUE - 8L));
        while (buffer.hasRemaining() && channel.read(buffer, buffer.position()) >= 0) {
            // read to the end
        }
        if (channel.size() != buffer.position()
                || !Arrays.equals(expected, Arrays.copyOf(buffer.array(), buffer.position()))) {
            Log.warning("Association file changed before it could be deleted: " + location);
            return false;
        }
        Files.delete(location);
        return true;
    }

    /**
     * The file's own lock on {@code channel}: {@code held} is the lock, {@code busy} means another writer holds
     * it, and neither means the file system cannot lock and the edit goes on without a lock, as before.
     */
    record Lock(FileLock held, boolean busy) {
        static Lock take(FileChannel channel, java.nio.file.Path location) throws IOException {
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return new Lock(lock, false);
                }
            } catch (OverlappingFileLockException e) {
                // Held by another writer in this JVM: the same answer as another process holding it.
            } catch (ClosedChannelException e) {
                // The calling thread was interrupted: no edit starts.
                throw e;
            } catch (IOException e) {
                Log.warning("Association file cannot be locked here, writing without a lock: " + location
                    + ": " + e.getMessage());
                return new Lock(null, false);
            }
            Log.warning("Could not acquire association file lock: " + location);
            return new Lock(null, true);
        }
    }

    /** Reads what a path names now; the file key, or {@code null} where the platform has none. */
    interface FileKeys {
        Object of(java.nio.file.Path location) throws IOException;
    }

    /** The workspace learns about a file written or deleted on disk; a failure leaves it out of sync only. */
    private static void refresh(IFile file) {
        try {
            file.refreshLocal(1, null);
        } catch (CoreException e) {
            Log.warning("Could not refresh association file " + file.getFullPath() + ": " + e.getMessage());
        }
    }

    private boolean saveInWorkspace(IProject project, IFile file, S storage, Entry<S> entry) {
        if (omitEmpty(storage)) {
            boolean deleted = deleteInWorkspace(file);
            if (deleted) {
                entry.loadedBytes = null;
                entry.unparseable = false;
            }
            return deleted;
        }
        byte[] content = dump(storage).getBytes(StandardCharsets.UTF_8);
        try {
            createFolder(project);
            if (file.exists()) {
                file.setContents(new ByteArrayInputStream(content), true, true, null);
            } else {
                file.create(new ByteArrayInputStream(content), true, null);
            }
        } catch (CoreException e) {
            Log.error("Failed to save association file", e);
            return false;
        }
        entry.loadedBytes = content;
        entry.unparseable = false;
        return true;
    }

    private static boolean deleteInWorkspace(IFile file) {
        try {
            if (file.exists()) {
                file.delete(true, null);
            }
            return true;
        } catch (CoreException e) {
            Log.error("Failed to delete empty association file", e);
            return false;
        }
    }

    /**
     * The project's file, open and locked for one edit. Every writer that goes through this store, in this
     * process or another, takes the file's own lock however it reaches the file; a lock another writer holds
     * is {@link #BUSY}. The bytes are read and written through {@link RandomAccessFile}, whose reads and
     * writes an interrupt does not abort; the channel serves only for the lock, because an interrupt closes
     * a channel in the middle of a write and leaves no handle to put the previous bytes back.
     * <h2>Declared limitations</h2>
     * <ul>
     * <li><b>A write cut off by a crash can leave a partial file</b>, as the in-place write always could. A
     * write that fails with an exception puts the previous bytes back; a first save that fails leaves the
     * file it created empty, which reads as no entries. Nothing is deleted by path on a failure. A temporary
     * file moved over the target is not used: the move replaces a symbolic link, drops the file's mode and
     * group, and needs a second lock that every writer would have to find, which the file's own lock already
     * is.</li>
     * <li><b>The lock binds this store's writers only.</b> On POSIX it is advisory: git or an editor does
     * not take it, which is why the bytes are compared under the lock. A file system that cannot lock at all
     * is written without a lock, as before.</li>
     * <li><b>A busy file refuses the edit rather than waiting for it</b>; the caller sees {@code false} or
     * {@code null}, as for a lock this store could not take before.</li>
     * <li><b>A rename over the file is caught only where the file system has file keys</b> (not on
     * Windows); elsewhere a write into the replaced file is reported as saved.</li>
     * </ul>
     */
    static final class Held implements AutoCloseable {
        static final Held BUSY = new Held(null, null, null, null, null);
        private final RandomAccessFile file;
        /** {@code null} on a file system that cannot lock. */
        private final FileLock lock;
        private final java.nio.file.Path location;
        /** What the path named when the lock was taken; {@code null} where the platform has no file key. */
        private final Object key;

        private final FileKeys keys;

        private Held(RandomAccessFile file, FileLock lock, java.nio.file.Path location, Object key,
                FileKeys keys) {
            this.file = file;
            this.lock = lock;
            this.location = location;
            this.key = key;
            this.keys = keys;
        }

        /** {@code null} when the file does not exist and {@code create} is false. */
        static Held open(java.nio.file.Path location, boolean create) throws IOException {
            return open(location, create, Held::fileKey);
        }

        static Held open(java.nio.file.Path location, boolean create, FileKeys keys) throws IOException {
            boolean created = false;
            if (create) {
                Files.createDirectories(location.getParent());
                created = Files.notExists(location);
            } else if (!Files.exists(location)) {
                return null;
            }
            Object before = created ? null : keys.of(location);
            RandomAccessFile file = new RandomAccessFile(location.toFile(), "rw"); //$NON-NLS-1$
            Held held = null;
            try {
                Lock lock = Lock.take(file.getChannel(), location);
                if (lock.busy()) {
                    held = BUSY;
                    return held;
                }
                Object key = keys.of(location);
                if (before != null && !before.equals(key)) {
                    // Replaced between the check and the open: the handle may name a file the path no longer does.
                    Log.warning("Association file was replaced while it was being opened: " + location);
                    held = BUSY;
                    return held;
                }
                held = new Held(file, lock.held(), location, key, keys);
                return held;
            } finally {
                if (held == null || held == BUSY) {
                    // Closing the file releases a lock taken on its channel.
                    file.close();
                }
            }
        }

        byte[] read() throws IOException {
            long size = file.length();
            if (size > Integer.MAX_VALUE - 8) {
                throw new IOException("Association file is too large: " + size + " bytes");
            }
            byte[] bytes = new byte[(int) size];
            file.seek(0);
            file.readFully(bytes);
            return bytes;
        }

        /**
         * Rewrites the file in place, as before this store re-read it under the lock. A write that fails half
         * way puts the previous bytes back through the same handle - none for a file this edit created, which
         * stays empty. The path is never deleted here: it may be a link, or name another file by now.
         */
        void write(byte[] content) throws IOException {
            write(content, Held::replace);
        }

        /** {@link #write(byte[])} with the step that writes {@code content}; the restore is always the real one. */
        void write(byte[] content, Replace step) throws IOException {
            byte[] previous = read();
            try {
                step.apply(file, content);
            } catch (IOException e) {
                try {
                    replace(file, previous);
                } catch (IOException restore) {
                    e.addSuppressed(restore);
                }
                throw e;
            }
        }

        /** Writes {@code content} as the whole file through {@code file}. */
        interface Replace {
            void apply(RandomAccessFile file, byte[] content) throws IOException;
        }

        private static void replace(RandomAccessFile file, byte[] content) throws IOException {
            file.setLength(0);
            file.seek(0);
            file.write(content);
            file.getFD().sync();
        }

        /**
         * Whether the path still names the file this handle wrote. A rename over it (a checkout, an editor's
         * safe save) leaves the write in a file nothing names any more; that is not a saved edit. Without a
         * file key (Windows) there is nothing to compare.
         */
        boolean stillAt() {
            if (key == null) {
                return true;
            }
            try {
                return key.equals(keys.of(location));
            } catch (IOException e) {
                return false;
            }
        }

        static Object fileKey(java.nio.file.Path location) throws IOException {
            return Files.readAttributes(location, java.nio.file.attribute.BasicFileAttributes.class).fileKey();
        }

        @Override
        public void close() {
            if (file == null) {
                return;
            }
            try {
                if (lock != null && lock.isValid()) {
                    lock.release();
                }
            } catch (ClosedChannelException e) {
                // Closed by an interrupt, which released the lock with it.
            } catch (IOException e) {
                Log.warning("Could not release association file lock: " + e.getMessage());
            }
            try {
                file.close();
            } catch (IOException e) {
                Log.warning("Could not close association file: " + e.getMessage());
            }
        }
    }

    private static final class Entry<S> {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicBoolean stale = new AtomicBoolean();
        private S storage;
        /** The file's bytes as last read or written; {@code null} when there was no file. */
        private byte[] loadedBytes;
        private boolean unparseable;
    }
}
