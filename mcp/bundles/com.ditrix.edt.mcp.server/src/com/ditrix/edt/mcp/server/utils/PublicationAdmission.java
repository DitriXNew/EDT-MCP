// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Keeps two things apart: a change of an extension's base project, and a publication of a configuration into an
 * infobase (a database update, or a launch whose delegate updates the infobase first).
 *
 * <p>The invariants, all decided under one monitor:
 * <ul>
 * <li>a base change {@linkplain #reserve reserves} the extension, its old base and its new base; it is refused
 * while a publication is admitted for any of them, or while another base change reserves one of them;</li>
 * <li>a publication is {@linkplain #admit admitted} for the projects it publishes from; it is refused while any
 * of them is reserved;</li>
 * <li>a handle is given back by whoever took it, once: a publication when the platform call has returned, a
 * reservation when the base change can no longer run.</li>
 * </ul>
 *
 * <p>Nothing here waits and nothing here times out: both sides are answered at once and the caller refuses
 * with a retry message, and a handle that is never closed (a platform call that never returns) keeps the other
 * side refused, because releasing it early would let the two overlap. An entry lives only while a handle is
 * open, so the maps are bounded by the work in flight whatever names are passed.
 *
 * <p>One process-wide instance ({@link #shared()}). The registry of update jobs is replaced when the MCP server
 * restarts, and a reservation or a publication can outlive that restart.
 */
public final class PublicationAdmission
{
    private static final PublicationAdmission SHARED = new PublicationAdmission();

    /** Projects held by a base change: project name to the holder's name. */
    private final Map<String, String> reserved = new HashMap<>();

    /** Publications in flight: project name to what publishes, one entry per admission. */
    private final Map<String, List<String>> publishing = new HashMap<>();

    /** How often {@link #admitReading} retakes an admission whose scope moved under it before it keeps the last. */
    private static final int SCOPE_RETAKES = 3;

    /** @return the instance every production caller shares */
    public static PublicationAdmission shared()
    {
        return SHARED;
    }

    /**
     * Reserves {@code projects} for a base change, or says why not. Nothing is held on a refusal.
     *
     * @param projects the extension, its old base and its new base
     * @param holder who reserves, named in the refusal a publication gets meanwhile
     * @return the handle; check {@link Reservation#acquired()}
     */
    public synchronized Reservation reserve(Collection<String> projects, String holder)
    {
        // A name is what marks a project as held, so a missing one must not read as "free".
        String name = holder == null ? "a base project change" : holder; //$NON-NLS-1$
        Set<String> wanted = names(projects);
        String publication = publishingFor(wanted);
        if (publication != null)
        {
            return new Reservation(this, Set.of(), name, publication, null);
        }
        String other = reservedBy(wanted);
        if (other != null)
        {
            return new Reservation(this, Set.of(), name, null, other);
        }
        for (String project : wanted)
        {
            reserved.put(project, name);
        }
        return new Reservation(this, wanted, name, null, null);
    }

    /**
     * Admits a publication for {@code projects}, or names the base change that holds one of them. Nothing is
     * held on a refusal. Admissions nest: an operation and the platform call inside it may both hold one.
     *
     * @param projects the projects the publication is keyed by (see {@link PublicationScope})
     * @param what the publication, named in the refusal a base change gets meanwhile
     * @return the handle; check {@link Publication#admitted()}
     */
    public synchronized Publication admit(Collection<String> projects, String what)
    {
        // As in reserve: the label is what marks a project as publishing.
        String label = what == null ? "a publication" : what; //$NON-NLS-1$
        Set<String> wanted = names(projects);
        String holder = reservedBy(wanted);
        if (holder != null)
        {
            return new Publication(this, Set.of(), label, holder);
        }
        for (String project : wanted)
        {
            publishing.computeIfAbsent(project, key -> new ArrayList<>()).add(label);
        }
        return new Publication(this, wanted, label, null);
    }

    /**
     * As {@link #admit(Collection, String)} for a scope that is read from the workspace, where the base of a
     * project can change between the reading and the admission. The scope is read again once the admission is
     * held and the admission is retaken when the readings differ: a base change that ended in between would
     * otherwise leave the publication keyed by the old base. Once the admission holds the project, no base
     * change of it can start, so the reading that agrees with the admission stays true while it is held.
     *
     * @param scope reads the projects the publication is keyed by; must not throw
     * @param what the publication, named in the refusal a base change gets meanwhile
     * @return the handle; check {@link Publication#admitted()}
     */
    public Publication admitReading(Supplier<? extends Collection<String>> scope, String what)
    {
        Publication publication = admit(scope.get(), what);
        for (int retaken = 0; publication.admitted() && retaken < SCOPE_RETAKES; retaken++)
        {
            Set<String> now = names(scope.get());
            if (now.equals(publication.projects))
            {
                break;
            }
            publication.close();
            publication = admit(now, what);
        }
        return publication;
    }

    /** The base change holding any of {@code projects}, or null. */
    public synchronized String reservedBy(Collection<String> projects)
    {
        if (projects != null)
        {
            for (String project : projects)
            {
                String holder = reserved.get(project);
                if (holder != null)
                {
                    return holder;
                }
            }
        }
        return null;
    }

    /** A publication in flight for any of {@code projects}, or null. */
    public synchronized String publishingFor(Collection<String> projects)
    {
        if (projects != null)
        {
            for (String project : projects)
            {
                List<String> labels = publishing.get(project);
                if (labels != null && !labels.isEmpty())
                {
                    return labels.get(0);
                }
            }
        }
        return null;
    }

    /**
     * The sentence a publication answers with while a base change holds one of its projects; the caller adds
     * what it did not do.
     */
    public static String refusal(String holder, String project)
    {
        String named = project == null || project.isBlank() ? "the project" : "'" + project + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "A base project change is in progress (" + holder + ") for " + named //$NON-NLS-1$ //$NON-NLS-2$
            + " or its base project. Retry after it ends (list_projects shows the extension ready); a change " //$NON-NLS-1$
            + "that timed out keeps the projects until EDT ends it, restart EDT if it never does."; //$NON-NLS-1$
    }

    /** How many project names are recorded, reserved or publishing; for tests of the bound. */
    synchronized int entries()
    {
        return reserved.size() + publishing.size();
    }

    private synchronized void release(Set<String> projects, String holder)
    {
        for (String project : projects)
        {
            reserved.remove(project, holder);
        }
    }

    private synchronized void finish(Set<String> projects, String what)
    {
        for (String project : projects)
        {
            List<String> labels = publishing.get(project);
            if (labels != null)
            {
                labels.remove(what);
                if (labels.isEmpty())
                {
                    publishing.remove(project);
                }
            }
        }
    }

    private static Set<String> names(Collection<String> projects)
    {
        Set<String> names = new LinkedHashSet<>();
        if (projects != null)
        {
            for (String project : projects)
            {
                if (project != null && !project.isBlank())
                {
                    names.add(project);
                }
            }
        }
        return names;
    }

    /** The outcome of {@link #reserve}. Closing a held reservation releases it, once; a refused one holds nothing. */
    public static final class Reservation implements AutoCloseable
    {
        private final PublicationAdmission owner;
        private final Set<String> projects;
        private final String holder;
        private final String publishing;
        private final String heldBy;
        private final AtomicBoolean closed = new AtomicBoolean();

        Reservation(PublicationAdmission owner, Set<String> projects, String holder, String publishing,
            String heldBy)
        {
            this.owner = owner;
            this.projects = projects;
            this.holder = holder;
            this.publishing = publishing;
            this.heldBy = heldBy;
        }

        public boolean acquired()
        {
            return publishing == null && heldBy == null;
        }

        /** The publication in flight that prevented the reservation, or null. */
        public String publishing()
        {
            return publishing;
        }

        /** The other base change that prevented the reservation, or null. */
        public String heldBy()
        {
            return heldBy;
        }

        @Override
        public void close()
        {
            if (closed.compareAndSet(false, true))
            {
                owner.release(projects, holder);
            }
        }
    }

    /** The outcome of {@link #admit}. Closing an admitted publication ends it, once; a refused one holds nothing. */
    public static final class Publication implements AutoCloseable
    {
        private final PublicationAdmission owner;
        private final Set<String> projects;
        private final String what;
        private final String reservedBy;
        private final AtomicBoolean closed = new AtomicBoolean();

        Publication(PublicationAdmission owner, Set<String> projects, String what, String reservedBy)
        {
            this.owner = owner;
            this.projects = projects;
            this.what = what;
            this.reservedBy = reservedBy;
        }

        public boolean admitted()
        {
            return reservedBy == null;
        }

        /** The base change that prevented the admission, or null. */
        public String reservedBy()
        {
            return reservedBy;
        }

        @Override
        public void close()
        {
            if (closed.compareAndSet(false, true))
            {
                owner.finish(projects, what);
            }
        }
    }
}
