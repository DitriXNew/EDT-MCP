/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.WorkmateGateway.GatewayException;

/** Matches the public constructors and send methods of supported Workmate versions. */
final class WorkmateCompatibility
{
    private WorkmateCompatibility()
    {
    }

    private static final String PROJECT_ID = "com.e1c.edt.ai.assistent.model.ProjectId"; //$NON-NLS-1$
    /**
     * Finds the seven-argument conversation request shared by the supported API layouts.
     * The first parameter deliberately remains open: it is the part Workmate changed.
     *
     * @param requestClass installed request class
     * @param sessionClass installed conversation-session class
     * @return the matching public constructor, or {@code null}
     */
    static Constructor<?> findConversationRequestConstructor(Class<?> requestClass, // NOSONAR loaded reflectively, real type unknown at compile time
        Class<?> sessionClass)
    {
        return projectConstructor(requestClass, String.class, sessionClass, boolean.class,
            String.class, Boolean.class, Integer.class);
    }

    /**
     * Finds the thirteen-argument AI context shared by the supported API layouts.
     * The first parameter deliberately remains open: it is the part Workmate changed.
     *
     * @param contextClass installed context class
     * @param documentClass installed document class
     * @return the matching public constructor, or {@code null}
     */
    static Constructor<?> findAiContextConstructor(Class<?> contextClass, Class<?> documentClass) // NOSONAR reflective Workmate type, unknown at compile time
    {
        return projectConstructor(contextClass, int.class, String.class, int.class, String.class,
            String.class, int.class, String.class, String.class, int.class, int.class, documentClass,
            Supplier.class);
    }

    /** Workmate versions vary the project parameter, keeping the remaining signature fixed. */
    private static Constructor<?> projectConstructor(Class<?> type, Class<?>... tail)
    {
        try
        {
            for (Constructor<?> constructor : type.getConstructors())
            {
                Class<?>[] parameters = constructor.getParameterTypes();
                if (parameters.length == tail.length + 1
                    && Arrays.equals(parameters, 1, parameters.length, tail, 0, tail.length))
                {
                    return constructor;
                }
            }
        }
        catch (RuntimeException | LinkageError e) // NOSONAR a failed probe is reported by its caller
        {
            return null;
        }
        return null;
    }

    /**
     * Finds Workmate's conversation send method, preferring the older two-argument shape.
     *
     * @param facadeClass installed conversation facade class
     * @param requestClass installed request class
     * @param tokenClass installed cancellation-token class
     * @return the two-argument method, otherwise a matching three-argument method, or {@code null}
     */
    static Method findSendAsync(Class<?> facadeClass, Class<?> requestClass, Class<?> tokenClass)
    {
        Method threeArgument = null;
        try
        {
            for (Method method : facadeClass.getMethods())
            {
                Class<?>[] parameters = method.getParameterTypes();
                if (!isSendAsync(method, parameters, requestClass, tokenClass))
                {
                    continue;
                }
                if (parameters.length == 2)
                {
                    return method;
                }
                if (parameters.length == 3 && threeArgument == null)
                {
                    threeArgument = method;
                }
            }
        }
        catch (RuntimeException | LinkageError e) // NOSONAR a failed probe is reported by its caller
        {
            return null;
        }
        return threeArgument;
    }

    private static boolean isSendAsync(Method method, Class<?>[] parameters, Class<?> requestClass,
        Class<?> tokenClass)
    {
        return "sendAsync".equals(method.getName()) && parameters.length >= 2 //$NON-NLS-1$
            && parameters[0] == requestClass && parameters[1] == tokenClass;
    }

    /**
     * Builds the arguments for whichever supported {@code sendAsync} overload was found.
     *
     * @param sendAsync resolved two- or three-argument method
     * @param request prepared conversation request
     * @param cancellationToken Workmate cancellation token
     * @return arguments matching the resolved method's arity
     */
    static Object[] sendAsyncArguments(Method sendAsync, Object request, Object cancellationToken)
    {
        return sendAsync.getParameterCount() == 3
            ? new Object[] {request, cancellationToken, null}
            : new Object[] {request, cancellationToken};
    }

