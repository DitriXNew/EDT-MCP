/*
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CLabel;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Observes SWT modal shells; only an explicit press may answer one. */
public class EdtDialogs
{
    private static final String DIALOG_ID = "dialogId";
    private static final String ANSWERABLE = "answerable";
    private static final String DIALOG = "Dialog '";

    private static final EdtDialogs INSTANCE = new EdtDialogs();
    private static final String HUMAN_KEY = EdtDialogs.class.getName() + ".humanOnly";
    private static final String CUTOFF_KEY = EdtDialogs.class.getName() + ".cutoffNanos";
    private static final Object HUMAN_IDENTITY = new Object();
    private static final String HUMAN_REASON = "ask the user to answer it in EDT";
    private static final String ACKNOWLEDGE_REASON = "informational: only OK can be pressed, which closes it";
    private static final long UI_TIMEOUT_MS = 500;
    private final AtomicReference<Display> installing = new AtomicReference<>();
    private final Map<Shell, Entry> entries = new IdentityHashMap<>();
    private final AtomicReference<List<Listed>> snapshot = new AtomicReference<>(List.of());
    private final AtomicReference<Display> installedDisplay = new AtomicReference<>();
    private Runnable filterDisposable;
    private final java.util.function.Supplier<Display> displaySource;
    /** The {@link System#nanoTime()} scale a {@link #answerableUntil} cutoff is on. */
    private final java.util.function.LongSupplier clock;

    public EdtDialogs()
    {
        this(LaunchShells::workbenchDisplayOrNull);
    }

    public EdtDialogs(java.util.function.Supplier<Display> displaySource)
    {
        this(displaySource, System::nanoTime);
    }

    EdtDialogs(java.util.function.Supplier<Display> displaySource, java.util.function.LongSupplier clock)
    {
        this.displaySource = displaySource;
        this.clock = clock;
    }

    private static final class Entry
    {
        final String id = UUID.randomUUID().toString();
        JsonObject data;
        /** The shell's {@link #answerableUntil} cutoff, or {@code null}. */
        Long cutoffNanos;
    }

    /** One published dialog: what is listed, and until when an answer to it still counts. */
    private record Listed(JsonObject data, Long cutoffNanos) {}

    public static EdtDialogs getInstance()
    {
        return INSTANCE;
    }

    /** Called by human-only dialog owners before their shell becomes visible. */
    public static void protect(Shell shell)
    {
        shell.setData(HUMAN_KEY, HUMAN_IDENTITY);
    }

    /**
     * Called by the owner of a dialog whose answer stops counting at a known instant, before its shell
     * becomes visible: the consent prompt, whose verdict is TIMEOUT from its cutoff on. From that instant
     * the dialog leaves the open-dialog list and the notice of every response, and {@code edt_dialog}
     * treats it as closed - also while its close still waits for the UI thread, which can be busy past
     * the cutoff on either of the gate's paths - so nobody is told to answer a prompt that is decided.
     *
     * @param shell the dialog's shell (UI thread)
     * @param cutoffNanos the {@link System#nanoTime()} at which an answer stops counting
     */
    public static void answerableUntil(Shell shell, long cutoffNanos)
    {
        shell.setData(CUTOFF_KEY, Long.valueOf(cutoffNanos));
    }

    public void ensureInstalled()
    {
        Display current = installedDisplay.get();
        if (current != null && !current.isDisposed())
        {
            return;
        }
        Display display = displaySource.get();
        Display pending = installing.get();
        if (pending != null && pending.isDisposed())
        {
            installing.compareAndSet(pending, null);
        }
        if (display == null || display.isDisposed() || !installing.compareAndSet(null, display))
        {
            return;
        }
        try
        {
            var dispatch = BoundedUiCall.dispatch(BoundedUiCall.executorOrNull(display), () -> {
                try
                {
                    install(display);
                }
                finally
                {
                    installing.compareAndSet(display, null);
                }
            }, 50, BoundedUiCall.UiThreadPolicy.RUN_INLINE);
            if (dispatch.outcome() == BoundedUiCall.Outcome.NO_UI
                || dispatch.outcome() == BoundedUiCall.Outcome.SUBMISSION_FAILED)
            {
                installing.compareAndSet(display, null);
            }
        }
        catch (RuntimeException e)
        {
            installing.compareAndSet(display, null);
        }
    }

