/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.yaml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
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
import com.ditrix.edt.mcp.server.utils.compare.MergeRulesPaths;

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
     * could not be saved - or made over a file that could not be read or parsed - is not published and
     * answers {@code false} (a Boolean result) or {@code null}. A file that changed on disk since it was
     * read is read again first, so the change applies to what is on disk.
     */
    public final <R> R update(IProject project, Function<S, R> operation, Predicate<R> changed) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try (WriterLock writer = WriterLock.acquire(project.getFile(path))) {
            if (!writer.held()) {
                S current = cached(project, entry);
                R result = operation.apply(current != null ? copy(current) : emptyStorage());
                return changed.test(result) ? refused(result) : result;
            }
            if (entry.storage != null && changedOnDisk(project, entry)) {
                entry.storage = null;
            }
            S current = cached(project, entry);
            if (current == null || entry.unparseable) {
                R result = operation.apply(emptyStorage());
                return changed.test(result) ? refused(result) : result;
            }
            S working = copy(current);
            R result = operation.apply(working);
            if (changed.test(result) && !saveUnlocked(project, working, entry)) {
                entry.storage = null;
                return refused(result);
            }
            entry.storage = copy(working);
            return result;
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

    /** A detached storage and whether the file it came from could not be parsed, taken together. */
    public record Current<S>(S storage, boolean unparseable) {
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
            return new Current<>(current != null ? copy(current) : emptyStorage(), entry.unparseable);
        } finally {
            entry.lock.unlock();
        }
    }

    /** Whether the file exists but could not be parsed: reads answer empty and writes are refused. */
    public final boolean unparseable(IProject project) {
        Entry<S> entry = entry(project);
        entry.lock.lock();
        try {
            cached(project, entry);
            return entry.unparseable;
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
        try (WriterLock writer = WriterLock.acquire(project.getFile(path))) {
            if (!writer.held()) {
                return false;
            }
            S detached = copy(storage);
            boolean saved = saveUnlocked(project, detached, entry);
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
        try (WriterLock writer = WriterLock.acquire(project.getFile(path))) {
            if (!writer.held()) {
                return false;
            }
            boolean deleted = deleteFile(project.getFile(path));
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
     * Whether the file on disk differs from the bytes the cache was read from or last wrote. A change made
     * outside Eclipse without a workspace refresh (a command-line git pull) sends no resource delta, so
     * {@link #invalidate} alone cannot catch it. Without a local location there is nothing to compare.
     */
    private boolean changedOnDisk(IProject project, Entry<S> entry) {
        IFile file = project.getFile(path);
        IPath location = file.getLocation();
        if (location == null) {
            return false;
        }
        java.nio.file.Path filePath = location.toFile().toPath();
        try {
            byte[] onDisk = Files.exists(filePath) ? Files.readAllBytes(filePath) : null;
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
        if (entry != null) {
            entry.unparseable = false;
            entry.loadedBytes = null;
        }
        IFile file = project.getFile(path);
        boolean inTree = file.exists();
        if (!inTree && !existsOnDisk(file)) {
            return emptyStorage();
        }
        // Read fully before parsing: SnakeYAML wraps a read failure into YAMLException, which would
        // make an unreadable file look like an empty one.
        byte[] bytes;
        try {
            bytes = inTree ? readContents(file) : Files.readAllBytes(file.getLocation().toFile().toPath());
        } catch (CoreException | IOException e) {
            Log.error("Failed to read associations from " + file.getFullPath(), e);
            return null;
        }
        if (entry != null) {
            entry.loadedBytes = bytes;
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

    /** A file that arrived on disk without a workspace refresh is still the project's file. */
    private static boolean existsOnDisk(IFile file) {
        IPath location = file.getLocation();
        return location != null && Files.isRegularFile(location.toFile().toPath());
    }

    private boolean saveUnlocked(IProject project, S storage, Entry<S> entry) {
        IFile file = project.getFile(path);
        if (omitEmpty(storage)) {
            boolean deleted = deleteFile(file);
            if (deleted) {
                entry.loadedBytes = null;
                entry.unparseable = false;
            }
            return deleted;
        }
        try {
            IFolder folder = project.getFolder(path.removeLastSegments(1));
            if (!folder.exists()) {
                folder.create(true, true, null);
            }
            byte[] content = dump(storage).getBytes(StandardCharsets.UTF_8);
            boolean saved = saveWithLock(file, content);
            if (saved) {
                entry.loadedBytes = content;
                entry.unparseable = false;
            }
            return saved;
        } catch (CoreException e) {
            Log.error("Failed to save associations for project " + project.getName(), e);
            return false;
        }
    }

    private boolean saveWithLock(IFile file, byte[] content) {
        if (file.getLocation() == null) {
            return saveDirectly(file, content);
        }
        java.nio.file.Path filePath = file.getLocation().toFile().toPath();
        java.nio.file.Path temporary = null;
        try {
            // Through a symbolic link the move must replace the file at the end of the chain, not the link.
            filePath = MergeRulesPaths.followSymbolicLink(filePath);
            Files.createDirectories(filePath.getParent());
            // The target lock still refuses a writer that holds the file itself; the new content goes to a
            // sibling file, moved over the target once the lock's handle is closed, because Windows does not
            // replace a file this process still holds open. The WriterLock taken by the caller keeps other
            // writers out until the move is done.
            try (FileChannel channel = FileChannel.open(filePath,
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock lock = channel.tryLock()) {
                if (lock == null) {
                    Log.warning("Could not acquire association file lock: " + filePath);
                    return false;
                }
                temporary = writeTemporary(filePath, content);
            }
            moveOver(temporary, filePath);
            temporary = null;
            file.refreshLocal(1, null);
            return true;
        } catch (OverlappingFileLockException e) {
            Log.error("Association file is already locked: " + filePath, e);
            return false;
        } catch (IOException | CoreException e) {
            Log.error("Failed to save with file lock, trying direct save", e);
            return saveDirectly(file, content);
        } finally {
            deleteQuietly(temporary);
        }
    }

    /**
     * The new content in a sibling temporary file, flushed to disk: moving it over the target means an
     * interrupted save leaves the previous file, not a truncated one that would later parse as empty.
     */
    private static java.nio.file.Path writeTemporary(java.nio.file.Path target, byte[] content)
            throws IOException {
        java.nio.file.Path temporary = Files.createTempFile(target.getParent(), target.getFileName() + ".",
            ".tmp"); //$NON-NLS-1$
        try (FileChannel out = FileChannel.open(temporary, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) {
                out.write(buffer);
            }
            out.force(true);
        } catch (IOException e) {
            deleteQuietly(temporary);
            throw e;
        }
        return temporary;
    }

    private static void moveOver(java.nio.file.Path temporary, java.nio.file.Path target) throws IOException {
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(java.nio.file.Path temporary) {
        if (temporary == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporary);
        } catch (IOException e) {
            Log.warning("Could not delete temporary association file " + temporary + ": " + e.getMessage());
        }
    }

    private boolean saveDirectly(IFile file, byte[] content) {
        try {
            if (file.exists()) {
                file.setContents(new ByteArrayInputStream(content), true, true, null);
            } else {
                file.create(new ByteArrayInputStream(content), true, null);
            }
            return true;
        } catch (CoreException e) {
            Log.error("Failed to save association file", e);
            return false;
        }
    }

    private boolean deleteFile(IFile file) {
        try {
            if (file.exists()) {
                file.delete(true, null);
            } else if (existsOnDisk(file)) {
                // On disk but not yet in the workspace tree: IFile.delete would do nothing.
                Files.delete(file.getLocation().toFile().toPath());
                file.refreshLocal(0, null);
            }
            return true;
        } catch (IOException e) {
            Log.error("Failed to delete empty association file", e);
            return false;
        } catch (CoreException e) {
            Log.error("Failed to delete empty association file", e);
            return false;
        }
    }

    /**
     * Exclusion between processes (two EDT instances on one project) that write the same file, held from
     * the freshness check to the final move: the target's own lock cannot be held across the move. The lock
     * file lives in the temporary directory, named after the file's real path, so nothing is added to the
     * project.
     */
    private static final class WriterLock implements AutoCloseable {
        private static final String DIRECTORY = "edt-mcp-yaml-locks"; //$NON-NLS-1$
        private final FileChannel channel;
        private final FileLock lock;
        private final boolean held;

        private WriterLock(FileChannel channel, FileLock lock, boolean held) {
            this.channel = channel;
            this.lock = lock;
            this.held = held;
        }

        /** Without a local location there is no other process to exclude; a busy lock is not held. */
        static WriterLock acquire(IFile file) {
            IPath location = file.getLocation();
            if (location == null) {
                return new WriterLock(null, null, true);
            }
            java.nio.file.Path lockFile = null;
            FileChannel channel = null;
            try {
                lockFile = lockFile(location.toFile().toPath());
                Files.createDirectories(lockFile.getParent());
                channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return new WriterLock(channel, lock, true);
                }
            } catch (OverlappingFileLockException e) {
                // Held by another writer in this JVM: the same answer as another process holding it.
            } catch (IOException e) {
                Log.warning("Could not take the association writer lock " + lockFile + ": " + e.getMessage());
            }
            closeQuietly(channel);
            Log.warning("Association file is being written by another process: " + location);
            return new WriterLock(null, null, false);
        }

        boolean held() {
            return held;
        }

        private static java.nio.file.Path lockFile(java.nio.file.Path file) throws IOException {
            java.nio.file.Path target = MergeRulesPaths.followSymbolicLink(file).toAbsolutePath().normalize();
            java.nio.file.Path parent = target.getParent();
            if (parent != null && Files.isDirectory(parent)) {
                target = parent.toRealPath().resolve(target.getFileName());
            }
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256") //$NON-NLS-1$
                    .digest(target.toString().getBytes(StandardCharsets.UTF_8));
                return java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), DIRECTORY, //$NON-NLS-1$
                    HexFormat.of().formatHex(digest, 0, 16) + ".lock"); //$NON-NLS-1$
            } catch (NoSuchAlgorithmException e) {
                throw new IOException(e);
            }
        }

        private static void closeQuietly(FileChannel channel) {
            if (channel == null) {
                return;
            }
            try {
                channel.close();
            } catch (IOException e) {
                Log.warning("Could not close the association writer lock: " + e.getMessage());
            }
        }

        @Override
        public void close() {
            try {
                if (lock != null) {
                    lock.release();
                }
            } catch (IOException e) {
                Log.warning("Could not release the association writer lock: " + e.getMessage());
            } finally {
                closeQuietly(channel);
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
