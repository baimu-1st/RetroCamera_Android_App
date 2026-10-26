package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Shutter shape matches the camera page's four recording states. */
final class CaptureShutterView extends View {
    static final int IDLE=0, PRE=1, RECORDING=2, SAVING=3;
    private final Paint ring=new Paint(3), center=new Paint(3);
    private final RectF square=new RectF();
    private int phase;
    private final float density;
    CaptureShutterView(Context context) {
        super(context); density=getResources().getDisplayMetrics().density;
        ring.setStyle(Paint.Style.STROKE); ring.setStrokeWidth(4*density);
        setClickable(true); setFocusable(true);
    }
    void setPhase(int value) {
        phase=value; invalidate();
        setContentDescription(value==IDLE?"开始预拍摄":value==PRE?"开始正式录制":value==RECORDING?"停止并保存":"正在保存");
    }
    @Override protected void onDraw(Canvas canvas) {
        float cx=getWidth()/2f,cy=getHeight()/2f;
        float outer=Math.min(getWidth(),getHeight())/2f-4*density;
        int accent=phase==PRE?0xFFF4BD84:phase==RECORDING?0xFFFF8D8E:0xFFF5F7F4;
        ring.setColor(accent); ring.setAlpha(phase==SAVING?130:255);
        canvas.drawCircle(cx,cy,outer,ring);
        center.setColor(phase==PRE?0xFFF4A462:phase==RECORDING?0xFFF35458:0xFFF6F8F6);
        center.setAlpha(phase==SAVING?120:255);
        float r=phase==RECORDING?16*density:phase==SAVING?14*density:phase==PRE?24*density:26*density;
        if(phase==RECORDING) {
            square.set(cx-r,cy-r,cx+r,cy+r); canvas.drawRoundRect(square,10*density,10*density,center);
        } else canvas.drawCircle(cx,cy,r,center);
    }
}