    /**
     * Reports whether the constructor explicitly declares an Eclipse project type.
     * <p>
     * The direction is deliberately {@code IProject.class.isAssignableFrom(parameterType)}.
     * Reversing it would accept supertypes such as {@code Object} or {@code IResource}; those
     * are unrecognized API shapes and must be refused with a diagnostic rather than guessed.
     *
     * @param projectParameterType first parameter of the probed Workmate constructor
     * @return whether that parameter is {@link IProject} or a more specific project type
     */
    static boolean takesEclipseProject(Class<?> projectParameterType)
    {
        return projectParameterType != null
            && IProject.class.isAssignableFrom(projectParameterType);
    }

    /**
     * Reports whether a type is Workmate's legacy project wrapper.
     * <p>
     * The known FQN is checked first. The exact shape fallback exists because a renamed wrapper
     * with the same public {@code Default} value and {@code (IProject)} constructor is still that
     * wrapper; anything else is refused rather than inferred from a looser resemblance.
     *
     * @param projectParameterType first parameter of the probed Workmate constructor
     * @return whether the type is the known wrapper or declares its exact public shape
     */
    static boolean isLegacyProjectWrapper(Class<?> projectParameterType)
    {
        if (projectParameterType == null)
        {
            return false;
        }
        if (PROJECT_ID.equals(projectParameterType.getName()))
        {
            return true;
        }
        try
        {
            Field defaultField = projectParameterType.getDeclaredField("Default"); //$NON-NLS-1$
            int modifiers = defaultField.getModifiers();
            return Modifier.isPublic(modifiers)
                && Modifier.isStatic(modifiers)
                && defaultField.getType() == projectParameterType
                && projectParameterType.getConstructor(IProject.class) != null;
        }
        catch (NoSuchFieldException | NoSuchMethodException | SecurityException | LinkageError e)
        {
            return false;
        }
    }

    /**
     * Adapts the caller's project only after the constructor itself has revealed which
     * Workmate layout is installed. A version string would not prove that layout.
     *
     * @param projectParameterType first parameter of the selected constructor
     * @param project caller's optional EDT project
     * @param apiType selected Workmate API type, for diagnostics
     * @return direct project or legacy wrapper expected by the constructor
     * @throws GatewayException when the build requires a project or exposes an unknown shape
     */
    static Object projectArgument(Class<?> projectParameterType, IProject project,
        String apiType) throws GatewayException
    {
        if (takesEclipseProject(projectParameterType))
        {
            if (project == null)
            {
                throw GatewayException.projectRequired(
                    "This 1C:Workmate build binds every conversation to an EDT project ('" //$NON-NLS-1$
                        + apiType + "' takes an " + projectParameterType.getName() + ")."); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return project;
        }
        if (isLegacyProjectWrapper(projectParameterType))
        {
            return project == null
                ? WorkmateReflection.readField(WorkmateReflection.requirePublicField(projectParameterType, "Default"), null) //$NON-NLS-1$
                // The display name comes from the type actually selected, not from the known
                // FQN: a shape-matched wrapper under another name would otherwise be reported
                // as the one class this adapter did NOT find.
                : WorkmateReflection.create(WorkmateReflection.requireConstructor(projectParameterType,
                    projectParameterType.getName() + "(IProject)", //$NON-NLS-1$
                    IProject.class), project);
        }
        throw GatewayException.incompatible("selected the public " + apiType //$NON-NLS-1$
            + " constructor, whose project parameter type is '" //$NON-NLS-1$
            + projectParameterType.getName() + "'; supported project parameter shapes are '" //$NON-NLS-1$
            + IProject.class.getName() + "' and the legacy wrapper '" + PROJECT_ID //$NON-NLS-1$
            + "' (or the same shape: public static Default of its own type plus a public " //$NON-NLS-1$
            + "constructor taking IProject)"); //$NON-NLS-1$
    }
}
