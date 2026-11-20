package com.alxp.pianonotes;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Region;
import android.view.MotionEvent;
import android.view.View;

import com.google.android.material.color.MaterialColors;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/**
 * A handwriting page with the Xiaomi Notes tools: seven pens with their own
 * look, stroke and pixel erasers, lasso select-and-move, a ruler for straight
 * lines, an eyedropper and undo/redo.
 */
final class InkView extends View {
    static final float PAGE_WIDTH = 1000f;
    static final float PAGE_HEIGHT = 1414f;
    private static final int MAX_HISTORY = 50;

    enum Pen { BALLPOINT, FOUNTAIN, PENCIL, MARKER, HIGHLIGHTER, WATERCOLOR, CRAYON }

    enum Mode { DRAW, STROKE_ERASER, PIXEL_ERASER, LASSO, EYEDROPPER }

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Stroke> strokes = new ArrayList<>();
    private final List<InkDocument.Page> pages = new ArrayList<>(
            java.util.Collections.singletonList(new InkDocument.Page(new JSONArray())));
    private int pageIndex;
    private Runnable pageStateListener;

    void setPageStateListener(Runnable listener) {
        pageStateListener = listener;
        if (listener != null) listener.run();
    }

    int pageCount() { return pages.size(); }
    int currentPage() { return pageIndex; }

    void showPage(int index) {
        if (index < 0 || index >= pages.size() || index == pageIndex) return;
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        serialize();
        pageIndex = index;
        loadPage();
        clearSelection();
        fitPage();
        if (pageStateListener != null) pageStateListener.run();
    }

    void addPage() {
        if (pages.size() >= InkDocument.MAX_PAGES) return;
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        snapshot();
        InkDocument.Page page = new InkDocument.Page(new JSONArray());
        page.paper = pages.get(pageIndex).paper;
        pages.add(page);
        pageIndex = pages.size() - 1;
        loadPage();
        clearSelection();
        fitPage();
        changed();
    }

    void duplicatePage() {
        if (pages.size() >= InkDocument.MAX_PAGES) return;
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        snapshot();
        try {
            InkDocument.Page original = pages.get(pageIndex);
            InkDocument.Page copy = new InkDocument.Page(new JSONArray(original.strokes.toString()));
            copy.paper = original.paper;
            copy.bookmark = original.bookmark;
            copy.background = original.background;
            pages.add(pageIndex + 1, copy);
        } catch (JSONException e) { throw new IllegalStateException(e); }
        pageIndex++;
        loadPage();
        clearSelection();
        fitPage();
        changed();
    }

    void deletePage() {
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        snapshot();
        pages.remove(pageIndex);
        if (pages.isEmpty()) {
            pages.add(new InkDocument.Page(new JSONArray()));
        }
        pageIndex = Math.min(pageIndex, pages.size() - 1);
        loadPage();
        clearSelection();
        fitPage();
        changed();
    }

    boolean importPages(List<String> backgrounds) {
        boolean replace = pages.size() == 1 && !hasInk();
        if (backgrounds.isEmpty() || pages.size() - (replace ? 1 : 0) + backgrounds.size()
                > InkDocument.MAX_PAGES) return false;
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        snapshot();
        int first = replace ? 0 : pageIndex + 1;
        if (replace) pages.clear();
        int next = first;
        for (String name : backgrounds) {
            InkDocument.Page page = new InkDocument.Page(new JSONArray());
            page.background = name;
            page.paper = 0;
            pages.add(next++, page);
        }
        pageIndex = first;
        loadPage();
        clearSelection();
        fitPage();
        changed();
        return true;
    }

    void movePage(int destination) {
        if (destination < 0 || destination >= pages.size() || destination == pageIndex) return;
        if (activePointerId != MotionEvent.INVALID_POINTER_ID) end();
        snapshot();
        InkDocument.Page page = pages.remove(pageIndex);
        pages.add(destination, page);
        pageIndex = destination;
        changed();
    }

    private void loadPage() {
        strokes.clear();
        active = null;
        JSONArray array = pages.get(pageIndex).strokes;
        try {
            for (int i = 0; i < array.length(); i++) strokes.add(Stroke.fromJson(array.get(i)));
        } catch (JSONException e) { throw new IllegalStateException("Invalid ink page", e); }
    }
    private static final class History {
        final String document;
        final int page;
        History(String document, int page) { this.document = document; this.page = page; }
    }
    private final List<History> undo = new ArrayList<>();
    private final List<History> redo = new ArrayList<>();
    private final Runnable onChanged;
    private final int pageColor;
    private final int themeInk;

    private Pen pen = Pen.BALLPOINT;
    private int color;
    private float width = 4f;
    private int alpha = 255;
    private Mode mode = Mode.DRAW;
    private float eraserRadius = 22f;
    private boolean ruler;
    private float zoom = 1f, panX, panY;
    private boolean navigating;
    private float navSpan, navX, navY;

    void fitPage() {
        zoom = 1f;
        panX = panY = 0;
        invalidate();
    }

