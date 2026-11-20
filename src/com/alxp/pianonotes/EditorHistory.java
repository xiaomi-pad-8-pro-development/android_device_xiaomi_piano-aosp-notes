package com.alxp.pianonotes;

import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;

import java.util.ArrayDeque;

/** Session-local body undo, including formatting-only changes and attachment tokens. */
final class EditorHistory implements TextWatcher {
    private static final int MAX_UNITS = 2_000_000;
    private final EditText body;
    private final Runnable renderAttachments;
    private final EditorFormatting formatting;
    private final ArrayDeque<State> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    private int units;
    private long lastEdit;
    private int nextPosition = -1;
    private boolean inCommand;
    private Runnable changed = () -> {};

    EditorHistory(EditText body, EditorFormatting formatting, Runnable renderAttachments) {
        this.body = body;
        this.formatting = formatting;
        this.renderAttachments = renderAttachments;
        body.addTextChangedListener(this);
    }

    void onHistoryChanged(Runnable callback) {
        changed = callback;
        changed.run();
    }

    boolean canUndo() { return !undo.isEmpty(); }
    boolean canRedo() { return !redo.isEmpty(); }

    void command(Runnable action) {
        if (inCommand) { action.run(); return; }
        State before = new State(body);
        inCommand = true;
        try { action.run(); }
        finally {
            inCommand = false;
            if (!before.sameContent(body)) remember(before);
            nextPosition = -1;
        }
    }

    void restore(boolean forward) {
        ArrayDeque<State> source = forward ? redo : undo;
        if (source.isEmpty()) return;
        State state = source.removeLast();
        units -= state.size();
        ArrayDeque<State> destination = forward ? undo : redo;
        push(destination, new State(body));
        inCommand = true;
        try {
            body.removeTextChangedListener(formatting);
            body.setText(state.text);
            RichText.apply(body.getText(), state.styles);
            renderAttachments.run();
            body.setSelection(state.start, state.end);
        } finally {
            formatting.reset();
            body.addTextChangedListener(formatting);
            inCommand = false;
            nextPosition = -1;
            changed.run();
        }
    }

    private void remember(State state) {
        for (State item : redo) units -= item.size();
        redo.clear();
        push(undo, state);
        changed.run();
    }

    private void push(ArrayDeque<State> stack, State state) {
        stack.addLast(state);
        units += state.size();
        while (units > MAX_UNITS || stack.size() > 80) {
            if (stack.isEmpty()) break;
            units -= stack.removeFirst().size();
        }
    }

    @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {
        if (inCommand) return;
        long now = SystemClock.uptimeMillis();
        boolean consecutive = after == 1 && count == 0 && start == nextPosition && now - lastEdit < 900;
        if (!consecutive) remember(new State(body));
        nextPosition = after == 1 && count == 0 ? start + 1 : -1;
        lastEdit = now;
    }

    @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
    @Override public void afterTextChanged(Editable text) {}

    private static final class State {
        final String text, styles;
        final int start, end;

        State(EditText body) {
            text = body.getText().toString();
            styles = RichText.serialize(body.getText());
            start = Math.max(0, body.getSelectionStart());
            end = Math.max(0, body.getSelectionEnd());
        }

        int size() { return text.length() + styles.length(); }

        boolean sameContent(EditText body) {
            return text.contentEquals(body.getText()) && styles.equals(RichText.serialize(body.getText()));
        }
    }
}
