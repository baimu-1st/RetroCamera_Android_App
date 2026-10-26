package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;

/** Short-lived focus reticle positioned where the user taps the preview. */
final class FocusIndicatorView extends View {
    private final Paint stroke=new Paint(3);
    private final Paint dot=new Paint(3);
    private float x,y;
    private long shownAt;
    private final float density;
    FocusIndicatorView(Context context) {
        super(context);
        density=getResources().getDisplayMetrics().density;
        stroke.setColor(0xFFFFF4D9); stroke.setStyle(Paint.Style.STROKE); stroke.setStrokeWidth(2*density);
        dot.setColor(0xFFFFF4D9);
    }
    void show(float px,float py) { x=px; y=py; shownAt=SystemClock.uptimeMillis(); invalidate(); }
    @Override protected void onDraw(Canvas canvas) {
        long elapsed=SystemClock.uptimeMillis()-shownAt;
        if(shownAt==0 || elapsed>=1400) return;
        float fade=elapsed>1000?(1400-elapsed)/400f:1f;
        float pop=elapsed<180?1.22f-.22f*elapsed/180f:1f;
        stroke.setAlpha((int)(255*fade)); dot.setAlpha((int)(255*fade));
        float r=29*density*pop, corner=11*density*pop;
        float cx=Math.max(r+2*density,Math.min(getWidth()-r-2*density,x));
        float cy=Math.max(r+2*density,Math.min(getHeight()-r-2*density,y));
        for(int sx:new int[]{-1,1}) for(int sy:new int[]{-1,1}) {
            float edgeX=cx+sx*r, edgeY=cy+sy*r;
            canvas.drawLine(edgeX,edgeY,edgeX-sx*corner,edgeY,stroke);
            canvas.drawLine(edgeX,edgeY,edgeX,edgeY-sy*corner,stroke);
        }
        canvas.drawCircle(cx,cy,2*density,dot);
        postInvalidateDelayed(33);
    }
}
