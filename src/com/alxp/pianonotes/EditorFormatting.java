package com.alxp.pianonotes;

import android.text.Editable;
import android.text.Spanned;
import android.text.TextWatcher;
import android.widget.EditText;

import java.util.HashMap;
import java.util.Map;

/** Tracks toolbar choices at the caret and applies them to the next typed characters. */
final class EditorFormatting implements TextWatcher {
    private final EditText body;
    private final Map<String, Boolean> pending = new HashMap<>();
    private final Map<String, Boolean> insertion = new HashMap<>();
    private int caret = -1;

    EditorFormatting(EditText body) {
        this.body = body;
        body.addTextChangedListener(this);
    }

    void reset() {
        caret = -1;
        pending.clear();
        insertion.clear();
    }

    void toggleMark(String type) {
        int a = body.getSelectionStart(), b = body.getSelectionEnd();
        if (a < 0 || b < 0) return;
        Editable text = body.getText();
        if (a != b) {
            pending.clear();
            RichText.toggle(text, type, Math.min(a, b), Math.max(a, b));
            return;
        }
        prepareCaret(a);
        boolean previous = a > 0 && text.charAt(a - 1) != '\n'
                && RichText.covers(text, type, a - 1, a);
        pending.put(type, !pending.getOrDefault(type, previous));
    }

    void setParagraph(String type, boolean alignment) {
        int a = body.getSelectionStart(), b = body.getSelectionEnd();
        if (a < 0 || b < 0) return;
        Editable text = body.getText();
        int start = RichText.lineStart(text, Math.min(a, b));
        int last = a == b ? a : Math.max(a, b) - 1;
        prepareCaret(Math.min(a, b));
        while (start <= last) {
            int end = RichText.lineEnd(text, start);
            if (alignment) {
                paragraphStyle(text, RichText.CENTER, type, start, end);
                paragraphStyle(text, RichText.END, type, start, end);
            } else {
                for (String heading : RichText.HEADINGS) paragraphStyle(text, heading, type, start, end);
                paragraphStyle(text, RichText.QUOTE, type, start, end);
            }
            start = end + 1;
        }
    }

    private void paragraphStyle(Editable text, String style, String chosen, int start, int end) {
        if (start == end) {
            if (style.equals(chosen)) pending.put(style, true);
            else pending.remove(style);
        } else {
            RichText.set(text, style, start, end, style.equals(chosen));
        }
    }

    private void prepareCaret(int position) {
        if (caret != position) pending.clear();
        caret = position;
    }

    @Override public void beforeTextChanged(CharSequence chars, int start, int count, int after) {
        insertion.clear();
        prepareCaret(start);
        if (after == 0 || !(chars instanceof Spanned)) return;
        Spanned text = (Spanned) chars;
        int source = count > 0 ? start : start - 1;
        // At the start of a formatted line inherit the style on the right.
        if (source < 0 || text.charAt(source) == '\n') source = start;
        if (source < text.length() && text.charAt(source) != '\n') {
            for (Object span : text.getSpans(source, source + 1, Object.class)) {
                String type = RichText.typeOf(span);
                if (type != null) insertion.put(type, true);
            }
        }
        insertion.putAll(pending);
    }

    @Override public void onTextChanged(CharSequence chars, int start, int before, int count) {
        if (!(chars instanceof Editable)) return;
        Editable text = (Editable) chars;
        int end = start + count;
        for (int i = start; i < end; i++) {
            if (text.charAt(i) == '\n') { end = i; break; }
        }
        for (Map.Entry<String, Boolean> item : insertion.entrySet()) {
            RichText.set(text, item.getKey(), start, end, item.getValue());
        }
        caret = start + count;
        if (end != caret) pending.clear();
    }

    @Override public void afterTextChanged(Editable text) {}
}
