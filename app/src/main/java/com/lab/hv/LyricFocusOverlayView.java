package com.lab.hv;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;

/**
 * Full-screen transparent overlay above the Monet poster and below the lyric ticker.
 * The focus halo and particle burst need the empty right half of the stage; the ticker itself
 * owns only the narrow lyric rail, so drawing them there clipped the burst at the rail edge.
 */
public final class LyricFocusOverlayView extends View {
    public interface Drawer {
        void drawOverlay(Canvas canvas);
    }

    private Drawer drawer;

    public LyricFocusOverlayView(Context context) {
        super(context);
        setWillNotDraw(false);
        setClickable(false);
        setFocusable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setDrawer(Drawer drawer) {
        this.drawer = drawer;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Drawer current = this.drawer;
        if (current != null) {
            current.drawOverlay(canvas);
        }
    }
}
