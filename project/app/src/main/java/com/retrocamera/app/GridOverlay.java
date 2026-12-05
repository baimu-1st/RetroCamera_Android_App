package com.retrocamera.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

final class GridOverlay extends View {
    private final Paint paint = new Paint(3);
    GridOverlay(Context context) { super(context); paint.setColor(0x66FFFFFF); paint.setStrokeWidth(1); }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        for (int i=1;i<3;i++) {
            canvas.drawLine(w*i/3,0,w*i/3,h,paint);
            canvas.drawLine(0,h*i/3,w,h*i/3,paint);
        }
    }
}