    Runnable install(Display display)
    {
        if (display.isDisposed() || installedDisplay.get() == display)
        {
            return filterDisposable;
        }
        entries.clear();
        snapshot.set(List.of());
        org.eclipse.swt.widgets.Listener listener = event -> observe(display, event);
        int[] types = {SWT.Show, SWT.Activate, SWT.Hide, SWT.Dispose};
        for (int type : types) { display.addFilter(type, listener); }
        installedDisplay.set(display);
        sweep(display);
        filterDisposable = ListenerDisposables.register(() -> removeFilters(display, () -> {
            for (int type : types) { display.removeFilter(type, listener); }
            installedDisplay.set(null);
            entries.clear();
            snapshot.set(List.of());
        }));
        return filterDisposable;
    }

    /** Dispatches filter removal on its owning display without blocking bundle shutdown. */
    static void removeFilters(Display display, Runnable removal)
    {
        if (display == null || display.isDisposed()) { return; }
        try
        {
            if (Display.getCurrent() == display) { removal.run(); }
            else { display.asyncExec(() -> { if (!display.isDisposed()) { removal.run(); } }); }
        }
        catch (org.eclipse.swt.SWTException e)
        {
            if (!display.isDisposed()) { throw e; }
        }
    }

    private void observe(Display display, Event event)
    {
        if (!(event.widget instanceof Shell))
        {
            return;
        }
        Shell shell = (Shell)event.widget;
        if (event.type == SWT.Hide || event.type == SWT.Dispose)
        {
            entries.remove(shell);
            publish();
            return;
        }
        // Show fires before visibility changes; read once inside the dialog's nested event loop.
        display.asyncExec(() -> capture(shell));
    }

    private void sweep(Display display)
    {
        entries.keySet().removeIf(shell -> !openModal(shell));
        for (Shell shell : display.getShells())
        {
            capture(shell);
        }
        publish();
    }

    private static boolean openModal(Shell shell)
    {
        return !shell.isDisposed() && shell.isVisible() && (shell.getStyle() & SWT.APPLICATION_MODAL) != 0;
    }

    private static boolean answerable(Shell shell, Map<String, List<Button>> buttons, boolean complete)
    {
        return shell.getData(HUMAN_KEY) == null
            && (questionAnswerable(shell, buttons, complete)
                || acknowledgeOnly(buttons, complete) && onlyPassiveControls(shell, 0));
    }

    /**
     * Whether everything under {@code control} only shows text: labels, links, read-only text, push buttons
     * and plain containers. A checkbox, a choice, an editable field or any control of an unknown class makes
     * OK submit a decision, so the dialog is not merely informational.
     */
    static boolean onlyPassiveControls(Control control, int depth)
    {
        if (depth > 6)
        {
            return false;
        }
        for (Control child : ((Composite)control).getChildren())
        {
            if (child.isDisposed())
            {
                continue;
            }
            boolean container = child.getClass() == Composite.class || child.getClass() == Group.class;
            boolean passive = container || child instanceof Label || child instanceof CLabel || child instanceof Link
                || child instanceof Button && (child.getStyle() & SWT.PUSH) != 0
                || child instanceof Text && (child.getStyle() & SWT.READ_ONLY) != 0;
            if (!passive || container && !onlyPassiveControls(child, depth + 1))
            {
                return false;
            }
        }
        return true;
    }

    /** A known EDT question: any of its buttons may be pressed. */
    private static boolean questionAnswerable(Shell shell, Map<String, List<Button>> buttons, boolean complete)
    {
        return LaunchDialogTitles.isTargetTitle(shell.getText())
            || LaunchDialogTitles.isConflictTitle(shell.getText())
            || LaunchDialogTitles.isExclusiveLockQuestion(shell.getText(), buttons, complete);
    }

    /**
     * A message with nothing to decide: its only action is OK (an error dialog's Details toggle aside), so
     * pressing OK only closes it. Such a dialog still blocks EDT until someone does.
     */
    public static boolean acknowledgeOnly(Map<String, ? extends List<?>> buttons, boolean complete)
    {
        if (!complete || buttons == null)
        {
            return false;
        }
        boolean ok = false;
        for (Map.Entry<String, ? extends List<?>> entry : buttons.entrySet())
        {
            if (entry.getValue() == null || entry.getValue().size() != 1)
            {
                return false;
            }
            if (isOkLabel(entry.getKey()))
            {
                ok = true;
            }
            else if (!isDetailsLabel(entry.getKey()))
            {
                return false;
            }
        }
        return ok;
    }

