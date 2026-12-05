package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.Locale;

/** Temporary exposure scale: normal exposure (0 EV) remains at its center. */
final class ExposureRulerView extends View {
    private final Paint background=new Paint(3), ticks=new Paint(3), labels=new Paint(3), marker=new Paint(3);
    private final RectF shape=new RectF();
    private final float density,scaledDensity;
    private float value,min,max;

    ExposureRulerView(Context context) {
        super(context);
        density=getResources().getDisplayMetrics().density;
        scaledDensity=getResources().getDisplayMetrics().scaledDensity;
        background.setColor(0xC0141B1D);
        labels.setTextAlign(Paint.Align.CENTER);
        labels.setTextSize(11*scaledDensity);
        marker.setColor(0xFFF2B77F);
        marker.setStrokeWidth(2*density);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void setExposure(float value,float min,float max) {
        this.value=value; this.min=min; this.max=max;
        String number=Math.abs(value)<.05f?"0.0":String.format(Locale.US,"%+.1f",value);
        setContentDescription("曝光补偿 " + number + " EV");
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float w=getWidth(),h=getHeight();
        shape.set(0,0,w,h);
        canvas.drawRoundRect(shape,15*density,15*density,background);
        labels.setColor(0xFFFFFFFF);
        labels.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        String number=Math.abs(value)<.05f?"0.0":String.format(Locale.US,"%+.1f",value);
        canvas.drawText("EV " + number,w/2f,24*density,labels);
        float extent=Math.max(2f,(float)Math.ceil(Math.max(Math.abs(min),Math.abs(max))));
        float center=(h+34*density)/2f, half=Math.max(1f,(h-64*density)/2f);
        int halfTicks=(int)(extent*2);
        for(int i=-halfTicks;i<=halfTicks;i++) {
            float ev=i*.5f;
            float y=center-ev/extent*half;
            boolean major=i%2==0;
            ticks.setColor(i==0?0xFFF2B77F:ev<min-.01f || ev>max+.01f?0x55FFFFFF:0xCCFFFFFF);
            ticks.setStrokeWidth(i==0?2*density:1*density);
            canvas.drawLine(w*.18f,y,w*(major?.41f:.33f),y,ticks);
            if(major) {
                labels.setColor(i==0?0xFFF2B77F:0xFFCBD5D3);
                labels.setTypeface(android.graphics.Typeface.DEFAULT);
                labels.setTextSize(9*scaledDensity);
                canvas.drawText(i==0?"0":i>0?"+"+(i/2):Integer.toString(i/2),w*.57f,y+3*density,labels);
            }
        }
        float markerY=center-Math.max(-extent,Math.min(extent,value))/extent*half;
        canvas.drawLine(w*.13f,markerY,w*.91f,markerY,marker);
        canvas.drawCircle(w*.87f,markerY,3*density,marker);
    }
}
