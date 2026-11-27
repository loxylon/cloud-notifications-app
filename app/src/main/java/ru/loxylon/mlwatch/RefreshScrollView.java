package ru.loxylon.mlwatch;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.ScrollView;

/** Pull-to-refresh with ordinary scrolling below the top edge. */
final class RefreshScrollView extends ScrollView {
    private final Runnable refresh;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private float startX, startY, pull;
    private boolean tracking, dragging, refreshEnabled = true;
    RefreshScrollView(Context c, int accent, Runnable refresh) {
        super(c);
        this.refresh = refresh;
        density = getResources().getDisplayMetrics().density;
        paint.setColor(accent);
        paint.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        paint.setTextAlign(Paint.Align.CENTER);
    }
    void setRefreshEnabled(boolean enabled) { refreshEnabled = enabled; }
    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = e.getX(); startY = e.getY();
            tracking = refreshEnabled && !canScrollVertically(-1);
        }
        if (e.getPointerCount() != 1) { tracking = false; reset(); }
        if (detectPull(e)) return true;
        return super.onInterceptTouchEvent(e);
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = e.getX(); startY = e.getY();
            tracking = refreshEnabled && !canScrollVertically(-1);
        }
        if (e.getPointerCount() != 1) { tracking = false; reset(); }
        detectPull(e);
        if (!dragging) return super.onTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                pull = Math.max(0, Math.min(110 * density, (e.getY() - startY) / 2));
                getChildAt(0).setTranslationY(pull);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                boolean ready = pull >= 64 * density;
                reset();
                if (ready) refresh.run();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                reset();
                return true;
            default: return true;
        }
    }
    private boolean detectPull(MotionEvent e) {
        float dy = e.getY() - startY;
        if (!tracking || e.getActionMasked() != MotionEvent.ACTION_MOVE
                || dy <= ViewConfiguration.get(getContext()).getScaledTouchSlop()
                || dy <= Math.abs(e.getX() - startX) * 1.5f || canScrollVertically(-1)) return false;
        dragging = true;
        getParent().requestDisallowInterceptTouchEvent(true);
        return true;
    }
    private void reset() {
        dragging = false; tracking = false; pull = 0;
        if (getChildCount() > 0) getChildAt(0).setTranslationY(0);
        invalidate();
    }
    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (dragging && pull > 24 * density) {
            canvas.drawText(pull >= 64 * density ? "Отпустите, чтобы обновить" : "Потяните вниз", getWidth() / 2f,
                    Math.min(44 * density, pull * .7f), paint);
        }
    }
}