    private static boolean isOkLabel(String label)
    {
        return "OK".equals(label) || IDialogConstants.OK_LABEL.equals(label);
    }

    private static boolean isDetailsLabel(String label)
    {
        return IDialogConstants.SHOW_DETAILS_LABEL.equals(label) || IDialogConstants.HIDE_DETAILS_LABEL.equals(label)
            || "&Details >>".equals(label) || "<< &Details".equals(label);
    }

    private void capture(Shell shell)
    {
        if (!openModal(shell))
        {
            entries.remove(shell);
            publish();
            return;
        }
        Entry entry = entries.computeIfAbsent(shell, ignored -> new Entry());
        JsonObject data = new JsonObject();
        data.addProperty(DIALOG_ID, entry.id);
        var shellSnapshot = com.ditrix.edt.mcp.server.utils.ui.ShellSnapshot.read(shell);
        data.addProperty("title", shellSnapshot.title());
        Map<String, List<Button>> buttons = shellSnapshot.buttons();
        boolean complete = shellSnapshot.complete();
        data.addProperty("message", shellSnapshot.message());
        JsonArray labels = new JsonArray();
        buttons.keySet().forEach(labels::add);
        data.add("buttons", labels);
        boolean allowed = answerable(shell, buttons, complete);
        data.addProperty(ANSWERABLE, allowed);
        if (!allowed)
        {
            data.addProperty("reason", HUMAN_REASON);
        }
        else if (!questionAnswerable(shell, buttons, complete))
        {
            data.addProperty("reason", ACKNOWLEDGE_REASON);
        }
        if (entry.data != null && !entry.data.equals(data))
        {
            entry = new Entry();
            entries.put(shell, entry);
            data.addProperty(DIALOG_ID, entry.id);
        }
        entry.data = data;
        entry.cutoffNanos = shell.getData(CUTOFF_KEY) instanceof Long cutoff ? cutoff : null;
        publish();
    }

    private void publish()
    {
        snapshot.set(entries.values().stream().filter(entry -> entry.data != null)
            .map(entry -> new Listed(entry.data, entry.cutoffNanos))
            .sorted((a, b) -> a.data().get(DIALOG_ID).getAsString()
                .compareTo(b.data().get(DIALOG_ID).getAsString())).toList());
        synchronized (this)
        {
            notifyAll();
        }
    }

    /**
     * @param cutoffNanos a dialog's {@link #answerableUntil} cutoff, or {@code null}
     * @return whether an answer to it no longer counts
     */
    private boolean pastCutoff(Long cutoffNanos)
    {
        return cutoffNanos != null && clock.getAsLong() - cutoffNanos.longValue() >= 0;
    }

    /**
     * @return the published dialogs whose answer still counts, from any thread: one past its
     *         {@link #answerableUntil} cutoff is decided, even while its shell waits to be closed
     */
    private List<JsonObject> undecided()
    {
        return snapshot.get().stream().filter(listed -> !pastCutoff(listed.cutoffNanos())).map(Listed::data).toList();
    }

    public JsonArray cachedDialogs()
    {
        JsonArray result = new JsonArray();
        undecided().forEach(data -> result.add(data.deepCopy()));
        return result;
    }

    public String notice()
    {
        List<JsonObject> current = undecided();
        if (current.isEmpty())
        {
            return null;
        }
        return noticeFor(current);
    }

    /**
     * The notice line for the listed dialogs: names a dialog only the user can answer (a consent
     * dialog, for one) when there is one, and says so, so that the agent asks the user instead of
     * trying {@code edt_dialog}; otherwise names the first dialog.
     *
     * @param dialogs the dialogs as {@link #cachedDialogs()} lists them, at least one
     * @return the notice line
     */
    static String noticeFor(List<JsonObject> dialogs)
    {
        JsonObject dialog = dialogs.stream().filter(d -> !answerableEntry(d)).findFirst().orElse(dialogs.get(0));
        String title = dialog.get("title").getAsString();
        title = title.replace('\r', ' ').replace('\n', ' ');
        String quoted = "EDT dialog open: \"" + title.substring(0, Math.min(title.length(), 160)) + "\"";
        if (!answerableEntry(dialog))
        {
            return quoted + " - only the user can answer it in EDT; ask them. Details: edt_dialog action=list.";
        }
        return quoted + ". Call edt_dialog with action=list.";
    }

