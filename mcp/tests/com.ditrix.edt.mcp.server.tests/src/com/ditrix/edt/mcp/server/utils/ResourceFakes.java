/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IResourceStatus;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ICoreRunnable;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.MultiRule;

/**
 * Hand-made fakes of the workspace interfaces ({@code IFile}, {@code IFolder}, the rule factory) for the tests of
 * the guarded write and the rollback: a method answers what was scripted by name, any other call fails the test,
 * so a test sees every call the code under test makes. Plain {@link Proxy} objects - no mocking library.
 * <p>
 * {@link DiskWorkspace}, {@link DiskFile} and {@link DiskFolder} are fakes with the platform's own behaviour - a
 * file holds bytes, may be out of sync with the disk, and refuses what the platform refuses - so a test of a whole
 * write or rollback fails when a step is dropped, not only when a helper answers wrongly.
 */
public final class ResourceFakes
{
    /** A scripted fake: the answers by method name; the calls it saw, in order, as {@code name(args)}. */
    public static final class Script
    {
        private final Map<String, Function<Object[], Object>> answers = new HashMap<>();
        private final java.util.List<String> calls = new java.util.ArrayList<>();

        /**
         * @param method the method name
         * @param answer computes the answer (or throws) from the call's arguments
         * @return this script
         */
        public Script on(String method, Function<Object[], Object> answer)
        {
            answers.put(method, answer);
            return this;
        }

        /**
         * Like {@link #on}, for an answer that throws what the faked method declares.
         *
         * @param method the method name
         * @param answer computes the answer, or throws
         * @return this script
         */
        public Script onChecked(String method, Answer answer)
        {
            return on(method, args -> {
                try
                {
                    return answer.answer(args);
                }
                catch (Exception e)
                {
                    throw ResourceFakes.<RuntimeException> sneak(e);
                }
            });
        }

        /** @return the calls seen so far, as {@code name} entries in order */
        public java.util.List<String> calls()
        {
            return calls;
        }

