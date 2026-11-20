package com.alxp.pianonotes;

import android.app.Activity;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;

import com.google.android.material.card.MaterialCardView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Contextual actions for the notes visible in one library view. */
final class LibrarySelection implements ActionMode.Callback {
    enum Action { PIN, UNPIN, MOVE, HIDE, UNHIDE, TRASH, RESTORE, DELETE }

    interface Listener {
        void onAction(Action action, List<Long> ids);
    }

    private final Activity activity;
    private final Listener listener;
    private final Map<NoteStore.NoteSummary, MaterialCardView> cards = new LinkedHashMap<>();
    private final Set<NoteStore.NoteSummary> selected = new LinkedHashSet<>();
    private ActionMode mode;

    LibrarySelection(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
    }

    void add(NoteStore.NoteSummary note, MaterialCardView card, Runnable open) {
        cards.put(note, card);
        card.setCheckable(true);
        card.setOnLongClickListener(v -> {
            if (mode == null) mode = activity.startActionMode(this);
            if (mode != null) toggle(note);
            return true;
        });
        card.setOnClickListener(v -> {
            if (mode == null) open.run();
            else toggle(note);
        });
    }

    void close() {
        if (mode != null) mode.finish();
    }

    private void toggle(NoteStore.NoteSummary note) {
        if (!selected.remove(note)) selected.add(note);
        update();
    }

    private void update() {
        if (selected.isEmpty()) {
            close();
            return;
        }
        cards.forEach((note, card) -> card.setChecked(selected.contains(note)));
        mode.setTitle(selected.size() + " selected");
        mode.invalidate();
    }

    @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) {
        return true;
    }

    @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
        menu.clear();
        menu.add(0, 1, 0, selected.size() == cards.size() ? "Deselect all" : "Select all")
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        if (selected.isEmpty()) return true;
        NoteStore.NoteSummary first = selected.iterator().next();
        if (first.deleted) {
            action(menu, Action.RESTORE, "Restore");
            action(menu, Action.DELETE, "Delete forever");
        } else {
            boolean allPinned = true;
            for (NoteStore.NoteSummary note : selected) allPinned &= note.pinned;
            action(menu, allPinned ? Action.UNPIN : Action.PIN, allPinned ? "Unpin" : "Pin");
            action(menu, Action.MOVE, "Move to folder");
            action(menu, first.hidden ? Action.UNHIDE : Action.HIDE,
                    first.hidden ? "Unhide" : "Hide");
            action(menu, Action.TRASH, "Move to trash");
        }
        return true;
    }

    private void action(Menu menu, Action action, String label) {
        menu.add(0, action.ordinal() + 2, Menu.NONE, label);
    }

    @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
        if (item.getItemId() == 1) {
            if (selected.size() == cards.size()) selected.clear();
            else selected.addAll(cards.keySet());
            update();
            return true;
        }
        List<Long> ids = new ArrayList<>();
        for (NoteStore.NoteSummary note : selected) ids.add(note.id);
        Action action = Action.values()[item.getItemId() - 2];
        close();
        listener.onAction(action, ids);
        return true;
    }

    @Override public void onDestroyActionMode(ActionMode mode) {
        selected.clear();
        for (MaterialCardView card : cards.values()) card.setChecked(false);
        this.mode = null;
    }
}
