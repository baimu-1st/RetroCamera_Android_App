package com.retrocamera.app;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;

/** A subtle top-only tint keeps portrait controls legible without covering the preview bottom. */
final class CameraShadeView extends View {
    private final Paint paint=new Paint(3);
    private Shader gradient;
    CameraShadeView(Context context) { super(context); }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) { super.onSizeChanged(w,h,oldW,oldH); gradient=null; }
    @Override protected void onDraw(Canvas canvas) {
        if (getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE) return;
        if (gradient==null) {
            gradient=new LinearGradient(0,0,0,getHeight(),
                    new int[]{0x4D080D10,0x00080D10,0x00080D10},
                    new float[]{0f,.24f,.42f},Shader.TileMode.CLAMP);
            paint.setShader(gradient);
        }
        canvas.drawRect(0,0,getWidth(),getHeight(),paint);
    }
    void refreshOrientation() { gradient=null; invalidate(); }
}