    private static boolean answerableEntry(JsonObject dialog)
    {
        return !dialog.has(ANSWERABLE) || dialog.get(ANSWERABLE).getAsBoolean();
    }

    public String list()
    {
        ensureInstalled();
        Display display = displaySource.get();
        return onUi(BoundedUiCall.executorOrNull(display), active -> {
            sweep(display);
            return ToolResult.success().put("dialogs", cachedDialogs()).toJson();
        }, UI_TIMEOUT_MS);
    }

    public String press(String dialogId, String label)
    {
        AtomicBoolean committing = new AtomicBoolean();
        String result = onUi(BoundedUiCall.executorOrNull(displaySource.get()),
            active -> pressOnUi(dialogId, label, active, committing), UI_TIMEOUT_MS);
        return committing.get() ? MutationMarkers.markErrorWithUnknownMutationOutcome(result) : result;
    }

    private String pressOnUi(String dialogId, String label, java.util.function.BooleanSupplier active,
        AtomicBoolean committing)
    {
        Shell shell = entries.entrySet().stream().filter(e -> e.getValue().id.equals(dialogId))
            .map(Map.Entry::getKey).findFirst().orElse(null);
        // Past its cutoff the dialog's question is decided and its close is queued: it has closed.
        if (shell == null || !openModal(shell) || pastCutoff(entries.get(shell).cutoffNanos))
        {
            return ToolResult.error(DIALOG + dialogId
                + "' has closed or been replaced. Call edt_dialog with action=list again.").toJson();
        }
        capture(shell);
        if (!dialogId.equals(entries.get(shell).id))
        {
            return ToolResult.error(DIALOG + dialogId
                + "' has changed or been replaced. Call edt_dialog with action=list again.").toJson();
        }
        Map<String, List<Button>> buttons = new LinkedHashMap<>();
        boolean complete = com.ditrix.edt.mcp.server.utils.ui.ShellSnapshot.readControls(shell, 0, new int[] {500}, new StringBuilder(), buttons);
        if (!answerable(shell, buttons, complete))
        {
            return ToolResult.error(DIALOG + dialogId + "': " + HUMAN_REASON + ".").toJson();
        }
        if (!questionAnswerable(shell, buttons, complete) && !isOkLabel(label))
        {
            return ToolResult.error(DIALOG + dialogId + "' is informational: only OK can be pressed. "
                + "Its message is in edt_dialog action=list.").toJson();
        }
        List<Button> matches = buttons.get(label);
        if (matches == null || matches.size() != 1 || !matches.get(0).isEnabled()
            || !matches.get(0).isVisible())
        {
            return ToolResult.error("Cannot press button '" + label + "'. Available labels: "
                + buttons.keySet() + ". Call edt_dialog with action=list and use an exact enabled label.").toJson();
        }
        committing.set(true);
        if (!active.getAsBoolean())
        {
            return ToolResult.error("EDT UI deadline elapsed; list again before pressing.").toJson();
        }
        entries.remove(shell);
        publish();
        Event event = new Event();
        event.widget = matches.get(0);
        matches.get(0).notifyListeners(SWT.Selection, event);
        return ToolResult.success().put(DIALOG_ID, dialogId).put("button", label)
            .put("message", "Button pressed; list again to inspect any subsequent dialog.").toJson();
    }

    static String onUi(BoundedUiCall.UiExecutor executor, BoundedUiCall.Operation<String> work,
        long timeoutMs)
    {
        if (executor == null)
        {
            return ToolResult.error("EDT UI is unavailable. Open EDT and call edt_dialog again.").toJson();
        }
        try
        {
            return BoundedUiCall.call(executor, active -> active.getAsBoolean() ? work.run(active)
                : ToolResult.error("EDT UI deadline elapsed; list again before pressing.").toJson(), timeoutMs);
        }
        catch (Exception e)
        {
            return ToolResult.error("EDT UI did not complete edt_dialog: " + e.getClass().getSimpleName()
                + ". Check EDT and call edt_dialog with action=list before retrying.").toJson();
        }
    }

    /** Waits only on cached events, and only when the caller observed an out-of-date application. */
    public synchronized JsonArray awaitDialogs(boolean watch, long timeoutMs)
    {
        if (!watch)
        {
            return new JsonArray();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        boolean waiting = true;
        while (waiting && undecided().isEmpty())
        {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0)
            {
                waiting = false;
            }
            else
            {
                try
                {
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    waiting = false;
                }
            }
        }
        return cachedDialogs();
    }
}
