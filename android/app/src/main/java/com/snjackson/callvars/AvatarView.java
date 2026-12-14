package com.snjackson.callvars;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.view.View;
import android.view.ViewOutlineProvider;

/**
 * 4.4.18: shows the AvatarFace on screen. It redraws about 30 times a second only while it is attached, visible and the
 * face is switched on, so a hidden face costs nothing.
 */
final class AvatarView extends View {
    private final AvatarFace face = new AvatarFace();
    private boolean attached;

    AvatarView(Context c) { super(c); RealFace.ensure(c); }   // 4.4.19: loads the Real look in the background

    /** Rounded corners (for the small bubble on the call screen). */
    void setRounded(float radiusPx) {
        setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx); }
        });
        setClipToOutline(true);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running()) return;
            invalidate();
            postDelayed(this, 33);
        }
    };

    private boolean running() { return attached && getVisibility() == VISIBLE && isShown() && FaceSettings.on; }

    private void kick() {
        removeCallbacks(tick);
        if (running()) post(tick);
    }

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; kick(); }
    @Override protected void onDetachedFromWindow() { attached = false; removeCallbacks(tick); super.onDetachedFromWindow(); }
    @Override protected void onVisibilityChanged(View changed, int visibility) { super.onVisibilityChanged(changed, visibility); kick(); }
    @Override public void onWindowFocusChanged(boolean focus) { super.onWindowFocusChanged(focus); kick(); }

    @Override
    protected void onDraw(Canvas c) {
        face.draw(c, getWidth(), getHeight());
    }
}
