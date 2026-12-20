/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.Enumerator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.IllegalValueException;

import com.ditrix.edt.mcp.server.host.Log;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com._1c.g5.wiring.ServiceAccess;

/**
 * Re-reads a form's {@code Form.form} the way EDT's form importer does and returns what the parser
 * reported. EDT's import records those problems on a throwaway resource and drops them: a value the
 * parser rejects (an unknown enum literal) silently becomes the model default, which a re-save then
 * omits from the file. This is the only place that problem becomes visible.
 *
 * <p>Read-only: the file is parsed into a fresh resource set that never reaches the BM model.</p>
 */
public final class FormSourceCheck
{
    /** What kind of problem the parser reported. */
    public enum Kind
    {
        /** A value the parser rejected; the model holds the feature's default instead. */
        INVALID_VALUE,
        /** Any other load error: that part of the file is not in the model. */
        UNREADABLE,
        /** A load warning. */
        WARNING,
        /** The file could not be checked at all. */
        NOT_CHECKED
    }

    /**
     * One problem in the source file.
     *
     * @param kind what the parser reported
     * @param location {@code <form content FQN>:<line>:<column>}, or the content FQN alone; never a file path
     * @param message one sentence naming the value and the consequence
     */
    public record Problem(Kind kind, String location, String message)
    {
    }

    private FormSourceCheck()
    {
    }

    /**
     * The label that locates a problem in a form's content: {@code <form FQN>.Form}, the address EDT gives
     * the content, so a finding never names the file it was read from.
     *
     * @param formFqn the form's canonical FQN
     * @return the label
     */
    public static String contentLabel(String formFqn)
    {
        return formFqn + ".Form"; //$NON-NLS-1$
    }

    /**
     * The project-relative path of the file EDT keeps {@code formModel} in; requires an active read.
     *
     * @param project the project owning the form
     * @param formModel the content form
     * @return the path, or {@code null} when EDT names none
     */
    public static String sourcePathOf(IProject project, EObject formModel)
    {
        try
        {
            IProjectFileSystemSupportProvider provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
            IProjectFileSystemSupport fs = provider == null ? null : provider.getProjectFileSystemSupport(project);
            IFile file = fs == null ? null : fs.getFile(formModel);
            return file == null ? null : file.getProjectRelativePath().toPortableString();
        }
        catch (RuntimeException e)
        {
            Log.error("Could not locate the source file of a form", e); //$NON-NLS-1$
            return null;
        }
    }

