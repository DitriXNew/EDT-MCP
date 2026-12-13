/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.debug.core.ILaunchConfiguration;
import org.eclipse.debug.core.ILaunchConfigurationWorkingCopy;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.services.core.dump.IExternalObjectDumpSupport;
import com.ditrix.edt.mcp.server.protocol.JsonNumbers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Per-launch attribute overrides for a debug launch: the {@code /C} startup option, and the
 * external data processor / report to run on startup ({@code /Execute}), plus automated testing.
 *
 * <p><b>Nothing here is persisted.</b> The overrides are applied to an
 * {@link ILaunchConfigurationWorkingCopy}, which is itself an {@link ILaunchConfiguration} and can
 * be launched directly, so the saved EDT configuration is never modified. {@code doSave()} is
 * deliberately never called - the working copy is created, stamped and launched.</p>
 *
 * <h2>Why the external object is named, not pathed</h2>
 *
 * <p>EDT's {@code RuntimeClientLaunchDelegate} resolves the object inside an
 * {@code IExternalObjectProject}, has the platform BUILD its dump, and passes the dump as
 * {@code /Execute}. There is no launch attribute that accepts a prebuilt {@code .epf}, and adding
 * one outside EDT would not help: the debugger maps breakpoints through the external object's
 * PROJECT ({@code RuntimeDebugClientTarget.getExternalObjectProject}), so a file with no sources in
 * the workspace could be executed but never stepped through. Import such a file into an
 * external-objects project first.</p>
 *
 * <h2>The silent-success trap this class exists to close</h2>
 *
 * <p>When the object cannot be resolved, or the project's dump generation is switched off, the
 * delegate does NOT fail the launch - it writes to the EDT log and starts the session with no
 * {@code /Execute} at all. The caller would see a perfectly successful launch in which the
 * processor simply never ran. So everything the delegate will need is verified HERE, before the
 * launch, and a failure is a refusal with a reason.</p>
 */
public final class LaunchOverrides
{
    /** How many sibling names a "not found" refusal lists before it stops. */
    private static final int MAX_LISTED_OBJECTS = 20;

    private final String startupOption;

    private final String externalObjectProjectName;

    private final String externalObjectName;

    private final String automatedTestingMode;

    private final Integer automatedTestingPort;

    private LaunchOverrides(String startupOption, String externalObjectProjectName,
        String externalObjectName, String automatedTestingMode, Integer automatedTestingPort)
    {
        this.startupOption = startupOption;
        this.externalObjectProjectName = externalObjectProjectName;
        this.externalObjectName = externalObjectName;
        this.automatedTestingMode = isBlank(automatedTestingMode) ? null
            : automatedTestingMode.trim().toUpperCase(Locale.ROOT);
        this.automatedTestingPort = automatedTestingPort;
    }

    /**
     * The overrides a caller asked for.
     *
     * <p>Takes VALUES, not the argument map: the wire names of the parameters belong to the tool
     * that declares them (and its schema/execute parity scan reads only that tool's own source),
     * while this class owns what the values MEAN.</p>
     *
     * @param startupOption the {@code /C} value, may be {@code null}
     * @param externalObjectProjectName the external-objects project, may be {@code null}
     * @param externalObjectName the object inside it, may be {@code null}
     * @return the overrides (possibly {@link #isEmpty() empty})
     */
    public static LaunchOverrides of(String startupOption, String externalObjectProjectName,
        String externalObjectName)
    {
        return of(startupOption, externalObjectProjectName, externalObjectName, null, null);
    }

    /**
     * Creates overrides including native EDT automated-testing attributes.
     *
     * @param startupOption the /C value, or null
     * @param externalObjectProjectName the external-objects project, or null
     * @param externalObjectName the external object name, or null
     * @param automatedTestingMode TESTCLIENT or TESTMANAGER (case-insensitive), or null
     * @param automatedTestingPort an explicit TESTCLIENT port, or null to keep EDT's setting
     * @return the overrides, to validate with {@link #prepare()}
     */
    public static LaunchOverrides of(String startupOption, String externalObjectProjectName,
        String externalObjectName, String automatedTestingMode, Integer automatedTestingPort)
    {
        return new LaunchOverrides(startupOption, externalObjectProjectName, externalObjectName,
            automatedTestingMode, automatedTestingPort);
    }

