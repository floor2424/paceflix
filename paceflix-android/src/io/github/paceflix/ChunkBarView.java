package io.github.paceflix;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

public class ChunkBarView extends View {
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float[][] ranges = new float[0][0];

    public ChunkBarView(Context ctx) {
        super(ctx);
        bgPaint.setColor(0xFF2B2B35);
        fillPaint.setColor(0xFF10B981);
    }

    public void setRanges(float[][] ranges, boolean complete) {
        this.ranges = ranges == null ? new float[0][0] : ranges;
        fillPaint.setColor(complete ? 0xFF10B981 : 0xFF3B82F6);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight(), r = h / 2f;
        rect.set(0, 0, w, h);
        canvas.drawRoundRect(rect, r, r, bgPaint);
        for (float[] seg : ranges) {
            float sx = Math.max(0f, seg[0]) * w;
            float ex = Math.min(1f, seg[1]) * w;
            if (ex > sx) {
                rect.set(sx, 0, Math.max(sx + 2f, ex), h);
                canvas.drawRoundRect(rect, r, r, fillPaint);
            }
        }
    }
}
