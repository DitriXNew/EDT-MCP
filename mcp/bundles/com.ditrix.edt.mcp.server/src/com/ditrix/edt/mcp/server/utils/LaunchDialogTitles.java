/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Localized launch question titles and button labels. */
final class LaunchDialogTitles
{
    private LaunchDialogTitles() { }

    /**
     * English title of EDT's launch-delegate "update infobase before launch?"
     * modal ({@code ApplicationUiSupport_Application_update}).
     */
    static final String APPLICATION_UPDATE_TITLE = "Application update"; //$NON-NLS-1$

    /**
     * Russian title of the same modal ({@code messages_ru.properties}:
     * "Обновление приложения"). EDT localizes this dialog title, so both the
     * English and Russian titles must match — an English-only match never fires
     * on a Russian-locale EDT. Kept as a
     * unicode-escaped literal (copied verbatim from EDT's own
     * {@code messages_ru.properties}) so it compiles identically regardless of the
     * source-file encoding the Tycho compiler picks up.
     */
    static final String APPLICATION_UPDATE_TITLE_RU =
        "\u041E\u0431\u043D\u043E\u0432\u043B\u0435\u043D\u0438\u0435 \u043F\u0440\u0438\u043B\u043E\u0436\u0435\u043D\u0438\u044F"; //$NON-NLS-1$

