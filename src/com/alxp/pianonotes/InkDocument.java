package com.alxp.pianonotes;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.ArrayList;
import java.util.List;

/** Versioned ink container. Legacy arrays always represent one page. */
final class InkDocument {
    static final int MAX_PAGES = 256;
    static final int DEFAULT_PAPER = -1;
    static final int MAX_BOOKMARK_LENGTH = 120;

    static final class Page {
        JSONArray strokes;
        int paper = DEFAULT_PAPER;
        String bookmark = "";
        String background = "";

        Page(JSONArray strokes) { this.strokes = strokes; }
    }

    private InkDocument() {}

    /** Stroke-only view shared by backup validation and the editor's integrity check. */
    static List<JSONArray> read(String json) throws JSONException {
        List<JSONArray> result = new ArrayList<>();
        for (Page page : decode(json)) result.add(page.strokes);
        return result;
    }

    static List<Page> decode(String json) throws JSONException {
        JSONTokener tokener = new JSONTokener(json);
        Object root = tokener.nextValue();
        if (tokener.nextClean() != 0) throw new JSONException("Trailing ink data");
        List<Page> pages = new ArrayList<>();
        if (root instanceof JSONArray) {
            pages.add(new Page((JSONArray) root));
            return pages;
        }
        if (!(root instanceof JSONObject)) throw new JSONException("Invalid ink document");
        JSONObject object = (JSONObject) root;
        if (!"alxp-ink".equals(object.getString("format")) || !(object.get("version") instanceof Number)
                || object.getDouble("version") != 1d)
            throw new JSONException("Unsupported ink document version");
        JSONArray ink = object.getJSONArray("pages");
        if (ink.length() < 1 || ink.length() > MAX_PAGES)
            throw new JSONException("Invalid ink page count");
        JSONArray metadata = object.has("pageSettings") ? object.getJSONArray("pageSettings") : null;
        if (metadata != null && metadata.length() != ink.length())
            throw new JSONException("Page settings count does not match pages");
        for (int i = 0; i < ink.length(); i++) {
            Page page = new Page(ink.getJSONArray(i));
            if (metadata != null) {
                JSONObject settings = metadata.getJSONObject(i);
                if (settings.has("paper")) {
                    Object value = settings.get("paper");
                    if (!(value instanceof Number)) throw new JSONException("Invalid paper");
                    double pattern = ((Number) value).doubleValue();
                    if (pattern != (int) pattern || pattern < 0 || pattern > 3)
                        throw new JSONException("Invalid paper");
                    page.paper = (int) pattern;
                }
                if (settings.has("background")) {
                    Object value = settings.get("background");
                    if (!(value instanceof String) || !validBackground((String) value))
                        throw new JSONException("Invalid background attachment");
                    page.background = (String) value;
                }
                if (settings.has("bookmark")) {
                    Object value = settings.get("bookmark");
                    if (!(value instanceof String) || ((String) value).length() > MAX_BOOKMARK_LENGTH)
                        throw new JSONException("Invalid page bookmark");
                    page.bookmark = (String) value;
                }
            }
            pages.add(page);
        }
        return pages;
    }

    private static boolean validBackground(String name) {
        return name.matches("[0-9a-f]{16}\\.jpg");
    }

    static String write(List<JSONArray> ink) throws JSONException {
        List<Page> pages = new ArrayList<>();
        for (JSONArray strokes : ink) pages.add(new Page(strokes));
        return encode(pages);
    }

    static String encode(List<Page> pages) throws JSONException {
        if (pages.isEmpty() || pages.size() > MAX_PAGES)
            throw new JSONException("Invalid ink page count");
        JSONArray ink = new JSONArray();
        JSONArray metadata = new JSONArray();
        boolean hasSettings = false;
        for (Page page : pages) {
            if (page.strokes == null) throw new JSONException("Missing ink page");
            if (page.paper < DEFAULT_PAPER || page.paper > 3)
                throw new JSONException("Invalid paper");
            if (page.bookmark == null || page.bookmark.length() > MAX_BOOKMARK_LENGTH)
                throw new JSONException("Invalid page bookmark");
            JSONObject settings = new JSONObject();
            if (page.paper != DEFAULT_PAPER) settings.put("paper", page.paper);
            if (!page.bookmark.isEmpty()) settings.put("bookmark", page.bookmark);
            if (!page.background.isEmpty()) {
                if (!validBackground(page.background)) throw new JSONException("Invalid background attachment");
                settings.put("background", page.background);
            }
            hasSettings |= settings.length() != 0;
            metadata.put(settings);
            ink.put(page.strokes);
        }
        if (!hasSettings && pages.size() == 1) return pages.get(0).strokes.toString();
        JSONObject document = new JSONObject().put("format", "alxp-ink").put("version", 1)
                .put("pages", ink);
        if (hasSettings) document.put("pageSettings", metadata);
        return document.toString();
    }
}