    /**
     * Parses the form file with EDT's registered {@code .form} resource factory and the importer's
     * load options (the factory defaults plus the project's platform version, which selects the
     * 8.5.1 feature mapping).
     *
     * @param project the project owning the form
     * @param model the project's BM model; the load runs in a read of it, as the importer's does
     * @param relativePath the project-relative path from {@link #sourcePathOf}, or {@code null}
     * @param version the project's platform version, or {@code null} when unknown
     * @param label what locations and messages name instead of the file ({@link #contentLabel})
     * @return the problems, empty when the file loads cleanly
     */
    public static List<Problem> check(IProject project, IBmModel model, String relativePath, Version version,
        String label)
    {
        if (relativePath == null)
        {
            return List.of(notChecked(label, "EDT names no source file for this form")); //$NON-NLS-1$
        }
        IPath location = project.getLocation();
        File file = location == null ? null : location.append(relativePath).toFile();
        if (file == null || !file.isFile())
        {
            return List.of(notChecked(label, "the file does not exist on disk")); //$NON-NLS-1$
        }
        URI uri = URI.createPlatformResourceURI("/" + project.getName() + "/" + relativePath, true); //$NON-NLS-1$ //$NON-NLS-2$
        Resource resource = new ResourceSetImpl().createResource(uri);
        if (resource == null)
        {
            return List.of(notChecked(label, "no .form parser is registered")); //$NON-NLS-1$
        }
        Scrub scrub = new Scrub(label, List.of(uri.toString(), uri.toPlatformString(true), file.getPath(),
            file.getPath().replace('\\', '/'), relativePath));
        // EDT's resource clears getErrors() once the parse ends, so the diagnostics are caught as added.
        List<Resource.Diagnostic> errors = new ArrayList<>();
        List<Resource.Diagnostic> warnings = new ArrayList<>();
        DiagnosticRecorder recorder = new DiagnosticRecorder(errors, warnings);
        resource.eAdapters().add(recorder);
        try (InputStream in = new FileInputStream(file))
        {
            String failure = FormSourceLoader.load(project, model, resource, in, version);
            return recorder.problems(scrub, failure);
        }
        catch (IOException | RuntimeException e)
        {
            Log.error("Could not re-read the form source " + relativePath, e); //$NON-NLS-1$
            return List.of(notChecked(label, "it could not be read: " //$NON-NLS-1$
                + scrub.apply(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
        }
        finally
        {
            resource.unload();
        }
    }

    /** Collects every diagnostic added to the resource's error and warning lists while it loads. */
    static final class DiagnosticRecorder extends AdapterImpl
    {
        private final List<Resource.Diagnostic> errors;
        private final List<Resource.Diagnostic> warnings;

        DiagnosticRecorder(List<Resource.Diagnostic> errors, List<Resource.Diagnostic> warnings)
        {
            this.errors = errors;
            this.warnings = warnings;
        }

        @Override
        public void notifyChanged(Notification notification)
        {
            int feature = notification.getFeatureID(Resource.class);
            List<Resource.Diagnostic> target;
            if (feature == Resource.RESOURCE__ERRORS)
            {
                target = errors;
            }
            else if (feature == Resource.RESOURCE__WARNINGS)
            {
                target = warnings;
            }
            else
            {
                target = null;
            }
            if (target == null)
            {
                return;
            }
            if (notification.getEventType() == Notification.ADD
                && notification.getNewValue() instanceof Resource.Diagnostic diagnostic)
            {
                target.add(diagnostic);
            }
            else if (notification.getEventType() == Notification.ADD_MANY
                && notification.getNewValue() instanceof java.util.Collection<?> added)
            {
                addDiagnostics(target, added);
            }
        }

        private static void addDiagnostics(List<Resource.Diagnostic> target, java.util.Collection<?> added)
        {
            for (Object item : added)
            {
                if (item instanceof Resource.Diagnostic diagnostic)
                {
                    target.add(diagnostic);
                }
            }
        }

        List<Problem> problems(Scrub scrub, String failure)
        {
            List<Problem> problems = new ArrayList<>();
            for (Resource.Diagnostic diagnostic : errors)
            {
                problems.add(problemOf(diagnostic, true, scrub));
            }
            for (Resource.Diagnostic diagnostic : warnings)
            {
                problems.add(problemOf(diagnostic, false, scrub));
            }
            if (problems.isEmpty() && failure != null)
            {
                problems.add(notChecked(scrub.label(), "the parser failed: " + scrub.apply(failure))); //$NON-NLS-1$
            }
            return problems;
        }
    }

    /**
     * Replaces every spelling of the source file in a text with the content label, longest first, so a parser
     * message that quotes its resource names the form instead.
     *
     * @param label the content label
     * @param paths the spellings of the file (URI, platform path, absolute path, project-relative path)
     */
    record Scrub(String label, List<String> paths)
    {
        Scrub with(String path)
        {
            List<String> all = new ArrayList<>(paths);
            all.add(path);
            return new Scrub(label, all);
        }

        String apply(String text)
        {
            if (text == null)
            {
                return null;
            }
            List<String> longestFirst = new ArrayList<>();
            for (String path : paths)
            {
                if (path != null && !path.isEmpty())
                {
                    longestFirst.add(path);
                }
            }
            longestFirst.sort((a, b) -> Integer.compare(b.length(), a.length()));
            String result = text;
            for (String path : longestFirst)
            {
                result = result.replace(path, label);
            }
            return result;
        }
    }

    /**
     * Turns one parser diagnostic into a problem. Package-visible for tests.
     *
     * @param diagnostic the diagnostic, usually EDT's wrapper around the parser's exception
     * @param error whether it came from {@code getErrors()}
     * @param scrub the content label and the file spellings it replaces
     * @return the problem
     */
    static Problem problemOf(Resource.Diagnostic diagnostic, boolean error, Scrub scrub)
    {
        Object cause = diagnostic instanceof Throwable thrown && thrown.getCause() != null
            ? thrown.getCause() : diagnostic;
        int line = diagnostic.getLine();
        int column = diagnostic.getColumn();
        if (line <= 0 && cause instanceof Resource.Diagnostic located)
        {
            line = located.getLine();
            column = located.getColumn();
        }
        String location = line > 0 ? scrub.label() + ":" + line + ":" + column : scrub.label(); //$NON-NLS-1$ //$NON-NLS-2$
        Scrub withOwn = scrub.with(diagnostic.getLocation());
        if (!error)
        {
            return new Problem(Kind.WARNING, location, withOwn.apply(messageOf(diagnostic, cause)) + "."); //$NON-NLS-1$
        }
        if (cause instanceof IllegalValueException illegal && illegal.getFeature() != null)
        {
            return new Problem(Kind.INVALID_VALUE, location, withOwn.apply(invalidValueMessage(illegal.getObject(),
                illegal.getFeature(), illegal.getValue())));
        }
        return new Problem(Kind.UNREADABLE, location, withOwn.apply(messageOf(diagnostic, cause))
            + ". EDT could not load this part of the file, so it is not in the model and a re-save of the " //$NON-NLS-1$
            + "form drops it."); //$NON-NLS-1$
    }

    /**
     * The sentence for a rejected value: what was written, where, what is allowed, and what EDT did.
     *
     * @param owner the object the value was meant for (may be {@code null})
     * @param feature the feature
     * @param value the rejected value
     * @return the message
     */
    static String invalidValueMessage(EObject owner, EStructuralFeature feature, Object value)
    {
        StringBuilder sb = new StringBuilder("'").append(value).append("' is not a valid ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(feature.getName());
        if (owner != null)
        {
            sb.append(" of ").append(owner.eClass().getName()); //$NON-NLS-1$
            String item = nearestName(owner);
            if (item != null)
            {
                sb.append(" in '").append(item).append('\''); //$NON-NLS-1$
            }
        }
        boolean enumerated = feature instanceof EAttribute attribute && attribute.getEAttributeType() instanceof EEnum;
        if (enumerated && owner != null)
        {
            sb.append("; allowed: ").append(FormEnumValues.enumLiteralsOf(owner, feature.getName())); //$NON-NLS-1$
        }
        Object fallback = feature.getDefaultValue();
        sb.append(". EDT loaded the default"); //$NON-NLS-1$
        if (fallback instanceof Enumerator literal)
        {
            sb.append(" (").append(literal.getLiteral()).append(')'); //$NON-NLS-1$
        }
        else if (fallback != null)
        {
            sb.append(" (").append(fallback).append(')'); //$NON-NLS-1$
        }
        return sb.append(" instead, and a re-save of this form drops the value from the file.").toString(); //$NON-NLS-1$
    }

    /** The name of {@code object} or of its nearest named container, or {@code null}. */
    private static String nearestName(EObject object)
    {
        for (EObject current = object; current != null; current = current.eContainer())
        {
            EStructuralFeature name = current.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
            Object value = name == null || name.isMany() ? null : current.eGet(name);
            if (value instanceof String text && !text.isEmpty())
            {
                return text;
            }
        }
        return null;
    }

    private static String messageOf(Resource.Diagnostic diagnostic, Object cause)
    {
        String message = cause instanceof Throwable thrown && thrown.getMessage() != null ? thrown.getMessage()
            : diagnostic.getMessage();
        String text = message == null ? "the parser reported a problem" : message.strip(); //$NON-NLS-1$
        return text.endsWith(".") ? text.substring(0, text.length() - 1) : text; //$NON-NLS-1$
    }

    private static Problem notChecked(String location, String reason)
    {
        return new Problem(Kind.NOT_CHECKED, location, "The source file was not checked: " + reason //$NON-NLS-1$
            + ". Values EDT dropped while loading it cannot be reported."); //$NON-NLS-1$
    }
}
