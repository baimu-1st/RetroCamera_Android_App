package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** Small visual example of the retained time before and after the shutter press. */
final class HelpTimelineView extends View {
    private final Paint paint=new Paint(3), words=new Paint(3);
    private final RectF shape=new RectF();
    private final float density,scaledDensity;
    private final int lookback;

    HelpTimelineView(Context context,int lookback) {
        super(context);
        this.lookback=lookback;
        density=getResources().getDisplayMetrics().density;
        scaledDensity=getResources().getDisplayMetrics().scaledDensity;
        words.setTextAlign(Paint.Align.CENTER);
        setContentDescription("例子：保留按下录制前"+lookback+"秒，加上之后10秒，合成一个"+(lookback+10)+"秒的MP4");
    }

    @Override protected void onDraw(Canvas canvas) {
        float w=getWidth(),h=getHeight(),left=14*density,right=w-14*density,split=left+(right-left)*.68f;
        paint.setColor(0xFF29393A); shape.set(0,0,w,h); canvas.drawRoundRect(shape,13*density,13*density,paint);
        words.setColor(0xFFE8EEEA); words.setTextSize(12*scaledDensity);
        drawFittedText(canvas,"精彩出现后按下录制，也不会错过之前的画面",w/2f,25*density,w-22*density);
        paint.setColor(0xFFF2AD73); shape.set(left,48*density,split,64*density); canvas.drawRoundRect(shape,8*density,8*density,paint);
        paint.setColor(0xFFF16D68); shape.set(split,48*density,right,64*density); canvas.drawRoundRect(shape,8*density,8*density,paint);
        paint.setColor(0xFFFFFFFF); canvas.drawCircle(split,56*density,6*density,paint);
        words.setColor(0xFFF2C197); words.setTextSize(10*scaledDensity);
        canvas.drawText("之前 " + lookback + " 秒",(left+split)/2f,83*density,words);
        words.setColor(0xFFFFA4A1);
        canvas.drawText("之后 10 秒",(split+right)/2f,83*density,words);
        words.setColor(0xFFE8EEEA); words.setTextSize(11*scaledDensity);
        drawFittedText(canvas,"保存为一个 " + (lookback+10) + " 秒 MP4",w/2f,109*density,w-22*density);
    }
    private void drawFittedText(Canvas canvas,String text,float centerX,float baseline,float availableWidth) {
        float originalSize=words.getTextSize();
        float measured=words.measureText(text);
        if(measured>availableWidth) words.setTextSize(originalSize*availableWidth/measured);
        canvas.drawText(text,centerX,baseline,words);
        words.setTextSize(originalSize);
    }
}
