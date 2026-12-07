package com.example.syncgamesave.pokemon;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

/**
 * Shows a frozen screenshot and lets the user drag rectangles over it. Regions already drawn stay visible,
 * more can be added, and each one can be dropped again with the × button on its corner.
 */
public class RegionSelectView extends View {
    private final Bitmap frame;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint dimPaint = new Paint();
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint closePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint closeMarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect whole = new Rect();
    /** Finished regions as fractions (0..1) of the view, so they map onto any bitmap size. */
    private final List<RectF> regions = new ArrayList<>();
    /** The region being dragged right now, in pixels. */
    private final RectF dragging = new RectF();
    private final float density;
    private final float minSize;
    private final float closeRadius;
    private float startX;
    private float startY;
    private boolean drawing;
    /** Index of the region whose × button the finger went down on, or -1. */
    private int pressedClose = -1;

    public RegionSelectView(Context context, Bitmap frame, List<RectF> initial) {
        super(context);
        this.frame = frame;
        density = context.getResources().getDisplayMetrics().density;
        minSize = 24 * density;
        closeRadius = 13 * density;
        dimPaint.setColor(0x99000000);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2 * density);
        borderPaint.setColor(0xFFFFD54F);
        hintPaint.setColor(Color.WHITE);
        hintPaint.setTextSize(18 * density);
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setShadowLayer(4 * density, 0, 0, Color.BLACK);
        labelPaint.setColor(0xFFFFD54F);
        labelPaint.setTextSize(14 * density);
        labelPaint.setShadowLayer(4 * density, 0, 0, Color.BLACK);
        closePaint.setColor(0xE6202124);
        closeMarkPaint.setStyle(Paint.Style.STROKE);
        closeMarkPaint.setStrokeWidth(2 * density);
        closeMarkPaint.setStrokeCap(Paint.Cap.ROUND);
        closeMarkPaint.setColor(Color.WHITE);
        if (initial != null) regions.addAll(initial);
    }

    /** The regions drawn so far as fractions (0..1) of the view. */
    public List<RectF> getRegions() {
        List<RectF> copy = new ArrayList<>();
        for (RectF region : regions) copy.add(new RectF(region));
        return copy;
    }

    @Override protected void onDraw(Canvas canvas) {
        whole.set(0, 0, getWidth(), getHeight());
        canvas.drawBitmap(frame, null, whole, bitmapPaint);
        canvas.drawRect(whole, dimPaint);
        for (int i = 0; i < regions.size(); i++) drawRegion(canvas, toPixels(regions.get(i)), i + 1);
        if (drawing) {
            drawRegion(canvas, dragging, regions.size() + 1);
        } else if (regions.isEmpty()) {
            canvas.drawText("拖动手指圈出宝可梦名字所在区域", getWidth() / 2f, getHeight() / 2f, hintPaint);
        } else {
            canvas.drawText("可继续圈选更多区域，点 × 删除", getWidth() / 2f,
                    Math.max(0, getHeight() - 32 * density), hintPaint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        float x = clamp(event.getX(), 0, getWidth());
        float y = clamp(event.getY(), 0, getHeight());
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressedClose = findClose(x, y);
                if (pressedClose >= 0) return true;
                startX = x;
                startY = y;
                drawing = false;
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (pressedClose >= 0) return true;
                updateDragging(x, y);
                return true;
            case MotionEvent.ACTION_UP:
                if (pressedClose >= 0) {
                    // Sliding off the button cancels, so a stray drag never removes a region by accident.
                    if (findClose(x, y) == pressedClose) regions.remove(pressedClose);
                    pressedClose = -1;
                    invalidate();
                    return true;
                }
                updateDragging(x, y);
                drawing = false;
                if (dragging.width() >= minSize && dragging.height() >= minSize) regions.add(toFractions(dragging));
                invalidate();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressedClose = -1;
                drawing = false;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }

    private void updateDragging(float x, float y) {
        dragging.set(Math.min(startX, x), Math.min(startY, y), Math.max(startX, x), Math.max(startY, y));
        drawing = true;
        invalidate();
    }

    private void drawRegion(Canvas canvas, RectF rect, int number) {
        canvas.save();
        canvas.clipRect(rect);
        canvas.drawBitmap(frame, null, whole, bitmapPaint);
        canvas.restore();
        canvas.drawRect(rect, borderPaint);
        canvas.drawText(String.valueOf(number), Math.max(0, rect.left) + 6 * density,
                Math.min(getHeight(), Math.max(labelPaint.getTextSize(), rect.top + labelPaint.getTextSize() + 2 * density)),
                labelPaint);
        float cx = closeX(rect);
        float cy = closeY(rect);
        canvas.drawCircle(cx, cy, closeRadius, closePaint);
        float mark = closeRadius * 0.42f;
        canvas.drawLine(cx - mark, cy - mark, cx + mark, cy + mark, closeMarkPaint);
        canvas.drawLine(cx - mark, cy + mark, cx + mark, cy - mark, closeMarkPaint);
    }

    /** The × button sits on the top right corner, pulled inside the view when the region touches the edge. */
    private float closeX(RectF rect) { return Math.min(rect.right, getWidth() - closeRadius); }

    private float closeY(RectF rect) { return Math.max(rect.top, closeRadius); }

    private int findClose(float x, float y) {
        float reach = closeRadius * 1.6f;
        for (int i = regions.size() - 1; i >= 0; i--) {
            RectF rect = toPixels(regions.get(i));
            if (Math.hypot(x - closeX(rect), y - closeY(rect)) <= reach) return i;
        }
        return -1;
    }

    private RectF toPixels(RectF fractions) {
        return new RectF(fractions.left * getWidth(), fractions.top * getHeight(),
                fractions.right * getWidth(), fractions.bottom * getHeight());
    }

    private RectF toFractions(RectF pixels) {
        return new RectF(pixels.left / getWidth(), pixels.top / getHeight(),
                pixels.right / getWidth(), pixels.bottom / getHeight());
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
