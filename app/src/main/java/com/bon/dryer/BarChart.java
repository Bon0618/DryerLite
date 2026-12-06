package com.bon.dryer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** 월별 막대그래프. 막대를 누르면 선택한 달을 알려준다. */
public class BarChart extends View {
    interface OnSelect { void onSelect(int index); }

    private double[] values = new double[0];
    private String[] labels = new String[0];
    private int selected = -1;
    private OnSelect listener;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barSel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float d;

    public BarChart(Context c, int barColor, int selColor, int gridColor, int textColor) {
        super(c);
        d = c.getResources().getDisplayMetrics().density;
        bar.setColor(barColor);
        barSel.setColor(selColor);
        grid.setColor(gridColor);
        grid.setStrokeWidth(Math.max(1, d));
        text.setColor(textColor);
        text.setTextSize(11 * d);
        text.setTextAlign(Paint.Align.CENTER);
    }

    void setData(double[] v, String[] l) {
        values = v;
        labels = l;
        if (selected >= v.length) selected = -1;
        invalidate();
    }

    void setSelected(int i) { selected = i; invalidate(); }
    void setOnSelect(OnSelect l) { listener = l; }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), (int) (170 * d));
    }

    private float left() { return 8 * d; }
    private float slot() { return values.length == 0 ? 1 : (getWidth() - 16 * d) / values.length; }

    @Override
    protected void onDraw(Canvas cv) {
        if (values.length == 0) return;
        float top = 18 * d, bottom = getHeight() - 22 * d;
        double max = 0;
        for (double v : values) max = Math.max(max, v);
        if (max <= 0) max = 1;
        cv.drawLine(left(), bottom, getWidth() - 8 * d, bottom, grid);
        float s = slot(), bw = Math.min(s * 0.55f, 22 * d);
        for (int i = 0; i < values.length; i++) {
            float cx = left() + s * i + s / 2;
            float h = (float) (values[i] / max) * (bottom - top);
            if (values[i] > 0 && h < 2 * d) h = 2 * d;
            RectF r = new RectF(cx - bw / 2, bottom - h, cx + bw / 2, bottom);
            cv.drawRoundRect(r, 4 * d, 4 * d, i == selected ? barSel : bar);
            if (values[i] > 0) cv.drawText(fmt(values[i]), cx, bottom - h - 4 * d, text);
            if (i < labels.length) cv.drawText(labels[i], cx, getHeight() - 6 * d, text);
        }
    }

    static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-6) return String.valueOf((long) Math.rint(v));
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP && values.length > 0) {
            int i = (int) ((e.getX() - left()) / slot());
            if (i >= 0 && i < values.length) {
                selected = i;
                invalidate();
                if (listener != null) listener.onSelect(i);
            }
            performClick();
        }
        return true;
    }

    @Override
    public boolean performClick() { return super.performClick(); }
}
