package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.Locale;

/** A low dome which appears only while a zoom button is being dragged. */
final class ZoomCompassView extends View {
    private final Paint fill = new Paint(3), tick = new Paint(3), text = new Paint(3);
    private final Path dome = new Path();
    private float zoom = 1f;
    ZoomCompassView(Context context) {
        super(context);
        fill.setColor(0xB9222222);
        tick.setColor(0xBBFFFFFF); tick.setStrokeWidth(getResources().getDisplayMetrics().density);
        text.setColor(0xFFFFFFFF); text.setTextSize(14*getResources().getDisplayMetrics().scaledDensity); text.setTextAlign(Paint.Align.CENTER);
    }
    void setZoom(float value) { zoom=value; invalidate(); }
    @Override protected void onDraw(Canvas canvas) {
        int w=getWidth(), h=getHeight();
        dome.reset();
        dome.moveTo(0,h);
        dome.quadTo(w*.12f,h*.08f,w*.5f,h*.05f);
        dome.quadTo(w*.88f,h*.08f,w,h);
        dome.close();
        canvas.drawPath(dome,fill);
        for(int i=-8;i<=8;i++) {
            float x=w/2f+i*w/18f;
            float curve=(float)(1-Math.pow(i/9f,2));
            float top=h*(.55f-.34f*curve);
            float length=i==0?h*.20f:(i%4==0?h*.13f:h*.07f);
            canvas.drawLine(x,top,x,top+length,tick);
        }
        canvas.drawText(String.format(Locale.getDefault(),"%.1f×",zoom),w/2f,h*.91f,text);
    }
}