    /**
     * Every shipped localized title of the "Application update" modal. EDT ships
     * only the English and Russian NL variants of
     * {@code com.e1c.g5.dt.applications.ui}, so this set is exhaustive; matching is
     * still an exact, whole-title compare so no unrelated dialog is touched.
     */
    static final Set<String> APPLICATION_UPDATE_TITLES = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(APPLICATION_UPDATE_TITLE, APPLICATION_UPDATE_TITLE_RU)));

    /**
     * English title of the platform's DB-restructure confirmation modal
     * ({@code InfobaseUpdateConfirmDialog}, resource key
     * {@code InfobaseUpdateConfirmDialog_Restructure_data}). It pops during
     * {@code IApplicationManager.update} (the {@code update_database} tool and the
     * pre-launch DB update) whenever the configuration changes the DB structure, lists
     * the structural changes, and blocks the worker thread until "Accept"/"Cancel" is
     * pressed. Its <b>default</b> button is "Accept", so the same default-button press
     * the update modal uses confirms it.
     */
    static final String RESTRUCTURE_TITLE = "Restructure data"; //$NON-NLS-1$

    /**
     * Russian title of the same restructure modal ({@code messages_ru.properties}:
     * "Реорганизация информации"). Verified verbatim from EDT's own
     * {@code com._1c.g5.v8.dt.platform.services.ui} bundle. Kept unicode-escaped
     * (no raw Cyrillic in source) so it compiles identically whatever encoding the Tycho
     * compiler picks.
     */
    static final String RESTRUCTURE_TITLE_RU =
        "\u0420\u0435\u043E\u0440\u0433\u0430\u043D\u0438\u0437\u0430\u0446\u0438\u044F \u0438\u043D\u0444\u043E\u0440\u043C\u0430\u0446\u0438\u0438"; //$NON-NLS-1$

    /**
     * Every shipped localized title of the DB-restructure confirmation modal (English /
     * Russian — the only NL variants EDT ships). Exact whole-title compare, so no
     * unrelated dialog is touched.
     */
    static final Set<String> RESTRUCTURE_TITLES = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(RESTRUCTURE_TITLE, RESTRUCTURE_TITLE_RU)));

    /**
     * English title of the platform's external-changes conflict modal
     * ({@code InfobaseUpdateConflictDialog}, resource key
     * {@code InfobaseUpdateConflictDialog_Infobase_configuration_changes}). It pops during
     * {@code IApplicationManager.update} whenever the infobase configuration was changed
     * WITHOUT EDT (Designer, {@code ibcmd}, a CLI pipeline) since the last EDT interaction,
     * and offers "Import" / "Override" / "Cancel". Unlike the other two modals it has NO
     * safe default: its default button is "Import", which rewrites the caller's PROJECT
     * sources — so this modal is completed by a LABELLED button chosen from the call's
     * {@link ExternalInfobaseChangesPolicy}, never blind.
     */
    static final String CONFLICT_TITLE = "Infobase configuration changes"; //$NON-NLS-1$

    /**
     * Russian title of the same conflict modal ({@code messages_ru.properties}:
     * "Изменения конфигурации информационной базы"), copied verbatim from EDT's own
     * {@code com._1c.g5.v8.dt.platform.services.ui} bundle and kept unicode-escaped (no raw
     * Cyrillic in source) so it compiles identically whatever encoding Tycho picks.
     */
    static final String CONFLICT_TITLE_RU = "\u0418\u0437\u043C\u0435\u043D\u0435\u043D\u0438\u044F " //$NON-NLS-1$
        + "\u043A\u043E\u043D\u0444\u0438\u0433\u0443\u0440\u0430\u0446\u0438\u0438 " //$NON-NLS-1$
        + "\u0438\u043D\u0444\u043E\u0440\u043C\u0430\u0446\u0438\u043E\u043D\u043D\u043E\u0439 " //$NON-NLS-1$
        + "\u0431\u0430\u0437\u044B"; //$NON-NLS-1$

    /**
     * Every shipped localized title of the external-changes conflict modal (English /
     * Russian — the only NL variants EDT ships). Exact whole-title compare.
     */
    static final Set<String> CONFLICT_TITLES = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(CONFLICT_TITLE, CONFLICT_TITLE_RU)));

    private static final String ACTION_SELECTION_TITLE_RU =
        "\u0412\u044B\u0431\u043E\u0440 \u0434\u0435\u0439\u0441\u0442\u0432\u0438\u044F"; //$NON-NLS-1$
    private static final Set<Set<String>> EXCLUSIVE_LOCK_BUTTON_SETS = Set.of(
        Set.of("Cancel", "Retry", "Dynamic update"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Set.of("\u041E\u0442\u043C\u0435\u043D\u0430", //$NON-NLS-1$
            "\u041F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u044C", //$NON-NLS-1$
            "\u041E\u0431\u043D\u043E\u0432\u0438\u0442\u044C \u0434\u0438\u043D\u0430\u043C\u0438\u0447\u0435\u0441\u043A\u0438"), //$NON-NLS-1$
        Set.of("\u0412\u0456\u0434\u043C\u0456\u043D\u0438\u0442\u0438", //$NON-NLS-1$
            "\u041F\u043E\u0432\u0442\u043E\u0440\u0438\u0442\u0438", //$NON-NLS-1$
            "\u041E\u043D\u043E\u0432\u0438\u0442\u0438 \u0434\u0438\u043D\u0430\u043C\u0456\u0447\u043D\u043E")); //$NON-NLS-1$

    /**
     * Localized labels of the conflict modal's "Override" button
     * ({@code InfobaseUpdateConflictDialog_Override}, "\u041F\u0435\u0440\u0435\u0437\u0430\u043F\u0438\u0441\u0430\u0442\u044C") — keep the project
     * configuration and overwrite the externally-changed infobase with it.
     */
    static final Set<String> CONFLICT_OVERRIDE_BUTTONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("Override", //$NON-NLS-1$
            "\u041F\u0435\u0440\u0435\u0437\u0430\u043F\u0438\u0441\u0430\u0442\u044C"))); //$NON-NLS-1$

    /**
     * Localized labels of the conflict modal's "Import" button
     * ({@code InfobaseUpdateConflictDialog_Import}, "\u0418\u043C\u043F\u043E\u0440\u0442\u0438\u0440\u043E\u0432\u0430\u0442\u044C") — pull the external
     * infobase changes into the PROJECT sources.
     */
    static final Set<String> CONFLICT_IMPORT_BUTTONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("Import", //$NON-NLS-1$
            "\u0418\u043C\u043F\u043E\u0440\u0442\u0438\u0440\u043E\u0432\u0430\u0442\u044C"))); //$NON-NLS-1$

    /**
     * English title of EDT's standalone-server port-conflict modal
     * ({@code StandaloneServerUiDialogPortConflictDecisionPrompter_Title}). It pops from
     * {@code StandaloneServerBehaviourDelegate.verifyServerPorts} whenever the standalone
     * server is about to START and one of its configured ports (HTTP gate / debug server /
     * SSH gate) is already bound — most often by an ibsrv left over from a previous EDT
     * session. EVERY MCP operation that starts a standalone server reaches it: the launch
     * tools, and {@code update_database} on a {@code ServerApplication.*} target (its
     * publish starts the server first).
     */
    static final String PORT_CONFLICT_TITLE = "Standalone server port conflict"; //$NON-NLS-1$

    /**
     * Russian title of the same port-conflict modal ({@code messages_ru.properties}:
     * "Конфликт портов автономного сервера"), copied verbatim from EDT's own
     * {@code com.e1c.g5.v8.dt.platform.standaloneserver.wst.ui} bundle and kept
     * unicode-escaped (no raw Cyrillic in source) so it compiles identically whatever
     * encoding Tycho picks.
     */
    static final String PORT_CONFLICT_TITLE_RU =
        "\u041A\u043E\u043D\u0444\u043B\u0438\u043A\u0442 \u043F\u043E\u0440\u0442\u043E\u0432 " //$NON-NLS-1$
            + "\u0430\u0432\u0442\u043E\u043D\u043E\u043C\u043D\u043E\u0433\u043E " //$NON-NLS-1$
            + "\u0441\u0435\u0440\u0432\u0435\u0440\u0430"; //$NON-NLS-1$

    /**
     * Every shipped localized title of the standalone-server port-conflict modal (English /
     * Russian — the only NL variants EDT ships). Exact whole-title compare.
     */
    static final Set<String> PORT_CONFLICT_TITLES = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(PORT_CONFLICT_TITLE, PORT_CONFLICT_TITLE_RU)));

    /**
     * Localized labels of the port-conflict modal's "Cancel" button
     * ({@code StandaloneServerUiDialogPortConflictDecisionPrompter_Button_cancel},
     * "Отменить") — the answer this filter presses. The OTHER button ("Find free port" /
     * "\u041D\u0430\u0439\u0442\u0438 \u0441\u0432\u043E\u0431\u043E\u0434\u043D\u044B\u0439 \u043F\u043E\u0440\u0442") is the dialog's DEFAULT, and it is never pressed blind: it
     * makes EDT pick new ports and REWRITE the server's {@code config.yaml}, changing the
     * address every existing client of that server is bookmarked against. Cancelling writes
     * nothing and turns the hang into a failure the caller can act on.
     */
    static final Set<String> PORT_CONFLICT_CANCEL_BUTTONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("Cancel", //$NON-NLS-1$
            "\u041E\u0442\u043C\u0435\u043D\u0438\u0442\u044C"))); //$NON-NLS-1$

    /**
     * Localized labels of the port-conflict modal's "Find free port" button
     * ({@code StandaloneServerUiDialogPortConflictDecisionPrompter_Button_update}) — the dialog's
     * DEFAULT button. Pressed ONLY for {@link StandaloneServerPortConflictPolicy#REASSIGN}, and
     * even then BY LABEL rather than as "the default button": it makes EDT pick other ports and
     * REWRITE the server configuration, so a build whose button bar this plugin cannot read must
     * fall back to cancelling, never to whatever happens to be default.
     */
    static final Set<String> PORT_CONFLICT_REASSIGN_BUTTONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList("Find free port", //$NON-NLS-1$
            "\u041D\u0430\u0439\u0442\u0438 \u0441\u0432\u043E\u0431\u043E\u0434\u043D\u044B\u0439 \u043F\u043E\u0440\u0442"))); //$NON-NLS-1$

    /**
     * English message-body prefix of EDT's "Debug session already exists" launch
     * modal (status code {@code 1003}, handler {@code DebugSessionCheckStatusHandler}).
     * The full text is "Debug session for project \"{0}\" and application \"{1}\" has
     * already been started.\nShould it be stopped?" — we match only the stable leading
     * prefix so the two interpolated names don't break the comparison.
     */
    static final String DEBUG_SESSION_EXISTS_BODY_PREFIX = "Debug session for project"; //$NON-NLS-1$

    /**
     * Russian message-body prefix of the same modal (decodes to
     * "Сессия отладки для проекта"). Kept unicode-escaped (no raw Cyrillic in
     * source) so it compiles identically whatever encoding the Tycho compiler picks.
     */
    static final String DEBUG_SESSION_EXISTS_BODY_PREFIX_RU =
        "\u0421\u0435\u0441\u0441\u0438\u044F \u043E\u0442\u043B\u0430\u0434\u043A\u0438 " //$NON-NLS-1$
            + "\u0434\u043B\u044F \u043F\u0440\u043E\u0435\u043A\u0442\u0430"; //$NON-NLS-1$

    /**
     * Every shipped localized message-body prefix of the "Debug session already
     * exists" code-1003 modal. The shell TITLE is the generic "Question"/"Вопрос",
     * which would catch every question dialog — so this modal is matched on the
     * BODY prefix instead.
     */
    static final Set<String> DEBUG_SESSION_EXISTS_BODY_PREFIXES = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(
            DEBUG_SESSION_EXISTS_BODY_PREFIX, DEBUG_SESSION_EXISTS_BODY_PREFIX_RU)));

    /**
     * English label of the code-1003 modal's "keep the existing session and start a
     * new one alongside it" button (EDT's {@code Launch_anyway} → LAUNCH_ANYWAY,
     * button index 1). This is the choice that lets a thin CLIENT come up WHILE a
     * standalone-server debug session for the same application is already running
     * (or alongside another client in a race) instead of terminating it. The default
     * button (index 0, {@code Restart_application} → RESTART_APPLICATION) would STOP
     * the existing session — wrong for the "launch client while debug-server is up"
     * scenario.
     */
    static final String DEBUG_SESSION_KEEP_BUTTON = "Keep existing and start new"; //$NON-NLS-1$

    /**
     * Russian label of the same "keep existing and start new" button (decodes to
     * "Сохранить старую и запустить новую"). Kept unicode-escaped (no raw
     * Cyrillic in source) so it compiles identically whatever encoding the Tycho
     * compiler picks. EDT localizes this button label too, so both the English
     * and Russian variants must match.
     */
    static final String DEBUG_SESSION_KEEP_BUTTON_RU =
        "\u0421\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u044c \u0441\u0442\u0430\u0440\u0443\u044e \u0438 \u0437\u0430\u043f\u0443\u0441\u0442\u0438\u0442\u044c \u043d\u043e\u0432\u0443\u044e"; //$NON-NLS-1$

    /**
     * Every shipped localized label of the 1003 "keep existing and start new"
     * (LAUNCH_ANYWAY) button. Matching the button by its label — rather than by a
     * fixed index — keeps the press correct even if EDT reorders the button bar; an
     * exact, whole-label compare so no unrelated button is pressed. If none of these
     * labels is found, the dialog is CANCELLED instead (see
     * {@link ConfirmAction#CANCEL_DIALOG}) — its default button is the destructive
     * "Stop existing and start new" and is never pressed blind.
     */
    static final Set<String> DEBUG_SESSION_KEEP_BUTTONS = Collections.unmodifiableSet(
        new LinkedHashSet<>(Arrays.asList(DEBUG_SESSION_KEEP_BUTTON, DEBUG_SESSION_KEEP_BUTTON_RU)));

    /**
     * Pure decision used by the {@link Display} filter (and by tests): is the
     * given shell title the "Application update" modal we auto-confirm, in any of
     * EDT's shipped locales (English / Russian)?
     */
    static boolean isTargetTitle(String shellTitle)
    {
        return shellTitle != null && APPLICATION_UPDATE_TITLES.contains(shellTitle);
    }

    /** This generic Designer question channel is identifiable only with its complete button set. */
    static boolean isExclusiveLockQuestion(String shellTitle, Map<String, ? extends List<?>> buttons,
        boolean complete)
    {
        return complete
            && ("Action selection".equals(shellTitle) || ACTION_SELECTION_TITLE_RU.equals(shellTitle)) //$NON-NLS-1$
            && buttons != null && EXCLUSIVE_LOCK_BUTTON_SETS.contains(buttons.keySet())
            && buttons.values().stream().allMatch(matches -> matches != null && matches.size() == 1);
    }

    /**
     * Pure decision (and test seam): is the given shell title the DB-restructure
     * confirmation modal ({@link #RESTRUCTURE_TITLES}, "Restructure data" /
     * "Реорганизация информации") that pops during a configuration to DB update when the
     * structure changes? Auto-confirmed via its DEFAULT button ("Accept"), like the
     * "Application update" modal.
     */
    static boolean isRestructureTitle(String shellTitle)
    {
        return shellTitle != null && RESTRUCTURE_TITLES.contains(shellTitle);
    }

    /**
     * Pure decision (and test seam): is the given shell title EDT's standalone-server
     * port-conflict modal ({@link #PORT_CONFLICT_TITLES}, "Standalone server port conflict" /
     * "Конфликт портов автономного сервера")? Raised while the standalone server is being
     * STARTED — which every launch of, and every {@code update_database} against, a
     * {@code ServerApplication.*} target does — and completed here by its Cancel button.
     */
    static boolean isPortConflictTitle(String shellTitle)
    {
        return shellTitle != null && PORT_CONFLICT_TITLES.contains(shellTitle);
    }

    /**
     * Pure decision (and test seam): is the given shell title EDT's external-changes
     * conflict modal ({@link #CONFLICT_TITLES}, "Infobase configuration changes" /
     * "Изменения конфигурации информационной базы")? It pops when the infobase
     * configuration was changed outside EDT (Designer/CLI) since the last EDT
     * interaction. Completed by a LABELLED button chosen from the call's
     * {@link ExternalInfobaseChangesPolicy} — never by the default button, which is
     * "Import" and would rewrite the caller's project sources.
     *
     * @param shellTitle the dialog shell title (may be {@code null})
     * @return {@code true} when the title is the conflict modal's, in either locale
     */
    static boolean isConflictTitle(String shellTitle)
    {
        return shellTitle != null && CONFLICT_TITLES.contains(shellTitle);
    }

    /**
     * Pure decision (and test seam): is the given dialog message BODY the
     * "Debug session already exists" code-1003 modal? The modal's shell title is the
     * generic "Question"/"Вопрос", so it is matched on the localized body PREFIX
     * (the two interpolated project/application names follow it) — never on the
     * generic title, which would catch every question dialog.
     *
     * @param body a dialog message-body string (may be {@code null})
     * @return {@code true} when {@code body} starts with a known 1003 body prefix
     */
    static boolean isDebugSessionExistsBody(String body)
    {
        if (body == null)
        {
            return false;
        }
        for (String prefix : DEBUG_SESSION_EXISTS_BODY_PREFIXES)
        {
            if (body.startsWith(prefix))
            {
                return true;
            }
        }
        return false;
    }
}
