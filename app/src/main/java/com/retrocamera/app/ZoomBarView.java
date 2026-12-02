package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Four compact preset buttons; dragging left increases zoom with fine low-range control. */
final class ZoomBarView extends View {
    interface Listener { void onZoom(float value,boolean dragging); void onDragEnd(); }
    private final Paint body=new Paint(3), badge=new Paint(3), text=new Paint(3), selected=new Paint(3);
    private final RectF rect=new RectF();
    private final List<Float> presets=new ArrayList<>();
    private final float density,scaledDensity;
    private Listener listener;
    private float min=1f,max=10f,current=1f,downX,downY,downProgress;
    private boolean dragging;
    private boolean vertical;

    ZoomBarView(Context context) {
        super(context);
        density=getResources().getDisplayMetrics().density;
        scaledDensity=getResources().getDisplayMetrics().scaledDensity;
        body.setColor(0x9E0C1112); badge.setColor(0x900B1111);
        selected.setColor(0xD8F1F2EE); text.setTextAlign(Paint.Align.CENTER);
        setRange(1f,10f);
        setContentDescription("变焦倍率，点按切换；向左滑动放大，向右滑动缩小");
    }
    void setListener(Listener value) { listener=value; }
    void setVertical(boolean value) { vertical=value; invalidate(); }
    void setRange(float low,float high) {
        min=low; max=Math.max(low,high); current=clamp(current);
        presets.clear();
        if(min<.95f) presets.add(min);
        float[] standard=min<.95f?new float[]{1f,2f,3.2f}:new float[]{1f,2f,3.2f,5f};
        for(float value:standard) if(value>=min && value<=max && presets.size()<4) presets.add(value);
        if(presets.isEmpty()) presets.add(min);
        invalidate();
    }
    void setCurrent(float value) { current=clamp(value); invalidate(); }
    private float clamp(float value) { return Math.max(min,Math.min(max,value)); }
    private String label(float value) {
        if(value>=.6f && value<.7f) return "0.6×";
        if(Math.abs(value-Math.round(value))<.02f) return Math.round(value)+"×";
        return String.format(Locale.getDefault(),"%.1f×",value);
    }
    @Override protected void onDraw(Canvas canvas) {
        if (vertical) {
            drawVertical(canvas);
            return;
        }
        float w=getWidth(),h=getHeight(),consoleTop=19*density;
        rect.set(0,consoleTop,w,h); canvas.drawRoundRect(rect,19*density,19*density,body);
        if(!dragging) {
            float badgeW=68*density,badgeH=19*density;
            rect.set(w/2-badgeW/2,0,w/2+badgeW/2,badgeH+3*density);
            canvas.drawRoundRect(rect,9*density,9*density,badge);
            text.setColor(0xE6FFFFFF); text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); text.setTextSize(11*scaledDensity);
            canvas.drawText(label(current),w/2,14*density,text);
        }
        int n=presets.size();
        for(int i=0;i<n;i++) {
            float x=w*(i+.5f)/n;
            boolean active=Math.abs(current-presets.get(i))<.08f;
            rect.set(w*i/n+2*density,consoleTop+3*density,w*(i+1)/n-2*density,h-3*density);
            if(active) canvas.drawRoundRect(rect,14*density,14*density,selected);
            text.setColor(active?0xFF222A28:0xE6E2E7E5); text.setTextSize(11*scaledDensity);
            canvas.drawText(label(presets.get(i)),x,consoleTop+(h-consoleTop)/2+4*density,text);
        }
    }
    private void drawVertical(Canvas canvas) {
        float w=getWidth(),h=getHeight(),railLeft=32*density;
        rect.set(railLeft,0,w,h); canvas.drawRoundRect(rect,18*density,18*density,body);
        int n=presets.size();
        for(int i=0;i<n;i++) {
            float y0=h*i/n,y1=h*(i+1)/n;
            boolean active=Math.abs(current-presets.get(i))<.08f;
            if(active) {
                rect.set(railLeft+3*density,y0+3*density,w-3*density,y1-3*density);
                canvas.drawRoundRect(rect,15*density,15*density,selected);
            }
            text.setColor(active?0xFF222A28:0xE6E2E7E5);
            text.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            text.setTextSize(9.5f*scaledDensity);
            canvas.drawText(label(presets.get(i)),(railLeft+w)/2,y0+(y1-y0)/2+4*density,text);
        }
        if(!dragging) {
            float cy=Math.max(12*density,Math.min(h-12*density,h*progress(current)));
            rect.set(0,cy-11*density,railLeft,cy+11*density);
            canvas.drawRoundRect(rect,8*density,8*density,badge);
            text.setColor(0xE6FFFFFF); text.setTextSize(9*scaledDensity);
            canvas.drawText(label(current),railLeft/2,cy+3*density,text);
        }
    }
    private float progress(float zoom) {
        if(max<=min) return 0;
        float pivot=Math.max(min,Math.min(3.2f,max)), lowShare=pivot<=min?0f:(max>pivot?.72f:1f);
        if(lowShare==0f) return (float)(Math.log(zoom/min)/Math.log(max/min));
        if(zoom<=pivot || max<=pivot) return lowShare*(float)(Math.log(zoom/min)/Math.log(pivot/min));
        return lowShare+(1-lowShare)*(float)(Math.log(zoom/pivot)/Math.log(max/pivot));
    }
    private float zoomAt(float value) {
        float p=Math.max(0,Math.min(1,value)), pivot=Math.max(min,Math.min(3.2f,max)),lowShare=pivot<=min?0f:(max>pivot?.72f:1f);
        if(lowShare==0f) return clamp((float)(min*Math.pow(max/min,p)));
        if(p<=lowShare || max<=pivot) return clamp((float)(min*Math.pow(pivot/min,p/lowShare)));
        return clamp((float)(pivot*Math.pow(max/pivot,(p-lowShare)/(1-lowShare))));
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        if(listener==null) return super.onTouchEvent(event);
        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX=event.getX(); downY=event.getY(); downProgress=progress(current); dragging=false; return true;
            case MotionEvent.ACTION_MOVE:
                // The dial is drawn smallest at the start of its axis: left when horizontal, top
                // when vertical. Dragging towards the far end must therefore magnify, otherwise
                // the movement fights the scale the user is looking at.
                float delta = vertical ? event.getY()-downY : event.getX()-downX;
                float travel = Math.max(1f, vertical ? getHeight() : getWidth());
                if(Math.abs(delta)>5*density) {
                    dragging=true;
                    listener.onZoom(zoomAt(downProgress+delta/(travel*1.2f)),true);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if(!dragging) {
                    float coordinate=vertical?event.getY()/getHeight():event.getX()/getWidth();
                    int index=Math.max(0,Math.min(presets.size()-1,(int)(coordinate*presets.size())));
                    listener.onZoom(presets.get(index),false); performClick();
                }
                dragging=false; invalidate(); listener.onDragEnd(); return true;
            case MotionEvent.ACTION_CANCEL: dragging=false; invalidate(); listener.onDragEnd(); return true;
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
