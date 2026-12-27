package com.example.proxynet;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * A simple line graph that plots data consumption over time.
 * Accepts a series of (timestamp, bytes) points and draws a line chart
 * with a filled area under the curve, grid lines, and axis labels.
 */
public class DataGraphView extends View {

    private static final int MAX_POINTS = 60; // last 60 data points

    private final Paint linePaint = new Paint();
    private final Paint fillPaint = new Paint();
    private final Paint gridPaint = new Paint();
    private final Paint textPaint = new Paint();
    private final Paint pointPaint = new Paint();

    private long[] timestamps = new long[MAX_POINTS];
    private long[] values = new long[MAX_POINTS];
    private int pointCount = 0;

    private long maxValue = 1;
    private int width;
    private int height;

    private int lineColor;
    private int fillColor;
    private int gridColor;
    private int textColor;

    public DataGraphView(Context context) {
        super(context);
        init();
    }

    public DataGraphView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public DataGraphView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        lineColor = 0xFF7B61FF;      // purple accent
        fillColor = 0x337B61FF;      // translucent purple
        gridColor = 0x1AFFFFFF;      // subtle white grid
        textColor = 0xFFB0B0B0;      // light gray text

        linePaint.setAntiAlias(true);
        linePaint.setColor(lineColor);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(3f);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setStrokeCap(Paint.Cap.ROUND);

        fillPaint.setAntiAlias(true);
        fillPaint.setColor(fillColor);
        fillPaint.setStyle(Paint.Style.FILL);

        gridPaint.setAntiAlias(true);
        gridPaint.setColor(gridColor);
        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f);

        textPaint.setAntiAlias(true);
        textPaint.setColor(textColor);
        textPaint.setTextSize(14f);
        textPaint.setTextAlign(Paint.Align.LEFT);

        pointPaint.setAntiAlias(true);
        pointPaint.setColor(lineColor);
        pointPaint.setStyle(Paint.Style.FILL);
    }

    public void setColors(int lineColor, int fillColor, int gridColor, int textColor) {
        this.lineColor = lineColor;
        this.fillColor = fillColor;
        this.gridColor = gridColor;
        this.textColor = textColor;
        linePaint.setColor(lineColor);
        fillPaint.setColor(fillColor);
        gridPaint.setColor(gridColor);
        textPaint.setColor(textColor);
        pointPaint.setColor(lineColor);
        invalidate();
    }

    /**
     * Add a new data point. Keeps only the most recent MAX_POINTS entries.
     */
    public void addPoint(long timestamp, long bytes) {
        // Shift array left if full
        if (pointCount >= MAX_POINTS) {
            System.arraycopy(timestamps, 1, timestamps, 0, MAX_POINTS - 1);
            System.arraycopy(values, 1, values, 0, MAX_POINTS - 1);
            pointCount = MAX_POINTS - 1;
        }
        timestamps[pointCount] = timestamp;
        values[pointCount] = bytes;
        pointCount++;

        recalculateMax();
        invalidate();
    }

    /**
     * Replace all data with a new set (used when loading persisted stats).
     */
    public void setPoints(long[] timestamps, long[] values, int count) {
        int n = Math.min(count, MAX_POINTS);
        System.arraycopy(timestamps, 0, this.timestamps, 0, n);
        System.arraycopy(values, 0, this.values, 0, n);
        this.pointCount = n;
        recalculateMax();
        invalidate();
    }

    public void clear() {
        pointCount = 0;
        maxValue = 1;
        invalidate();
    }

    private void recalculateMax() {
        long max = 0;
        for (int i = 0; i < pointCount; i++) {
            if (values[i] > max) {
                max = values[i];
            }
        }
        maxValue = max > 0 ? max : 1;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        width = w;
        height = h;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        if (pointCount < 2) {
            // Draw empty state text
            canvas.drawText("No data yet", width / 2f - 40f, height / 2f, textPaint);
            return;
        }

        int paddingLeft = 40;
        int paddingRight = 20;
        int paddingTop = 20;
        int paddingBottom = 30;

        int graphWidth = width - paddingLeft - paddingRight;
        int graphHeight = height - paddingTop - paddingBottom;

        if (graphWidth <= 0 || graphHeight <= 0) {
            return;
        }

        // Draw horizontal grid lines
        int gridLines = 4;
        for (int i = 0; i <= gridLines; i++) {
            float y = paddingTop + (graphHeight - (i * graphHeight / gridLines));
            canvas.drawLine(paddingLeft, y, paddingLeft + graphWidth, y, gridPaint);

            // Label
            long labelValue = (long) (maxValue * (gridLines - i) / (float) gridLines);
            String label = formatBytes(labelValue);
            canvas.drawText(label, 4f, y + 4f, textPaint);
        }

        // Draw vertical grid lines (time markers)
        int vGridLines = 5;
        for (int i = 0; i <= vGridLines; i++) {
            float x = paddingLeft + (i * graphWidth / vGridLines);
            canvas.drawLine(x, paddingTop, x, paddingTop + graphHeight, gridPaint);
        }

        // Compute points for the line
        float[] pts = new float[pointCount * 2];
        float[] fillPts = new float[(pointCount + 2) * 2];
        int fpIdx = 0;

        // Start of fill at bottom-left
        fillPts[fpIdx++] = paddingLeft;
        fillPts[fpIdx++] = paddingTop + graphHeight;

        long firstTs = timestamps[0];
        long lastTs = timestamps[pointCount - 1];
        long tsSpan = lastTs - firstTs;
        if (tsSpan == 0) tsSpan = 1;

        for (int i = 0; i < pointCount; i++) {
            float x = paddingLeft + ((timestamps[i] - firstTs) / (float) tsSpan) * graphWidth;
            float y = paddingTop + graphHeight - (values[i] / (float) maxValue) * graphHeight;
            pts[i * 2] = x;
            pts[i * 2 + 1] = y;

            fillPts[fpIdx++] = x;
            fillPts[fpIdx++] = y;
        }

        // End of fill at bottom-right
        fillPts[fpIdx++] = paddingLeft + graphWidth;
        fillPts[fpIdx++] = paddingTop + graphHeight;

        // Draw filled area under the line using vertical strips
        if (pointCount > 1) {
            fillPaint.setColor(fillColor);
            for (int i = 1; i < pointCount; i++) {
                float x0 = pts[(i - 1) * 2];
                float y0 = pts[(i - 1) * 2 + 1];
                float x1 = pts[i * 2];
                float y1 = pts[i * 2 + 1];
                float baseline = paddingTop + graphHeight;

                // Draw a filled trapezoid between two adjacent points
                float[] trap = {
                        x0, baseline,
                        x1, baseline,
                        x1, y1,
                        x0, y0
                };
                canvas.drawLines(trap, 0, trap.length, fillPaint);
            }
        }

        // Draw the line on top
        canvas.drawLines(pts, 0, pointCount * 2, linePaint);

        // Draw data points
        float radius = 4f;
        for (int i = 0; i < pointCount; i++) {
            canvas.drawCircle(pts[i * 2], pts[i * 2 + 1], radius, pointPaint);
        }

        // Draw Y-axis max label at top
        String maxLabel = "Max: " + formatBytes(maxValue);
        canvas.drawText(maxLabel, paddingLeft + 2f, paddingTop - 4f, textPaint);
    }

    private String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        int exp = (int) (Math.log(bytes) / Math.log(1024));
        String[] units = {"B", "KB", "MB", "GB"};
        if (exp >= units.length) exp = units.length - 1;
        double value = bytes / Math.pow(1024, exp);
        return String.format("%.1f %s", value, units[exp]);
    }
}
