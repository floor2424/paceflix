package io.github.paceflix;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

public class ChunkSeekBarView extends View {
    public interface OnSeekListener {
        void onSeek(double seconds);
        void onScrubChanged(boolean scrubbing);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bufPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint introPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint progressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    private double positionSec = 0.0;
    private double durationSec = 0.0;
    private float[][] bufferedRanges = new float[0][0];
    private double introStart = -1.0, introEnd = -1.0, outroStart = -1.0;
    private boolean dragging = false;
    private OnSeekListener listener;

    public ChunkSeekBarView(Context ctx) {
        super(ctx);
        trackPaint.setColor(0x55FFFFFF);
        bufPaint.setColor(0x80FFFFFF);
        introPaint.setColor(0xCCF59E0B);
        progressPaint.setColor(0xFFE50914);
        knobPaint.setColor(0xFFE50914);
    }

    public void setListener(OnSeekListener l) { this.listener = l; }

    public void setState(double pos, double dur, float[][] ranges, double iStart, double iEnd, double oStart) {
        if (!dragging) this.positionSec = pos;
        this.durationSec = dur;
        this.bufferedRanges = ranges == null ? new float[0][0] : ranges;
        this.introStart = iStart;
        this.introEnd = iEnd;
        this.outroStart = oStart;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float dp = getResources().getDisplayMetrics().density;
        float barH = (dragging ? 7f : 4.5f) * dp;
        float top = (h - barH) / 2f;
        float r = barH / 2f;

        rect.set(0, top, w, top + barH);
        canvas.drawRoundRect(rect, r, r, trackPaint);

        for (float[] seg : bufferedRanges) {
            float sx = Math.max(0f, seg[0]) * w;
            float ex = Math.min(1f, seg[1]) * w;
            if (ex > sx) {
                rect.set(sx, top, Math.max(sx + 2f, ex), top + barH);
                canvas.drawRoundRect(rect, r, r, bufPaint);
            }
        }

        if (durationSec > 0 && introEnd > introStart && introStart >= 0) {
            float sx = (float) (introStart / durationSec) * w;
            float ex = (float) (introEnd / durationSec) * w;
            rect.set(sx, top, Math.max(sx + 3f, ex), top + barH);
            canvas.drawRoundRect(rect, r, r, introPaint);
        }

        if (durationSec > 0 && outroStart > 0) {
            float ox = (float) Math.min(w - 3f, (outroStart / durationSec) * w);
            rect.set(ox, top - 3f * dp, ox + 3f * dp, top + barH + 3f * dp);
            canvas.drawRoundRect(rect, dp, dp, introPaint);
        }

        float frac = durationSec > 0 ? (float) Math.max(0.0, Math.min(1.0, positionSec / durationSec)) : 0f;
        float px = frac * w;
        if (px > 0) {
            rect.set(0, top, px, top + barH);
            canvas.drawRoundRect(rect, r, r, progressPaint);
        }
        float knobR = (dragging ? 9f : 6.5f) * dp;
        canvas.drawCircle(Math.max(knobR, Math.min(w - knobR, px)), h / 2f, knobR, knobPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (durationSec <= 0 || getWidth() <= 0) return false;
        float frac = Math.max(0f, Math.min(1f, ev.getX() / getWidth()));
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragging = true;
                positionSec = frac * durationSec;
                if (listener != null) listener.onScrubChanged(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                positionSec = frac * durationSec;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                double target = frac * durationSec;
                positionSec = target;
                if (listener != null) {
                    listener.onSeek(target);
                    listener.onScrubChanged(false);
                }
                invalidate();
                return true;
            default:
                return super.onTouchEvent(ev);
        }
    }
}