    private float rulerX = PAGE_WIDTH / 2f, rulerY = PAGE_HEIGHT / 2f;
    private float rulerAngle;
    private boolean movingRuler;
    private float rulerGrabX, rulerGrabY, rulerGestureAngle, rulerStartAngle;
    private boolean rotatingRuler;
    private boolean rulerStroke;
    private boolean stylusOnly;
    private boolean autoPenInput;
    private boolean stylusDetected;
    private boolean barrelEraser;
    private boolean pressureEnabled = true;
    void setPressureEnabled(boolean enabled) { pressureEnabled = enabled; }
    private Runnable penSettingsAction, penColorAction;

    void setPenActions(Runnable settings, Runnable color) {
        penSettingsAction = settings;
        penColorAction = color;
    }

    boolean handleStylusKey(android.view.KeyEvent event) {
        int code = event.getKeyCode();
        if (code != 194 && code != 195) return false;
        // AOSP may omit Xiaomi settings; use local tool/color defaults in that case.
        String setting = code == 194 ? "stylus_pinch_status" : "stylus_double_click_status";
        int action = android.provider.Settings.System.getInt(
                getContext().getContentResolver(), setting, code == 194 ? 4 : 3);
        Runnable callback = action == 4 ? penSettingsAction : action == 3 ? penColorAction : null;
        if (callback == null) return false;
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0)
            callback.run();
        return true;
    }
    private int defaultPaper;

    void setDefaultPaper(int pattern) {
        defaultPaper = pattern;
        invalidate();
    }

    int paperPattern(int index) {
        int pattern = pages.get(index).paper;
        return pattern == InkDocument.DEFAULT_PAPER ? defaultPaper : pattern;
    }

    void setPaperPattern(int pattern) {
        if (pattern == paperPattern(pageIndex)) return;
        snapshot();
        pages.get(pageIndex).paper = pattern;
        changed();
    }

    String bookmark(int index) {
        return pages.get(index).bookmark;
    }

    void setBookmark(String name) {
        String value = name.trim();
        if (pages.get(pageIndex).bookmark.equals(value)) return;
        snapshot();
        pages.get(pageIndex).bookmark = value;
        changed();
    }

    void setInputMode(int mode) {
        stylusOnly = mode == 1;
        autoPenInput = mode == 2;
    }

    private IntConsumer onColorPicked;

    private Stroke active;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private int activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
    private boolean erasingGesture;
    private boolean changedInGesture;

    private Path lasso;
    private final List<Stroke> selection = new ArrayList<>();
    private RectF selectionBounds;
    // A drawing owns its vector clipboard. Locked note contents never enter the system clipboard.
    private final List<Stroke> clipboard = new ArrayList<>();
    private float dragX;
    private float dragY;
    private boolean dragging;

    InkView(Activity context, Runnable onChanged) {
        super(context);
        this.onChanged = onChanged;
        setBackgroundColor(MaterialColors.getColor(context,
                com.google.android.material.R.attr.colorSurfaceContainer, Color.LTGRAY));
        pageColor = MaterialColors.getColor(context,
                com.google.android.material.R.attr.colorSurface, Color.WHITE);
        themeInk = MaterialColors.getColor(context,
                com.google.android.material.R.attr.colorOnSurface, Color.DKGRAY);
        color = themeInk;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    // --- Tool state -----------------------------------------------------------

    void setPen(Pen pen, int color, float width, int alpha) {
        this.pen = pen;
        this.color = color;
        this.width = width;
        this.alpha = alpha;
        setMode(Mode.DRAW);
    }

    void setMode(Mode mode) {
        this.mode = mode;
        if (mode != Mode.LASSO) clearSelection();
        invalidate();
    }

    Mode mode() {
        return mode;
    }

    void setEraserRadius(float radius) {
        eraserRadius = radius;
    }

    void setRuler(boolean on) {
        ruler = on;
        movingRuler = false;
        rotatingRuler = false;
        invalidate();
    }

    boolean ruler() {
        return ruler;
    }

    /** The next tap on the page reports the colour under it. */
    void pickColor(IntConsumer listener) {
        onColorPicked = listener;
        setMode(Mode.EYEDROPPER);
    }

    boolean hasSelection() {
        return !selection.isEmpty();
    }

    boolean hasCopiedInk() { return !clipboard.isEmpty(); }

    void copySelection(boolean cut) {
        if (selection.isEmpty()) return;
        clipboard.clear();
        for (Stroke stroke : selection) clipboard.add(stroke.copy());
        if (cut) deleteSelection();
    }

    void pasteSelection() {
        if (clipboard.isEmpty()) return;
        snapshot();
        clearSelection();
        for (Stroke original : clipboard) {
            Stroke stroke = original.copy();
            strokes.add(stroke);
            selection.add(stroke);
            if (selectionBounds == null) selectionBounds = stroke.bounds();
            else selectionBounds.union(stroke.bounds());
        }
        moveSelection(24, 24);
        changed();
    }

    private void moveSelection(float dx, float dy) {
        // Move as a group so dragging against the paper edge cannot distort the strokes.
        dx = Math.max(Math.min(0, -selectionBounds.left),
                Math.min(dx, Math.max(0, PAGE_WIDTH - selectionBounds.right)));
        dy = Math.max(Math.min(0, -selectionBounds.top),
                Math.min(dy, Math.max(0, PAGE_HEIGHT - selectionBounds.bottom)));
        for (Stroke stroke : selection) stroke.offset(dx, dy);
        selectionBounds.offset(dx, dy);
    }

    void deleteSelection() {
        if (selection.isEmpty()) return;
        snapshot();
        strokes.removeAll(selection);
        clearSelection();
        changed();
    }

    void recolorSelection(int newColor) {
        if (selection.isEmpty()) return;
        snapshot();
        for (Stroke stroke : selection) stroke.color = newColor;
        changed();
    }

    private void clearSelection() {
        selection.clear();
        selectionBounds = null;
        lasso = null;
    }

    // --- Drawing --------------------------------------------------------------

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float scale = pageScale();
        canvas.save();
        canvas.translate(pageLeft(), pageTop());
        canvas.scale(scale, scale);
        drawPage(canvas);
        if (ruler) drawRuler(canvas);
        if (lasso != null || selectionBounds != null) {
            paint.reset();
            paint.setAntiAlias(true);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f / scale);
            paint.setColor(MaterialColors.getColor(this,
                    androidx.appcompat.R.attr.colorPrimary, Color.BLUE));
            paint.setPathEffect(new DashPathEffect(new float[]{12f / scale, 8f / scale}, 0));
            if (lasso != null) canvas.drawPath(lasso, paint);
            if (selectionBounds != null) canvas.drawRect(selectionBounds, paint);
            paint.setPathEffect(null);
        }
        canvas.restore();
    }

    private void drawRuler(Canvas canvas) {
        canvas.save();
        canvas.translate(rulerX, rulerY);
        canvas.rotate((float) Math.toDegrees(rulerAngle));
        paint.reset();
        paint.setAntiAlias(true);
        paint.setColor(0x99b8c9da);
        canvas.drawRoundRect(-400, 0, 400, 80, 8, 8, paint);
        paint.setColor(themeInk);
        paint.setStrokeWidth(1.5f);
        paint.setTextSize(18);
        for (int i = 0; i <= 80; i++) {
            float x = -400 + i * 10;
            canvas.drawLine(x, 0, x, i % 10 == 0 ? 30 : i % 5 == 0 ? 22 : 12, paint);
            if (i % 10 == 0) canvas.drawText(Integer.toString(i / 10), x + 3, 52, paint);
        }
        float degrees = (float) Math.toDegrees(rulerAngle) % 360f;
        if (degrees < 0) degrees += 360f;
        paint.setTextSize(16);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(Math.round(degrees) + "°", 0, 72, paint);
        canvas.restore();
    }

    /** Renders document content without ruler or selection overlays. */
    void drawDocument(Canvas canvas) {
        drawPage(canvas);
    }

    void drawDocumentPage(Canvas canvas, int index) {
        if (index == pageIndex) {
            drawPage(canvas);
            return;
        }
        drawPaper(canvas, index);
        JSONArray page = pages.get(index).strokes;
        try {
            for (int i = 0; i < page.length(); i++) drawStroke(canvas, Stroke.fromJson(page.get(i)));
        } catch (JSONException e) {
            throw new IllegalStateException("Invalid ink page", e);
        }
    }

    private void drawPage(Canvas canvas) {
        drawPaper(canvas, pageIndex);
        for (Stroke stroke : strokes) drawStroke(canvas, stroke);
        if (active != null) drawStroke(canvas, active);
    }

    private final android.util.LruCache<String, android.graphics.Bitmap> backgroundCache =
            new android.util.LruCache<String, android.graphics.Bitmap>(16 * 1024 * 1024) {
                @Override protected int sizeOf(String key, android.graphics.Bitmap image) {
                    return image.getByteCount();
                }
            };

    private void drawPaper(Canvas canvas, int index) {
        int paperPattern = paperPattern(index);
        paint.reset();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(pageColor);
        canvas.drawRect(0, 0, PAGE_WIDTH, PAGE_HEIGHT, paint);
        String name = pages.get(index).background;
        if (!name.isEmpty()) {
            android.graphics.Bitmap image = backgroundCache.get(name);
            if (image == null) {
                image = InkPdf.readBackground(Attachments.file(getContext(), name));
                if (image != null) backgroundCache.put(name, image);
            }
            if (image != null) {
                paint.setFilterBitmap(true);
                canvas.drawBitmap(image, null, new RectF(0, 0, PAGE_WIDTH, PAGE_HEIGHT), paint);
            } else {
                paint.setColor(themeInk);
                paint.setTextSize(24);
                canvas.drawText("PDF page image unavailable", 24, 48, paint);
            }
        }
        if (paperPattern != 0) {
            paint.setColor(themeInk);
            paint.setAlpha(35);
            paint.setStrokeWidth(1);
            for (float y = 40; y < PAGE_HEIGHT; y += 40) {
                if (paperPattern == 3) {
                    for (float x = 40; x < PAGE_WIDTH; x += 40)
                        canvas.drawCircle(x, y, 1.8f, paint);
                } else canvas.drawLine(0, y, PAGE_WIDTH, y, paint);
            }
            if (paperPattern == 2) {
                for (float x = 40; x < PAGE_WIDTH; x += 40)
                    canvas.drawLine(x, 0, x, PAGE_HEIGHT, paint);
            }
        }
    }

    private void drawStroke(Canvas canvas, Stroke stroke) {
        int n = stroke.points.size();
        if (n == 0) return;
        paint.reset();
        paint.setAntiAlias(true);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        int ink = stroke.color == 0 ? themeInk : stroke.color;
        paint.setColor(ink);
        float w = stroke.width;
        switch (stroke.pen) {
            case BALLPOINT:
            case FOUNTAIN:
                drawPressureStroke(canvas, stroke, ink, stroke.alpha,
                        stroke.pen == Pen.FOUNTAIN ? 1.4f : 0.3f);
                return;
            case PENCIL:
                paint.setAlpha(Math.min(stroke.alpha, 200));
                paint.setStrokeWidth(Math.max(1f, w * 0.8f));
                break;
            case MARKER:
                paint.setAlpha(Math.min(stroke.alpha, 235));
                paint.setStrokeWidth(w * 1.6f);
                paint.setStrokeCap(Paint.Cap.SQUARE);
                break;
            case HIGHLIGHTER:
                paint.setAlpha(Math.min(stroke.alpha, 90));
                paint.setStrokeWidth(w * 4f);
                paint.setStrokeCap(Paint.Cap.BUTT);
                break;
            case WATERCOLOR:
                paint.setAlpha(Math.min(stroke.alpha, 70));
                paint.setStrokeWidth(w * 3f);
                paint.setMaskFilter(new BlurMaskFilter(w * 1.2f, BlurMaskFilter.Blur.NORMAL));
                break;
            case CRAYON:
                paint.setAlpha(Math.min(stroke.alpha, 220));
                paint.setStrokeWidth(w * 1.8f);
                paint.setPathEffect(new DashPathEffect(new float[]{w * 0.6f, w * 0.25f}, 0));
                break;
        }
        paint.setStyle(Paint.Style.STROKE);
        // One path per stroke, so see-through pens do not darken where they overlap themselves.
        canvas.drawPath(stroke.path(), paint);
    }

    private void drawPressureStroke(Canvas canvas, Stroke stroke, int ink, int strokeAlpha,
            float pressureWeight) {
        if (!stroke.pressureEnabled) pressureWeight = 0;
        paint.setColor(ink);
        paint.setAlpha(strokeAlpha);
        paint.setStyle(Paint.Style.STROKE);
        List<float[]> p = stroke.points;
        if (p.size() == 1) {
            paint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(p.get(0)[0], p.get(0)[1], stroke.width / 2f, paint);
            return;
        }
        for (int i = 1; i < p.size(); i++) {
            float pressure = Math.max(0.05f, Math.min(1.5f, p.get(i)[2]));
            float factor = 1f - pressureWeight / 2f + pressureWeight * pressure;
            paint.setStrokeWidth(Math.max(0.8f, stroke.width * factor));
            canvas.drawLine(p.get(i - 1)[0], p.get(i - 1)[1], p.get(i)[0], p.get(i)[1], paint);
        }
    }

    // --- Touch ----------------------------------------------------------------

    @Override public boolean onHoverEvent(MotionEvent event) {
        int tool = event.getToolType(0);
        if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER)
            stylusDetected = true;
        return super.onHoverEvent(event);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        int incomingTool = event.getToolType(index);
        if (!movingRuler && event.getPointerCount() == 2
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER
                && event.getToolType(1) == MotionEvent.TOOL_TYPE_FINGER
                && (activePointerId == MotionEvent.INVALID_POINTER_ID
                    || activeToolType == MotionEvent.TOOL_TYPE_FINGER)) {
            float cx = (event.getX(0) + event.getX(1)) / 2f;
            float cy = (event.getY(0) + event.getY(1)) / 2f;
            float span = (float) Math.hypot(event.getX(1) - event.getX(0),
                    event.getY(1) - event.getY(0));
            if (!navigating) {
                boolean ownsSnapshot = active != null || erasingGesture || dragging;
                if (ownsSnapshot && !undo.isEmpty()) load(undo.remove(undo.size() - 1));
                active = null;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
                erasingGesture = false;
                changedInGesture = false;
                dragging = false;
                clearSelection();
                lasso = null;
                navigating = true;
                invalidate();
            } else if (action == MotionEvent.ACTION_MOVE && navSpan > 0) {
                float oldScale = pageScale();
                float px = (navX - pageLeft()) / oldScale;
                float py = (navY - pageTop()) / oldScale;
                zoom = Math.max(1f, Math.min(6f, zoom * span / navSpan));
                panX += cx - (pageLeft() + px * pageScale());
                panY += cy - (pageTop() + py * pageScale());
                constrainViewport();
                invalidate();
            }
            navX = cx; navY = cy; navSpan = span;
            if (action == MotionEvent.ACTION_POINTER_UP) navigating = false;
            return true;
        }
        if (navigating) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                navigating = false;
            return true;
        }

        if (incomingTool == MotionEvent.TOOL_TYPE_STYLUS
                || incomingTool == MotionEvent.TOOL_TYPE_ERASER) stylusDetected = true;
        if (movingRuler && action == MotionEvent.ACTION_POINTER_DOWN
                && (incomingTool == MotionEvent.TOOL_TYPE_STYLUS
                || incomingTool == MotionEvent.TOOL_TYPE_ERASER)) {
            movingRuler = false;
            rotatingRuler = false;
        }
        boolean penDrawing = activePointerId != MotionEvent.INVALID_POINTER_ID
                && (activeToolType == MotionEvent.TOOL_TYPE_STYLUS
                || activeToolType == MotionEvent.TOOL_TYPE_ERASER);
        if (ruler && !penDrawing
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
            float x = toPageX(event.getX(0)), y = toPageY(event.getY(0));
            float dx = x - rulerX, dy = y - rulerY;
            float localX = (float) (dx * Math.cos(rulerAngle) + dy * Math.sin(rulerAngle));
            float localY = (float) (-dx * Math.sin(rulerAngle) + dy * Math.cos(rulerAngle));
            if (action == MotionEvent.ACTION_DOWN) {
                movingRuler = Math.abs(localX) <= 400 && localY >= 0 && localY <= 80;
                rulerGrabX = x - rulerX;
                rulerGrabY = y - rulerY;
                rotatingRuler = false;
            }
            if (movingRuler) {
                if (action == MotionEvent.ACTION_POINTER_UP) {
                    int remaining = index == 0 ? 1 : 0;
                    rulerGrabX = toPageX(event.getX(remaining)) - rulerX;
                    rulerGrabY = toPageY(event.getY(remaining)) - rulerY;
                    rotatingRuler = false;
                    invalidate();
                    return true;
                }
                if (event.getPointerCount() >= 2) {
                    float angle = (float) Math.atan2(event.getY(1) - event.getY(0),
                            event.getX(1) - event.getX(0));
                    if (!rotatingRuler) {
                        rulerGestureAngle = angle;
                        rulerStartAngle = rulerAngle;
                        rotatingRuler = true;
                    }
                    rulerAngle = rulerStartAngle + angle - rulerGestureAngle;
                } else if (action == MotionEvent.ACTION_MOVE) {
                    if (rotatingRuler) {
                        rulerGrabX = x - rulerX;
                        rulerGrabY = y - rulerY;
                        rotatingRuler = false;
                    }
                    rulerX = Math.max(0, Math.min(PAGE_WIDTH, x - rulerGrabX));
                    rulerY = Math.max(0, Math.min(PAGE_HEIGHT - 80, y - rulerGrabY));
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                    movingRuler = false;
                invalidate();
                return true;
            }
        }

        if (action == MotionEvent.ACTION_DOWN) {
            if (!insidePage(event.getX(0), event.getY(0))) return false;
            if (!(stylusOnly || (autoPenInput && stylusDetected))
                    || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER)
                begin(event, 0);
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            int toolType = event.getToolType(index);
            // A stylus that lands while a palm or finger is down takes over.
            if ((activeToolType == MotionEvent.TOOL_TYPE_FINGER
                    || activePointerId == MotionEvent.INVALID_POINTER_ID)
                    && (toolType == MotionEvent.TOOL_TYPE_STYLUS
                    || toolType == MotionEvent.TOOL_TYPE_ERASER)
                    && insidePage(event.getX(index), event.getY(index))) {
                if (active != null && !active.points.isEmpty()) {
                    if (autoPenInput) {
                        // The first pen contact identifies the preceding finger ink as palm input.
                        active = null;
                        if (!undo.isEmpty()) undo.remove(undo.size() - 1);
                    } else {
                        strokes.add(active);
                        changed();
                    }
                }
                begin(event, index);
            }
            return true;
        }
        int pointer = event.findPointerIndex(activePointerId);
        if (action == MotionEvent.ACTION_MOVE && pointer >= 0) {
            for (int h = 0; h < event.getHistorySize(); h++) {
                move(event.getHistoricalX(pointer, h), event.getHistoricalY(pointer, h),
                        event.getHistoricalPressure(pointer, h));
            }
            move(event.getX(pointer), event.getY(pointer), event.getPressure(pointer));
            invalidate();
            return true;
        }
        if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
                || action == MotionEvent.ACTION_CANCEL)
                && (action == MotionEvent.ACTION_CANCEL
                || event.getPointerId(index) == activePointerId)) {
            end();
            return true;
        }
        return true;
    }

    private Mode gestureMode(int toolType) {
        if (toolType == MotionEvent.TOOL_TYPE_ERASER || barrelEraser)
            return Mode.STROKE_ERASER;
        return mode;
    }

    private void begin(MotionEvent event, int index) {
        activePointerId = event.getPointerId(index);
        activeToolType = event.getToolType(index);
        barrelEraser = activeToolType == MotionEvent.TOOL_TYPE_STYLUS
                && (event.getButtonState() & MotionEvent.BUTTON_STYLUS_PRIMARY) != 0;
        float x = toPageX(event.getX(index));
        float y = toPageY(event.getY(index));
        Mode gesture = gestureMode(activeToolType);
        erasingGesture = gesture == Mode.STROKE_ERASER || gesture == Mode.PIXEL_ERASER;
        changedInGesture = false;
        active = null;
        if (gesture == Mode.EYEDROPPER) {
            int picked = colorAt(x, y);
            if (onColorPicked != null) onColorPicked.accept(picked);
            onColorPicked = null;
            mode = Mode.DRAW;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            return;
        }
        if (gesture == Mode.LASSO) {
            if (selectionBounds != null && selectionBounds.contains(x, y)) {
                snapshot();
                dragging = true;
                dragX = x;
                dragY = y;
            } else {
                clearSelection();
                lasso = new Path();
                lasso.moveTo(x, y);
            }
            invalidate();
            return;
        }
        if (erasingGesture) {
            snapshot();
            erase(x, y, gesture);
            invalidate();
            return;
        }
        snapshot();
        active = new Stroke(pen, color, width, alpha);
        active.pressureEnabled = pressureEnabled;
        float dx = x - rulerX, dy = y - rulerY;
        float along = (float) (dx * Math.cos(rulerAngle) + dy * Math.sin(rulerAngle));
        float distance = (float) (-dx * Math.sin(rulerAngle) + dy * Math.cos(rulerAngle));
        rulerStroke = ruler && Math.abs(along) <= 420 && Math.abs(distance) <= 30;
        active.points.add(rulerStroke ? rulerPoint(x, y, event.getPressure(index))
                : new float[]{x, y, event.getPressure(index)});
        invalidate();
    }

    private void move(float screenX, float screenY, float pressure) {
        float x = toPageX(screenX);
        float y = toPageY(screenY);
        Mode gesture = gestureMode(activeToolType);
        if (gesture == Mode.LASSO) {
            if (dragging) {
                float dx = x - dragX;
                float dy = y - dragY;
                moveSelection(dx, dy);
                dragX = x;
                dragY = y;
                changedInGesture = true;
            } else if (lasso != null) {
                lasso.lineTo(x, y);
            }
            return;
        }
        if (erasingGesture) {
            erase(x, y, gesture);
            return;
        }
        if (active == null) return;
        if (rulerStroke && active.points.size() > 1) {
            // Keep just the endpoints of the stroke projected onto the ruler edge.
            active.points.subList(1, active.points.size()).clear();
        }
        active.points.add(rulerStroke ? rulerPoint(x, y, pressure) : new float[]{x, y, pressure});
    }

    private float[] rulerPoint(float x, float y, float pressure) {
        float ux = (float) Math.cos(rulerAngle);
        float uy = (float) Math.sin(rulerAngle);
        float along = (x - rulerX) * ux + (y - rulerY) * uy;
        // Clip the projected segment to the page. A rotated guide can cross either edge.
        float dx = along * ux, dy = along * uy;
        float fraction = 1f;
        if (dx > 0) fraction = Math.min(fraction, (PAGE_WIDTH - rulerX) / dx);
        if (dx < 0) fraction = Math.min(fraction, -rulerX / dx);
        if (dy > 0) fraction = Math.min(fraction, (PAGE_HEIGHT - rulerY) / dy);
        if (dy < 0) fraction = Math.min(fraction, -rulerY / dy);
        return new float[]{Math.max(0, Math.min(PAGE_WIDTH, rulerX + dx * fraction)),
                Math.max(0, Math.min(PAGE_HEIGHT, rulerY + dy * fraction)), pressure};
    }

    private void end() {
        // Guide gestures and completed eyedropper taps own no document snapshot.
        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return;
        Mode gesture = gestureMode(activeToolType);
        if (gesture == Mode.LASSO) {
            if (!dragging && lasso != null) selectInside(lasso);
            dragging = false;
            lasso = null;
        } else if (active != null && !active.points.isEmpty()) {
            strokes.add(active);
            changedInGesture = true;
        }
        active = null;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        activeToolType = MotionEvent.TOOL_TYPE_UNKNOWN;
        barrelEraser = false;
        erasingGesture = false;
        if (changedInGesture) changed();
        else if (!undo.isEmpty() && gesture != Mode.LASSO) undo.remove(undo.size() - 1);
        invalidate();
    }

    private void selectInside(Path outline) {
        outline.close();
        RectF bounds = new RectF();
        outline.computeBounds(bounds, true);
        Region region = new Region();
        region.setPath(outline, new Region((int) bounds.left, (int) bounds.top,
                (int) Math.ceil(bounds.right), (int) Math.ceil(bounds.bottom)));
        selection.clear();
        RectF selected = null;
        for (Stroke stroke : strokes) {
            int inside = 0;
            for (float[] p : stroke.points) if (region.contains((int) p[0], (int) p[1])) inside++;
            if (inside * 2 > stroke.points.size()) {
                selection.add(stroke);
                RectF b = stroke.bounds();
                if (selected == null) selected = new RectF(b); else selected.union(b);
            }
        }
        selectionBounds = selected;
    }

    private void erase(float x, float y, Mode gesture) {
        float radius = eraserRadius;
        float r2 = radius * radius;
        for (int i = strokes.size() - 1; i >= 0; i--) {
            Stroke stroke = strokes.get(i);
            if (!stroke.near(x, y, r2)) continue;
            changedInGesture = true;
            if (gesture == Mode.STROKE_ERASER) {
                strokes.remove(i);
                return;
            }
            // Pixel eraser: cut the points under the eraser out of the stroke.
            strokes.remove(i);
            Stroke piece = null;
            List<Stroke> pieces = new ArrayList<>();
            for (float[] p : stroke.points) {
                float dx = p[0] - x;
                float dy = p[1] - y;
                if (dx * dx + dy * dy <= r2) {
                    piece = null;
                } else {
                    if (piece == null) {
                        piece = stroke.copyStyle();
                        pieces.add(piece);
                    }
                    piece.points.add(p);
                }
            }
            strokes.addAll(i, pieces);
        }
    }

    /** The colour drawn at a page point, or the page colour where nothing is drawn. */
    private int colorAt(float x, float y) {
        Bitmap bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.translate(-x, -y);
        drawPage(canvas);
        int picked = bitmap.getPixel(0, 0) | 0xff000000;
        bitmap.recycle();
        return picked;
    }

    // --- Page geometry --------------------------------------------------------

    private float pageScale() {
        if (getWidth() <= 0 || getHeight() <= 0) return 1f;
        return zoom * Math.min(getWidth() / PAGE_WIDTH, getHeight() / PAGE_HEIGHT);
    }

    private void constrainViewport() {
        float limitX = Math.max(0, (PAGE_WIDTH * pageScale() - getWidth()) / 2f);
        float limitY = Math.max(0, (PAGE_HEIGHT * pageScale() - getHeight()) / 2f);
        panX = Math.max(-limitX, Math.min(limitX, panX));
        panY = Math.max(-limitY, Math.min(limitY, panY));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        constrainViewport();
    }

    private float pageLeft() {
        return panX + (getWidth() - PAGE_WIDTH * pageScale()) / 2f;
    }

    private float pageTop() {
        return panY + (getHeight() - PAGE_HEIGHT * pageScale()) / 2f;
    }

    private boolean insidePage(float x, float y) {
        float scale = pageScale();
        return x >= pageLeft() && x <= pageLeft() + PAGE_WIDTH * scale
                && y >= pageTop() && y <= pageTop() + PAGE_HEIGHT * scale;
    }

    private float toPageX(float x) {
        return Math.max(0f, Math.min(PAGE_WIDTH, (x - pageLeft()) / pageScale()));
    }

    private float toPageY(float y) {
        return Math.max(0f, Math.min(PAGE_HEIGHT, (y - pageTop()) / pageScale()));
    }

    // --- History and storage --------------------------------------------------

    private void snapshot() {
        undo.add(new History(serialize(), pageIndex));
        if (undo.size() > MAX_HISTORY) undo.remove(0);
        redo.clear();
    }

    private void changed() {
        invalidate();
        if (pageStateListener != null) pageStateListener.run();
        onChanged.run();
    }

    void undo() {
        if (undo.isEmpty()) return;
        redo.add(new History(serialize(), pageIndex));
        load(undo.remove(undo.size() - 1));
        clearSelection();
        changed();
    }

    void redo() {
        if (redo.isEmpty()) return;
        undo.add(new History(serialize(), pageIndex));
        load(redo.remove(redo.size() - 1));
        clearSelection();
        changed();
    }

    void clear() {
        snapshot();
        strokes.clear();
        clearSelection();
        active = null;
        changed();
    }

    boolean hasInk() {
        return !strokes.isEmpty() || active != null || pages.size() > 1
                || pages.get(pageIndex).paper != InkDocument.DEFAULT_PAPER
                || !bookmark(pageIndex).isEmpty() || !pages.get(pageIndex).background.isEmpty();
    }

    String serialize() {
        JSONArray array = new JSONArray();
        for (Stroke stroke : strokes) array.put(stroke.toJson());
        if (active != null && !active.points.isEmpty()) array.put(active.toJson());
        pages.get(pageIndex).strokes = array;
        try { return InkDocument.encode(pages); }
        catch (JSONException e) { throw new IllegalStateException("Invalid ink document", e); }
    }

    void restore(String json) {
        undo.clear();
        redo.clear();
        load(json);
        invalidate();
    }

    private void load(History history) {
        pageIndex = history.page;
        load(history.document);
        fitPage();
    }

    private void load(String json) {
        try {
            List<InkDocument.Page> decoded = InkDocument.decode(json);
            // Validate all pages before replacing any current document state.
            for (InkDocument.Page page : decoded)
                for (int i = 0; i < page.strokes.length(); i++) Stroke.fromJson(page.strokes.get(i));
            pages.clear();
            pages.addAll(decoded);
            pageIndex = Math.min(pageIndex, pages.size() - 1);
            loadPage();
        } catch (JSONException e) {
            throw new IllegalArgumentException("Unreadable ink document", e);
        }
    }

    /** The lasso selection, or every stroke, as point lists for handwriting recognition. */
    List<List<float[]>> strokesToRecognize() {
        List<List<float[]>> result = new ArrayList<>();
        for (Stroke stroke : selection.isEmpty() ? strokes : selection) {
            if (stroke.pen != Pen.HIGHLIGHTER && !stroke.points.isEmpty()) result.add(stroke.points);
        }
        return result;
    }

    /** One stroke and the pen it was drawn with. Pages from before pens were points only. */
    static final class Stroke {
        Pen pen;
        int color;
        float width;
        int alpha;
        boolean pressureEnabled = true;
        final List<float[]> points = new ArrayList<>();

        Stroke(Pen pen, int color, float width, int alpha) {
            this.pen = pen;
            this.color = color;
            this.width = width;
            this.alpha = alpha;
        }

        Stroke copyStyle() {
            Stroke copy = new Stroke(pen, color, width, alpha);
            copy.pressureEnabled = pressureEnabled;
            return copy;
        }

        Stroke copy() {
            Stroke copy = copyStyle();
            for (float[] point : points) copy.points.add(point.clone());
            return copy;
        }

        Path path() {
            Path path = new Path();
            if (points.isEmpty()) return path;
            path.moveTo(points.get(0)[0], points.get(0)[1]);
            if (points.size() == 1) path.lineTo(points.get(0)[0] + 0.1f, points.get(0)[1]);
            for (int i = 1; i < points.size(); i++) {
                float[] a = points.get(i - 1);
                float[] b = points.get(i);
                // Smooth through the midpoints.
                path.quadTo(a[0], a[1], (a[0] + b[0]) / 2f, (a[1] + b[1]) / 2f);
            }
            float[] last = points.get(points.size() - 1);
            path.lineTo(last[0], last[1]);
            return path;
        }

        RectF bounds() {
            RectF b = new RectF(points.get(0)[0], points.get(0)[1],
                    points.get(0)[0], points.get(0)[1]);
            for (float[] p : points) b.union(p[0], p[1]);
            b.inset(-width, -width);
            return b;
        }

        void offset(float dx, float dy) {
            for (float[] p : points) {
                p[0] = Math.max(0f, Math.min(PAGE_WIDTH, p[0] + dx));
                p[1] = Math.max(0f, Math.min(PAGE_HEIGHT, p[1] + dy));
            }
        }

        boolean near(float x, float y, float r2) {
            for (int i = 0; i < points.size(); i++) {
                float[] a = points.get(i);
                float[] b = i + 1 < points.size() ? points.get(i + 1) : a;
                if (segmentDistanceSquared(x, y, a[0], a[1], b[0], b[1]) <= r2) return true;
            }
            return false;
        }

        JSONObject toJson() {
            JSONObject json = new JSONObject();
            JSONArray pts = new JSONArray();
            try {
                for (float[] p : points) {
                    pts.put(new JSONObject().put("x", p[0]).put("y", p[1]).put("p", p[2]));
                }
                json.put("pen", pen.name()).put("c", color).put("w", width).put("a", alpha)
                        .put("pressure", pressureEnabled).put("pts", pts);
            } catch (JSONException ignored) {
                // Only finite numbers and strings are written.
            }
            return json;
        }

        static Stroke fromJson(Object value) throws JSONException {
            JSONArray pts;
            Stroke stroke;
            if (value instanceof JSONArray) {
                pts = (JSONArray) value;
                stroke = new Stroke(Pen.BALLPOINT, 0, 3f, 255);
            } else {
                if (!(value instanceof JSONObject)) throw new JSONException("Invalid stroke");
                JSONObject json = (JSONObject) value;
                Pen pen;
                try {
                    pen = Pen.valueOf(json.optString("pen", "BALLPOINT"));
                } catch (IllegalArgumentException unknown) {
                    pen = Pen.BALLPOINT;
                }
                stroke = new Stroke(pen, json.optInt("c", 0), (float) json.optDouble("w", 4),
                        json.optInt("a", 255));
                stroke.pressureEnabled = json.optBoolean("pressure", true);
                pts = json.getJSONArray("pts");
            }
            if (!Float.isFinite(stroke.width) || stroke.width <= 0
                    || stroke.alpha < 0 || stroke.alpha > 255)
                throw new JSONException("Invalid stroke style");
            for (int i = 0; i < pts.length(); i++) {
                JSONObject p = pts.getJSONObject(i);
                float x = (float) p.optDouble("x"), y = (float) p.optDouble("y");
                float pressure = (float) p.optDouble("p", 0.5);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(pressure)
                        || x < 0 || x > PAGE_WIDTH || y < 0 || y > PAGE_HEIGHT || pressure < 0)
                    throw new JSONException("Invalid stroke point");
                stroke.points.add(new float[]{x, y, pressure});
            }
            return stroke;
        }
    }

    private static float segmentDistanceSquared(float x, float y, float x1, float y1,
            float x2, float y2) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float lengthSquared = dx * dx + dy * dy;
        float t = lengthSquared == 0f ? 0f
                : Math.max(0f, Math.min(1f, ((x - x1) * dx + (y - y1) * dy) / lengthSquared));
        float px = x1 + t * dx - x;
        float py = y1 + t * dy - y;
        return px * px + py * py;
    }
}