        /**
         * @param type the interface to fake
         * @return the fake
         */
        public <T> T as(Class<T> type)
        {
            InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                switch (name)
                {
                case "toString": //$NON-NLS-1$
                    return type.getSimpleName() + "Fake"; //$NON-NLS-1$
                case "hashCode": //$NON-NLS-1$
                    return Integer.valueOf(System.identityHashCode(proxy));
                case "equals": //$NON-NLS-1$
                    return Boolean.valueOf(proxy == args[0]);
                default:
                    break;
                }
                calls.add(name);
                Function<Object[], Object> answer = answers.get(name);
                if (answer == null)
                {
                    throw new AssertionError("unscripted call " + type.getSimpleName() + "." + name); //$NON-NLS-1$ //$NON-NLS-2$
                }
                Object result = answer.apply(args == null ? new Object[0] : args);
                if (result == null && method.getReturnType() == boolean.class)
                {
                    return Boolean.FALSE;
                }
                return result;
            };
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
        }
    }

    /** An answer of a fake that may throw what the faked method declares. */
    @FunctionalInterface
    public interface Answer
    {
        /**
         * @param args the call's arguments
         * @return the answer
         * @throws Exception what the faked method throws
         */
        Object answer(Object[] args) throws Exception;
    }

    private ResourceFakes()
    {
        // Utility class
    }

    /** @return an empty script */
    public static Script script()
    {
        return new Script();
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneak(Throwable failure) throws T
    {
        throw (T) failure;
    }

    /**
     * @param code an {@link IResourceStatus} code
     * @return the platform's refusal with that code
     */
    public static CoreException refusal(int code)
    {
        return new CoreException(new Status(IStatus.ERROR, "test", code, "refused " + code, null)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * A workspace whose operations run in place. It remembers the rule and the flags of the last operation, hands
     * out one distinct rule per kind and resource, and keeps the journal its files and folders write to: every
     * call that reads, checks or changes a resource, in order.
     */
    public static final class DiskWorkspace
    {
        /** The calls of this workspace and of its files and folders, in order. */
        public final List<String> journal = new ArrayList<>();
        /** The rule the last operation ran under; {@code null} before any. */
        public ISchedulingRule ranUnder;
        /** The flags of the last operation; {@code -1} before any. */
        public int ranWithFlags = -1;
        /**
         * How many polls of the operation's monitor another holder keeps the rule for; the next operation waits that
         * long, like the platform's rule wait, and gives up when the monitor is cancelled first.
         */
        public int heldPolls;
        /** Runs on every poll of a held rule, e.g. to advance a fake clock; {@code null}: nothing. */
        public Runnable onPoll;
        private final Map<String, ISchedulingRule> rules = new HashMap<>();
        private final IWorkspace workspace;
        private final IProject project = script().as(IProject.class);

        /** A workspace with nothing in it. */
        public DiskWorkspace()
        {
            IResourceRuleFactory factory = script()
                .on("modifyRule", args -> rule("modify", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
                .on("deleteRule", args -> rule("delete", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
                .on("refreshRule", args -> rule("refresh", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
                .on("createRule", args -> rule("create", args[0])) //$NON-NLS-1$ //$NON-NLS-2$
                .as(IResourceRuleFactory.class);
            workspace = script()
                .on("getRuleFactory", args -> factory) //$NON-NLS-1$
                .onChecked("run", args -> { //$NON-NLS-1$
                    ranUnder = (ISchedulingRule) args[1];
                    ranWithFlags = ((Integer) args[2]).intValue();
                    IProgressMonitor monitor = (IProgressMonitor) args[3];
                    for (; heldPolls > 0; heldPolls--)
                    {
                        if (onPoll != null)
                        {
                            onPoll.run();
                        }
                        if (monitor != null && monitor.isCanceled())
                        {
                            journal.add("gaveUp"); //$NON-NLS-1$
                            throw new OperationCanceledException();
                        }
                    }
                    journal.add("run"); //$NON-NLS-1$
                    try
                    {
                        ((ICoreRunnable) args[0]).run((IProgressMonitor) args[3]);
                    }
                    finally
                    {
                        journal.add("ran"); //$NON-NLS-1$
                    }
                    return null;
                })
                .as(IWorkspace.class);
        }

        /** @return the workspace */
        public IWorkspace workspace()
        {
            return workspace;
        }

        /** @return the project every top folder of this workspace lies in */
        public IProject project()
        {
            return project;
        }

        /**
         * @param kind {@code modify}, {@code delete} or {@code refresh}
         * @param resource the resource
         * @return the one rule of that kind for the resource
         */
        public ISchedulingRule rule(String kind, Object resource)
        {
            return rules.computeIfAbsent(kind + '@' + System.identityHashCode(resource),
                key -> script()
                    .on("contains", args -> Boolean.FALSE) //$NON-NLS-1$
                    .on("isConflicting", args -> Boolean.FALSE) //$NON-NLS-1$
                    .as(ISchedulingRule.class));
        }

        /** @return the rules the last operation ran under, one by one */
        public List<ISchedulingRule> ranUnderRules()
        {
            if (ranUnder instanceof MultiRule)
            {
                return Arrays.asList(((MultiRule) ranUnder).getChildren());
            }
            return Collections.singletonList(ranUnder);
        }
    }

    /**
     * A module file as the platform keeps one: bytes on the disk, whether the workspace knows the file, and
     * whether the workspace is in sync with the disk. Like the platform it refuses, without {@code FORCE}, to read,
     * write or delete a file that is out of sync, and to create a file that is already on the disk.
     */
    public static final class DiskFile
    {
        private final DiskWorkspace owner;
        private final String name;
        /** What the disk holds at the file's path; {@code null}: nothing. */
        public byte[] disk;
        /** Whether the workspace knows the file. */
        public boolean known;
        /** Whether the workspace is in sync with the disk for this file. */
        public boolean inSync = true;
        /** The folder the file lies in. */
        public IContainer parent;
        /** What the next write, creation or deletion throws instead of doing its work, once; else {@code null}. */
        public Exception failure;
        /** What the platform really stores on the next write, once; {@code null}: the bytes it was given. */
        public byte[] storesInstead;
        private DiskFolder container;
        private final IFile file;

        /**
         * A file the workspace knows, in sync with the disk.
         *
         * @param owner the workspace
         * @param name the name the journal uses
         * @param disk the bytes on the disk; {@code null}: the file does not exist
         */
        public DiskFile(DiskWorkspace owner, String name, byte[] disk)
        {
            this.owner = owner;
            this.name = name;
            this.disk = disk;
            this.known = disk != null;
            this.file = build();
        }

        /** @return the file */
        public IFile file()
        {
            return file;
        }

        /**
         * Puts the file into a folder: the folder has it as a member while the workspace knows the file.
         *
         * @param folder the folder the file lies in
         * @return this file
         */
        public DiskFile in(DiskFolder folder)
        {
            container = folder;
            parent = folder.folder();
            membership();
            return this;
        }

        /**
         * Somebody saves the file outside the resource API: the disk holds the bytes, the workspace has not seen
         * them.
         *
         * @param bytes what the disk holds now
         */
        public void savedOutside(byte[] bytes)
        {
            disk = bytes;
            inSync = false;
        }

        private void membership()
        {
            if (container != null)
            {
                container.members.remove(file);
                if (known)
                {
                    container.members.add(file);
                }
            }
        }

        private void note(String call)
        {
            owner.journal.add(name + '.' + call);
        }

        private void failOnce() throws Exception
        {
            if (failure != null)
            {
                Exception thrown = failure;
                failure = null;
                throw thrown;
            }
        }

        private IFile build()
        {
            return script()
                .on("getWorkspace", args -> owner.workspace()) //$NON-NLS-1$
                .on("getFullPath", args -> new Path("/P/" + name)) //$NON-NLS-1$
                .on("getParent", args -> parent) //$NON-NLS-1$
                .on("exists", args -> Boolean.valueOf(known)) //$NON-NLS-1$
                .on("getCharset", args -> "UTF-8") //$NON-NLS-1$ //$NON-NLS-2$
                .on("isSynchronized", args -> { //$NON-NLS-1$
                    note("isSynchronized"); //$NON-NLS-1$
                    return Boolean.valueOf(inSync);
                })
                .on("refreshLocal", args -> { //$NON-NLS-1$
                    note("refreshLocal"); //$NON-NLS-1$
                    inSync = true;
                    known = disk != null;
                    membership();
                    return null;
                })
                .onChecked("getContents", args -> { //$NON-NLS-1$
                    boolean force = args.length == 0 || ((Boolean) args[0]).booleanValue();
                    note(args.length == 0 ? "getContents" : "getContents(" + force + ')'); //$NON-NLS-1$ //$NON-NLS-2$
                    if (disk == null || (args.length != 0 && !known))
                    {
                        throw refusal(IResourceStatus.RESOURCE_NOT_FOUND);
                    }
                    if (!force && !inSync)
                    {
                        throw refusal(IResourceStatus.OUT_OF_SYNC_LOCAL);
                    }
                    return new ByteArrayInputStream(disk);
                })
                .onChecked("setContents", args -> { //$NON-NLS-1$
                    int flags = ((Integer) args[1]).intValue();
                    note("setContents:" + flags); //$NON-NLS-1$
                    if (!known)
                    {
                        throw refusal(IResourceStatus.RESOURCE_NOT_FOUND);
                    }
                    if ((flags & IResource.FORCE) == 0 && !inSync)
                    {
                        throw refusal(IResourceStatus.OUT_OF_SYNC_LOCAL);
                    }
                    failOnce();
                    byte[] given = ((InputStream) args[0]).readAllBytes();
                    disk = storesInstead != null ? storesInstead : given;
                    storesInstead = null;
                    inSync = true;
                    return null;
                })
                .onChecked("create", args -> { //$NON-NLS-1$
                    boolean force = ((Boolean) args[1]).booleanValue();
                    note("create:force=" + force); //$NON-NLS-1$
                    if (known)
                    {
                        throw refusal(IResourceStatus.RESOURCE_EXISTS);
                    }
                    if (!force && disk != null)
                    {
                        // The platform's own code for a file that is already on the disk (File.create).
                        throw refusal(IResourceStatus.FAILED_WRITE_LOCAL);
                    }
                    failOnce();
                    disk = ((InputStream) args[0]).readAllBytes();
                    known = true;
                    inSync = true;
                    membership();
                    return null;
                })
                .onChecked("delete", args -> { //$NON-NLS-1$
                    int flags = ((Integer) args[0]).intValue();
                    note("delete:" + flags); //$NON-NLS-1$
                    if (!known)
                    {
                        return null;
                    }
                    if ((flags & IResource.FORCE) == 0 && !inSync)
                    {
                        // As Resource.delete answers it: a multi-status with the out-of-sync status inside.
                        MultiStatus status = new MultiStatus("test", IResourceStatus.FAILED_DELETE_LOCAL, //$NON-NLS-1$
                            "could not delete", null); //$NON-NLS-1$
                        status.add(new Status(IStatus.ERROR, "test", IResourceStatus.OUT_OF_SYNC_LOCAL, //$NON-NLS-1$
                            "out of sync", null)); //$NON-NLS-1$
                        throw new CoreException(status);
                    }
                    failOnce();
                    disk = null;
                    known = false;
                    membership();
                    return null;
                })
                .as(IFile.class);
        }
    }

    /** A folder of a {@link DiskWorkspace}: it exists or not, has members the workspace knows, and can fail. */
    public static final class DiskFolder
    {
        private final DiskWorkspace owner;
        private final String path;
        /** Whether the folder exists. */
        public boolean exists;
        /** The folder or project this one lies in. */
        public IContainer parent;
        /** What the workspace knows inside the folder. */
        public final List<IResource> members = new ArrayList<>();
        /** What a creation throws instead of creating; {@code null}: nothing. */
        public CoreException createFailure;
        /** Whether somebody else creates the folder just as this call tries to. */
        public boolean racedOnCreate;
        /** What a deletion throws instead of deleting; {@code null}: nothing. */
        public CoreException deleteFailure;
        private DiskFolder container;
        private final IFolder folder;

        /**
         * @param owner the workspace
         * @param path the project-relative path; its text is the name the journal uses
         * @param exists whether the folder exists from the start
         */
        public DiskFolder(DiskWorkspace owner, String path, boolean exists)
        {
            this.owner = owner;
            this.path = path;
            this.exists = exists;
            this.parent = owner.project();
            this.folder = build();
        }

        /** @return the folder */
        public IFolder folder()
        {
            return folder;
        }

        /**
         * Puts this folder into another one.
         *
         * @param outer the folder this one lies in
         * @return this folder
         */
        public DiskFolder in(DiskFolder outer)
        {
            container = outer;
            parent = outer.folder();
            membership();
            return this;
        }

        private void membership()
        {
            if (container != null)
            {
                container.members.remove(folder);
                if (exists)
                {
                    container.members.add(folder);
                }
            }
        }

        private IFolder build()
        {
            return script()
                .on("exists", args -> Boolean.valueOf(exists)) //$NON-NLS-1$
                .on("getParent", args -> parent) //$NON-NLS-1$
                .on("getProjectRelativePath", args -> new Path(path)) //$NON-NLS-1$
                .on("members", args -> exists ? members.toArray(new IResource[0]) : new IResource[0]) //$NON-NLS-1$
                .onChecked("create", args -> { //$NON-NLS-1$
                    if (racedOnCreate)
                    {
                        exists = true;
                        membership();
                        throw refusal(IResourceStatus.RESOURCE_EXISTS);
                    }
                    if (createFailure != null)
                    {
                        throw createFailure;
                    }
                    owner.journal.add(path + ".create"); //$NON-NLS-1$
                    exists = true;
                    membership();
                    return null;
                })
                .onChecked("delete", args -> { //$NON-NLS-1$
                    owner.journal.add(path + ".delete:" + args[0]); //$NON-NLS-1$
                    if (deleteFailure != null)
                    {
                        throw deleteFailure;
                    }
                    exists = false;
                    membership();
                    return null;
                })
                .as(IFolder.class);
        }
    }
}