    /** Resolves EDT's saved object with its native class discriminator. */
    public static Prepared prepareStoredExternalObject(ILaunchConfiguration config) throws CoreException
    {
        LaunchOverrides stored = of(null,
            config.getAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_PROJECT_NAME, (String)null),
            config.getAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_NAME, (String)null));
        if (isBlank(stored.externalObjectProjectName) || isBlank(stored.externalObjectName)) { return stored.prepare(); }
        Resolution resolution = stored.resolveExternalObject(
            config.getAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_TYPE, (String)null));
        return new Prepared(stored, resolution.object, resolution.errorJson);
    }

    /** @return the normalized native testing mode, or null when absent. */
    public String automatedTestingMode()
    {
        return automatedTestingMode;
    }

    /** @return the explicit port, or null when the saved setting / EDT default is used. */
    public Integer automatedTestingPort()
    {
        return automatedTestingPort;
    }

    /** Reads the effective port from the dispatched or saved configuration, including EDT's default. */
    public int effectiveAutomatedTestingPort(ILaunchConfiguration config) throws CoreException
    {
        return config.getAttribute(LaunchConfigUtils.ATTR_AUTOMATED_TESTING_PORT_NUMBER,
            LaunchConfigUtils.DEFAULT_AUTOMATED_TESTING_PORT);
    }

    /** @return the {@code /C} startup option, or {@code null} / blank when unset. */
    public String startupOption()
    {
        return startupOption;
    }

    /** @return the external-objects project name, or {@code null} / blank when unset. */
    public String externalObjectProjectName()
    {
        return externalObjectProjectName;
    }

    /** @return the external object name, or {@code null} / blank when unset. */
    public String externalObjectName()
    {
        return externalObjectName;
    }

    /**
     * Whether a value is absent or whitespace-only - the same emptiness test the whole class uses.
     *
     * @param value the value to test
     * @return {@code true} when there is nothing to apply
     */
    public static boolean blank(String value)
    {
        return isBlank(value);
    }

    /**
     * Whether the caller asked for no override at all - the launch then proceeds on the saved
     * configuration exactly as before.
     *
     * @return {@code true} when every override is absent or blank
     */
    public boolean isEmpty()
    {
        return isBlank(startupOption) && isBlank(externalObjectProjectName)
            && isBlank(externalObjectName) && automatedTestingMode == null
            && automatedTestingPort == null;
    }

    /**
     * Checks everything about the ARGUMENTS themselves, before any launch machinery runs.
     *
     * <p>Deliberately early. The launch paths that consume the result may terminate an existing
     * client session and update the infobase on their way to the launch, and a typo in an object
     * name must not cost the caller either of those: a malformed or unresolvable request is
     * refused while nothing has happened yet. What is left for {@link Prepared#applyTo} is only
     * what genuinely needs the resolved configuration - the Attach refusal - and the stamping.</p>
     *
     * @return the prepared overrides, or a ready error JSON inside them
     */
    public Prepared prepare()
    {
        return prepare(automatedTestingPort == null ? null : automatedTestingPort.toString());
    }

    /**
     * Renders the caller's port for a refusal. A JSON number reaches the tool as a double, so an
     * integral number such as {@code 65536} arrives as {@code "65536.0"} (or in exponent form);
     * it is echoed as the integer the caller wrote. Values beyond long stay verbatim rather than
     * expanding an unbounded integer; any other text is echoed unchanged.
     *
     * @param raw the port argument as text, may be {@code null}
     * @return the text to echo
     */
    static String displayedPort(String raw)
    {
        return JsonNumbers.canonicalIntegerText(raw);
    }

    /**
     * Validates the overrides while retaining the caller's port text for actionable refusals.
     *
     * @param automatedTestingPortInput the original port argument before typed extraction
     * @return the prepared overrides, or a ready error JSON inside them
     */
    public Prepared prepare(String automatedTestingPortInput)
    {
        if (startupOption != null && (startupOption.indexOf('"') >= 0 || startupOption.indexOf(0) >= 0
            || startupOption.indexOf('\n') >= 0 || startupOption.indexOf('\r') >= 0))
        {
            return new Prepared(this, null, ToolResult.error(
                "Remove double quotes, NUL and line breaks from startupOption before launching.").toJson()); //$NON-NLS-1$
        }
        if (isEmpty())
        {
            return new Prepared(this, null, null);
        }
        if (automatedTestingMode != null
            && !LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(automatedTestingMode)
            && !LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_MANAGER.equals(automatedTestingMode))
        {
            return new Prepared(this, null, ToolResult.error(
                "Unknown automatedTestingMode value: '" + automatedTestingMode //$NON-NLS-1$
                    + "'. Accepted values: TESTCLIENT, TESTMANAGER.").toJson()); //$NON-NLS-1$
        }
        return validateAutomatedTesting(automatedTestingPortInput);
    }

    private Prepared validateAutomatedTesting(String automatedTestingPortInput)
    {
        if (automatedTestingPort != null)
        {
            if (automatedTestingPort < 1 || automatedTestingPort > 65535)
            {
                return new Prepared(this, null, ToolResult.error(
                    "Invalid automatedTestingPort: '" + displayedPort(automatedTestingPortInput) //$NON-NLS-1$
                        + "'. Use an integer from 1 to 65535 for automatedTestingMode=TESTCLIENT.") //$NON-NLS-1$
                    .toJson());
            }
            if (!LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(automatedTestingMode))
            {
                return new Prepared(this, null, ToolResult.error(
                    "automatedTestingPort applies to automatedTestingMode=TESTCLIENT only. " //$NON-NLS-1$
                        + "Set automatedTestingMode=TESTCLIENT or omit automatedTestingPort.").toJson()); //$NON-NLS-1$
            }
        }
        boolean hasProject = !isBlank(externalObjectProjectName);
        boolean hasObject = !isBlank(externalObjectName);
        if (hasProject != hasObject)
        {
            return new Prepared(this, null, ToolResult.error(
                "externalObjectProjectName and externalObjectName go together: " //$NON-NLS-1$
                    + (hasProject ? "externalObjectName is missing" //$NON-NLS-1$
                        : "externalObjectProjectName is missing") //$NON-NLS-1$
                    + ". An external object is addressed by its NAME inside an external-objects " //$NON-NLS-1$
                    + "PROJECT (list them with list_projects / get_metadata_objects), never by a " //$NON-NLS-1$
                    + "path to a built .epf.").toJson()); //$NON-NLS-1$
        }
        if (!hasObject)
        {
            return new Prepared(this, null, null);
        }
        Resolution resolved = resolveExternalObject();
        return new Prepared(this, resolved.object, resolved.errorJson);
    }

    /**
     * Applies prepared overrides to the resolved configuration.
     *
     * @param config the resolved saved configuration
     * @param isAttach whether {@code config} is an Attach configuration
     * @param externalObject the object resolved by {@link #prepare()}, or {@code null}
     * @return the outcome: either the configuration to launch, or a ready error JSON
     */
    private Applied applyTo(ILaunchConfiguration config, boolean isAttach, MdObject externalObject)
    {
        if (isEmpty())
        {
            return Applied.ok(config);
        }
        String attachRefusal = attachRefusalOrNull(config, isAttach);
        if (attachRefusal != null)
        {
            return Applied.error(attachRefusal);
        }

        try
        {
            ILaunchConfigurationWorkingCopy workingCopy = config.getWorkingCopy();
            applyToWorkingCopy(workingCopy);
            if (!isBlank(startupOption))
            {
                workingCopy.setAttribute(LaunchConfigUtils.ATTR_STARTUP_OPTION, startupOption);
            }
            if (externalObject != null)
            {
                workingCopy.setAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_PROJECT_NAME,
                    externalObjectProjectName);
                // The RESOLVED object's own name, never the requested address. The delegate
                // re-resolves by comparing this attribute with getName(), so a qualified request
                // (ExternalDataProcessor.Runner) stamped verbatim would match nothing - and
                // matching nothing is not an error there, it is a session started without
                // /Execute. That would have made the documented remedy for an ambiguous name
                // the one address guaranteed not to work. Taking getName() also normalises
                // casing, which the qualified lookup accepts case-insensitively.
                workingCopy.setAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_NAME,
                    externalObject.getName());
                // Spelled exactly as EDT's ExternalObjectHelper.getClassName does, for the same
                // reason: the delegate string-compares this value too.
                workingCopy.setAttribute(LaunchConfigUtils.ATTR_EXTERNAL_OBJECT_TYPE,
                    externalObject.getClass().getName());
            }
            // NOT doSave(): a working copy launches like any configuration, and saving would
            // rewrite the user's stored launch configuration with this one call's arguments.
            return Applied.ok(workingCopy);
        }
        catch (Exception e) // NOSONAR a broken working copy must surface as a tool error
        {
            return Applied.error("Could not prepare the launch overrides for '" + config.getName() //$NON-NLS-1$
                + "': " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /** Stamps only the validated native testing attributes; never saves the working copy. */
    private void applyToWorkingCopy(ILaunchConfigurationWorkingCopy workingCopy)
    {
        if (automatedTestingMode != null)
        {
            workingCopy.setAttribute(LaunchConfigUtils.ATTR_AUTOMATED_TESTING_MODE, automatedTestingMode);
            if (LaunchConfigUtils.VALUE_AUTOMATED_TESTING_TEST_CLIENT.equals(automatedTestingMode)
                && automatedTestingPort != null)
            {
                workingCopy.setAttribute(LaunchConfigUtils.ATTR_AUTOMATED_TESTING_PORT_NUMBER,
                    automatedTestingPort.intValue());
            }
        }
    }

    /**
     * Resolves {@link #externalObjectName} in {@link #externalObjectProjectName} and verifies that
     * the launch will actually be able to build its dump.
     *
     * @return the resolved object, or an error JSON
     */
    private Resolution resolveExternalObject()
    {
        return resolveExternalObject(null);
    }

    private Resolution resolveExternalObject(String storedClass)
    {
        // Asked BEFORE the root collection is read. A project mid-import answers with whatever
        // it holds right now, so a just-added object reads as missing and a just-renamed one
        // resolves under its old name - and the launch would then be stamped from stale data
        // rather than refused. build_external_objects gates the same project the same way.
        String building = ProjectStateChecker.buildingErrorOrNull(externalObjectProjectName);
        if (building != null)
        {
            return Resolution.error(ToolResult.error(building).toJson());
        }
        ProjectContext.ConfigurationResult root =
            ProjectContext.resolveMetadataRoot(externalObjectProjectName);
        if (!root.ok())
        {
            return Resolution.error(root.errorJson());
        }
        MetadataScope scope = root.scope();
        if (!scope.isExternalObjects())
        {
            return Resolution.error(ToolResult.error("Project '" + externalObjectProjectName //$NON-NLS-1$
                + "' is not an external-objects project, so it holds no external data processors " //$NON-NLS-1$
                + "or reports to run. externalObjectProjectName names the project whose NATURE is " //$NON-NLS-1$
                + "external objects; the configuration being debugged stays in projectName.").toJson()); //$NON-NLS-1$
        }

        Resolution named = matchByName(scope, storedClass);
        if (named.errorJson != null)
        {
            return named;
        }

        String dumpRefusal = dumpRefusalOrNull(root);
        if (dumpRefusal != null)
        {
            return Resolution.error(ToolResult.error(dumpRefusal).toJson());
        }
        return named;
    }

    /**
     * Why an Attach configuration cannot carry these overrides, or {@code null}.
     *
     * <p>Only the runtime-client delegate reads the attributes; an Attach launch would store and
     * ignore them, leaving the caller believing the processor ran - the same silent success this
     * class exists to prevent, one layer up.</p>
     *
     * <p>Separated out so the caller can ask it the MOMENT the configuration is known, before the
     * launch path does anything destructive: the by-name path may terminate a live client session
     * on its way to the launch, and a request that is going to be refused anyway must not cost
     * somebody their session first.</p>
     *
     * @param config the resolved configuration
     * @param isAttach whether it is an Attach configuration
     * @return the refusal text, or {@code null} when there is nothing to refuse
     */
    String attachRefusalOrNull(ILaunchConfiguration config, boolean isAttach)
    {
        if (isEmpty() || !isAttach)
        {
            return null;
        }
        return "startupOption / externalObjectName / automatedTestingMode / automatedTestingPort " //$NON-NLS-1$
            + "apply to a RUNTIME-CLIENT launch, and '" //$NON-NLS-1$
            + config.getName() + "' is an Attach configuration, which ignores them (it attaches " //$NON-NLS-1$ //$NON-NLS-2$
            + "to an already-running server rather than starting a client). Name a " //$NON-NLS-1$
            + "runtime-client configuration, or drop these arguments."; //$NON-NLS-1$
    }

    /**
     * Finds the requested object, keyed the way the PLATFORM keys it.
     *
     * <p>EDT's {@code ExternalObjectHelper.getExternalObject} filters on name AND type, and the
     * launch stores the type as its own attribute - so (name, type) is the key, not the name. A
     * data processor and a report are separate roots in separate folders and nothing stops them
     * sharing a programmatic name; matching on the name alone would then pick whichever came
     * first out of the model and run the other object under the requested name.</p>
     *
     * <p>So a bare name is accepted only while it is UNAMBIGUOUS, and a caller who hits the
     * collision qualifies it - {@code ExternalDataProcessor.Runner} - which goes through the same
     * bilingual resolver every other tool uses, Russian type tokens included.</p>
     *
     * @param scope the external-objects project's scope
     * @return the matched object, or the refusal explaining which way it failed
     */
    private Resolution matchByName(MetadataScope scope, String storedClass)
    {
        int dot = externalObjectName.indexOf('.');
        if (dot > 0)
        {
            return resolveQualifiedName(scope, dot);
        }

        List<MdObject> matches = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (MdObject object : scope.allExternalObjects())
        {
            String name = object.getName();
            if (name == null)
            {
                continue;
            }
            names.add(name);
            // equalsIgnoreCase, matching MetadataScope.findObject - which is what the QUALIFIED
            // form goes through. Comparing exactly here made the two spellings of one address
            // accept different sets of names, and the canonical name is stamped afterwards
            // regardless, so the casing a caller typed never reaches EDT.
            if (name.equalsIgnoreCase(externalObjectName)
                && (storedClass == null || storedClass.equals(object.getClass().getName())))
            {
                matches.add(object);
            }
        }
        if (matches.isEmpty())
        {
            return Resolution.error(ToolResult.error("External object not found: '" //$NON-NLS-1$
                + externalObjectName + "' in project '" + externalObjectProjectName + "'." //$NON-NLS-1$ //$NON-NLS-2$
                + availableSuffix(names)).toJson());
        }
        if (matches.size() > 1)
        {
            return Resolution.error(ToolResult.error("'" + externalObjectName + "' names " //$NON-NLS-1$ //$NON-NLS-2$
                + matches.size() + " external objects in project '" + externalObjectProjectName //$NON-NLS-1$
                + "' - a data processor and a report may share a programmatic name, and the two " //$NON-NLS-1$
                + "are launched differently. Qualify it: " + qualifiedForms(matches) + ".").toJson()); //$NON-NLS-1$
        }
        return Resolution.ok(matches.get(0));
    }

    private Resolution resolveQualifiedName(MetadataScope scope, int dot)
    {
        String token = externalObjectName.substring(0, dot);
        String bare = externalObjectName.substring(dot + 1);
        if (MetadataScope.externalEClassName(token) == null)
        {
            return Resolution.error(ToolResult.error("'" + token + "' is not an external " //$NON-NLS-1$ //$NON-NLS-2$
                + "object kind. Qualify the name with ExternalDataProcessor or ExternalReport " //$NON-NLS-1$
                + "(the Russian tokens work too), or pass the bare name when only one object " //$NON-NLS-1$
                + "bears it.").toJson()); //$NON-NLS-1$
        }
        MdObject qualified = scope.findObject(token, bare);
        if (qualified == null)
        {
            return Resolution.error(ToolResult.error("External object not found: '" + bare //$NON-NLS-1$
                + "' of kind '" + token + "' in project '" + externalObjectProjectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'." + availableSuffix(namesOf(scope))).toJson()); //$NON-NLS-1$
        }
        return Resolution.ok(qualified);
    }

    /**
     * Every external object name in the project, for a not-found refusal.
     *
     * @param scope the external-objects project's scope
     * @return the names, unsorted
     */
    private static List<String> namesOf(MetadataScope scope)
    {
        List<String> names = new ArrayList<>();
        for (MdObject object : scope.allExternalObjects())
        {
            if (object.getName() != null)
            {
                names.add(object.getName());
            }
        }
        return names;
    }

    /**
     * The qualified addresses of same-named objects, so the ambiguity refusal hands back values
     * the caller can paste straight back into {@code externalObjectName}.
     *
     * @param matches the objects sharing a name
     * @return e.g. {@code "ExternalDataProcessor.Runner or ExternalReport.Runner"}
     */
    private static String qualifiedForms(List<MdObject> matches)
    {
        List<String> forms = new ArrayList<>();
        for (MdObject object : matches)
        {
            forms.add(object.eClass().getName() + "." + object.getName()); //$NON-NLS-1$
        }
        forms.sort(String::compareTo);
        return String.join(" or ", forms); //$NON-NLS-1$
    }

    /**
     * Why the launch would not be able to build the object's dump, or {@code null} when it can.
     *
     * <p>This is the pre-check for the silent success: EDT's delegate asks the same service and,
     * on a negative answer, logs and launches WITHOUT {@code /Execute}.</p>
     *
     * @param root the resolved external-objects project
     * @return the refusal text, or {@code null}
     */
    private static String dumpRefusalOrNull(ProjectContext.ConfigurationResult root)
    {
        return dumpRefusalOrNull(ExternalObjectDumpSupport.resolveDumpSupport(), root.project());
    }

    /**
     * The same question with the service supplied - the seam the unit tests drive, because the
     * live one is pulled out of EDT's Guice injector and cannot be stood up headlessly. This is
     * the branch that decides whether a launch runs the processor or silently does not, so it is
     * worth testing rather than reading.
     *
     * @param support EDT's dump support, or {@code null} when it could not be resolved
     * @param project the external-objects project
     * @return the refusal text, or {@code null} when the dump can be built
     */
    static String dumpRefusalOrNull(IExternalObjectDumpSupport support, IProject project)
    {
        if (support == null)
        {
            return "Cannot verify that EDT can build the external object's .epf: the " //$NON-NLS-1$
                + "platform-services dump service is unavailable. Without that check the session " //$NON-NLS-1$
                + "could start with the processor silently not running, so the launch is refused " //$NON-NLS-1$
                + "rather than started blind."; //$NON-NLS-1$
        }
        if (!support.isEnabled(project))
        {
            return "External object dump generation is switched OFF for project '" //$NON-NLS-1$
                + project.getName() + "', so EDT would start the session WITHOUT running " //$NON-NLS-1$
                + "the processor (its launch path builds the .epf through that setting and only " //$NON-NLS-1$
                + "logs when it is off). Turn it on in the project's properties, or run the " //$NON-NLS-1$
                + "processor from a session you start yourself. Note build_external_objects is " //$NON-NLS-1$
                + "unaffected by this setting - it dumps directly."; //$NON-NLS-1$
        }
        IStatus validation = support.validateDumpGeneration(project);
        if (validation != null && !validation.isOK())
        {
            return "EDT cannot build the external object's .epf for project '" //$NON-NLS-1$
                + project.getName() + "': " + validation.getMessage(); //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The " Available: a, b, c" tail of a not-found refusal, bounded so a large project does not
     * turn one error into a listing.
     *
     * @param names every external object name in the project
     * @return the suffix, empty when there is nothing to list
     */
    private static String availableSuffix(List<String> names)
    {
        if (names.isEmpty())
        {
            return " The project declares no external objects."; //$NON-NLS-1$
        }
        List<String> sorted = new ArrayList<>(names);
        sorted.sort(String::compareTo);
        StringBuilder sb = new StringBuilder(" Available: "); //$NON-NLS-1$
        int shown = Math.min(MAX_LISTED_OBJECTS, sorted.size());
        for (int i = 0; i < shown; i++)
        {
            if (i > 0)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(sorted.get(i));
        }
        if (sorted.size() > shown)
        {
            sb.append(" and ").append(sorted.size() - shown).append(" more"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append('.').toString();
    }

    private static boolean isBlank(String value)
    {
        return value == null || value.trim().isEmpty();
    }

    /**
     * Overrides whose arguments have been checked, ready to stamp onto a configuration.
     *
     * <p>Exists so the two halves of the work happen at the two different points they belong to:
     * argument validation before any launch machinery, stamping right before the launch.</p>
     */
    public static final class Prepared
    {
        private final LaunchOverrides overrides;

        private final MdObject externalObject;

        /** A ready error JSON when the arguments do not hold up, else {@code null}. */
        public final String errorJson;

        /**
         * Package-private rather than private: the test fragment builds one directly with an
         * already-resolved object, because resolving a real one needs a live workspace while the
         * STAMPING it feeds is pure and worth pinning.
         *
         * @param overrides what the caller asked for
         * @param externalObject the resolved object, or {@code null}
         * @param errorJson the refusal, or {@code null}
         */
        Prepared(LaunchOverrides overrides, MdObject externalObject, String errorJson)
        {
            this.overrides = overrides;
            this.externalObject = externalObject;
            this.errorJson = errorJson;
        }

        /**
         * The Attach refusal, askable as soon as the configuration is resolved.
         *
         * @param config the resolved configuration
         * @param isAttach whether it is an Attach configuration
         * @return a ready error JSON, or {@code null}
         */
        public String attachRefusalOrNull(ILaunchConfiguration config, boolean isAttach)
        {
            String message = overrides.attachRefusalOrNull(config, isAttach);
            return message == null ? null : ToolResult.error(message).toJson();
        }

        /**
         * The name of the object this launch will actually run, or {@code null} when none was
         * requested.
         *
         * <p>Not necessarily what the caller typed: a qualified address resolves to a bare name,
         * and the lookup is case-insensitive. The response echoes THIS, so it names what is
         * running rather than what was asked for.</p>
         *
         * @return the resolved object name, or {@code null}
         */
        public String resolvedExternalObjectName()
        {
            return externalObject == null ? null : externalObject.getName();
        }

        /** Builds the same EDT dump for a client started outside its launch delegate. */
        public java.nio.file.Path buildExternalObjectDump() throws Exception
        {
            if (externalObject == null) { return null; }
            var support = ExternalObjectDumpSupport.resolveDumpSupport();
            var project = ProjectContext.of(overrides.externalObjectProjectName).project();
            if (support == null || project == null || !support.isEnabled(project))
            {
                throw new IllegalStateException("Enable external object dump generation in the external-objects project and retry.");
            }
            var dump = support.getDump(project, externalObject, true, new org.eclipse.core.runtime.NullProgressMonitor());
            if (dump == null)
            {
                throw new IllegalStateException("EDT did not produce the external object dump; run build_external_objects and retry.");
            }
            return dump;
        }

        /**
         * Stamps the overrides onto a working copy of {@code config}.
         *
         * @param config the resolved saved configuration
         * @param isAttach whether {@code config} is an Attach configuration
         * @return the configuration to launch, or an error
         */
        public Applied applyTo(ILaunchConfiguration config, boolean isAttach)
        {
            return overrides.applyTo(config, isAttach, externalObject);
        }

        /**
         * Stamps validated testing attributes into a newly created runtime-client working copy.
         * The caller owns persistence and must first check {@link #errorJson}.
         *
         * @param workingCopy the new configuration, not saved here
         */
        public void applyToWorkingCopy(ILaunchConfigurationWorkingCopy workingCopy)
        {
            overrides.applyToWorkingCopy(workingCopy);
        }
    }

    /** The outcome of {@link Prepared#applyTo}: a configuration to launch, or an error. */
    public static final class Applied
    {
        /** The configuration to launch - the input one, or a stamped working copy. */
        public final ILaunchConfiguration config;

        /** A ready {@code ToolResult.error(...).toJson()}, or {@code null}. */
        public final String errorJson;

        private Applied(ILaunchConfiguration config, String errorJson)
        {
            this.config = config;
            this.errorJson = errorJson;
        }

        static Applied ok(ILaunchConfiguration config)
        {
            return new Applied(config, null);
        }

        static Applied error(String message)
        {
            return new Applied(null, ToolResult.error(message).toJson());
        }
    }

    /** Internal: a resolved external object, or the refusal explaining why there is none. */
    private static final class Resolution
    {
        final MdObject object;

        final String errorJson;

        private Resolution(MdObject object, String errorJson)
        {
            this.object = object;
            this.errorJson = errorJson;
        }

        static Resolution ok(MdObject object)
        {
            return new Resolution(object, null);
        }

        static Resolution error(String errorJson)
        {
            return new Resolution(null, errorJson);
        }
    }
}
