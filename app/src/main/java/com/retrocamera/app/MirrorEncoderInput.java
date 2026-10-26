package com.retrocamera.app;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLExt;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Draws camera frames into the encoder, optionally mirroring or adding digital crop. */
final class MirrorEncoderInput {
    private static final int EGL_RECORDABLE_ANDROID=0x3142;
    private static final String VERTEX = "attribute vec4 position; attribute vec4 texCoord; uniform mat4 texMatrix; varying vec2 uv; void main() { gl_Position=position; uv=(texMatrix*texCoord).xy; }";
    private static final String FRAGMENT = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 uv; uniform samplerExternalOES cameraTexture; void main() { gl_FragColor=texture2D(cameraTexture,uv); }";
    private final HandlerThread thread = new HandlerThread("rc-front-mirror");
    private final Handler handler;
    private final Surface encoder;
    private final Runnable onFailure;
    private final boolean mirror;
    private final int width, height, orientation;
    private SurfaceTexture texture;
    private Surface input;
    private android.opengl.EGLDisplay display;
    private android.opengl.EGLContext context;
    private android.opengl.EGLSurface window;
    private int textureId, program;
    private final float[] transform = new float[16];
    private FloatBuffer vertices;
    private volatile boolean closed;
    private volatile float extraZoom=1f;
    private int frames;

    MirrorEncoderInput(Surface encoder, int width, int height, int orientation, boolean mirror, float initialExtraZoom, Runnable onFailure) throws Exception {
        this.encoder=encoder; this.width=width; this.height=height; this.orientation=orientation; this.mirror=mirror; this.onFailure=onFailure;
        this.extraZoom=Math.max(1f,initialExtraZoom);
        thread.start(); handler=new Handler(thread.getLooper());
        CountDownLatch ready=new CountDownLatch(1);
        final Exception[] failure=new Exception[1];
        handler.post(() -> { try { initialize(); } catch(Exception error) { failure[0]=error; releaseInternal(); } finally { ready.countDown(); } });
        if (!ready.await(5,TimeUnit.SECONDS)) { close(); throw new IllegalStateException("Mirror graphics initialization timed out"); }
        if (failure[0]!=null) { close(); throw failure[0]; }
        RcLog.i("transform","encoder graphics ready " + width + "x" + height + " orientation=" + orientation + " mirror=" + mirror + " crop=" + extraZoom);
    }

    Surface inputSurface() { return input; }
    void setExtraZoom(float value) { extraZoom=Math.max(1f,value); }

    private void initialize() {
        display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        if (display==EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(display,new int[2],0,new int[2],0)) throw new IllegalStateException("EGL display unavailable");
        int[] attributes={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL_RECORDABLE_ANDROID,1,EGL14.EGL_NONE};
        android.opengl.EGLConfig[] configs=new android.opengl.EGLConfig[1]; int[] count=new int[1];
        if (!EGL14.eglChooseConfig(display,attributes,0,configs,0,1,count,0) || count[0]==0) throw new IllegalStateException("EGL config unavailable");
        context=EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
        window=EGL14.eglCreateWindowSurface(display,configs[0],encoder,new int[]{EGL14.EGL_NONE},0);
        if (context==EGL14.EGL_NO_CONTEXT || window==EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display,window,window,context)) throw new IllegalStateException("EGL encoder surface unavailable");
        int[] ids=new int[1]; GLES20.glGenTextures(1,ids,0); textureId=ids[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textureId);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
        texture=new SurfaceTexture(textureId); texture.setDefaultBufferSize(width,height); input=new Surface(texture);
        program=GLES20.glCreateProgram();
        GLES20.glAttachShader(program,shader(GLES20.GL_VERTEX_SHADER,VERTEX));
        GLES20.glAttachShader(program,shader(GLES20.GL_FRAGMENT_SHADER,FRAGMENT));
        GLES20.glLinkProgram(program);
        int[] linked=new int[1]; GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,linked,0);
        if (linked[0]==0) throw new IllegalStateException("Mirror shader link: " + GLES20.glGetProgramInfoLog(program));
        boolean portrait=orientation==90 || orientation==270;
        // Raw OES sampling is vertically inverted relative to direct camera output.
        // Front mirror flips the playback horizontal axis after the MP4 rotation hint.
        float sx=mirror && !portrait?-1f:1f, sy=mirror && portrait?1f:-1f;
        float[] coordinates={-sx,-sy,0,0, sx,-sy,1,0, -sx,sy,0,1, sx,sy,1,1};
        vertices=ByteBuffer.allocateDirect(coordinates.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        vertices.put(coordinates).position(0);
        texture.setOnFrameAvailableListener(surfaceTexture -> handler.post(this::draw),handler);
    }

    private static int shader(int type,String source) {
        int id=GLES20.glCreateShader(type); GLES20.glShaderSource(id,source); GLES20.glCompileShader(id);
        int[] compiled=new int[1]; GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,compiled,0);
        if (compiled[0]==0) throw new IllegalStateException("Mirror shader: " + GLES20.glGetShaderInfoLog(id));
        return id;
    }

    private void draw() {
        if (closed || texture==null) return;
        try {
            texture.updateTexImage(); texture.getTransformMatrix(transform);
            if (frames==0) RcLog.i("transform","texture transform=" + Arrays.toString(transform));
            // The camera's SurfaceTexture transform rotates frames for preview display.
            // The encoder expects sensor-oriented pixels; the MP4 rotation hint handles display.
            Matrix.setIdentityM(transform,0);
            float crop=extraZoom;
            if(crop>1f) {
                // Sample the center of the hardware-zoomed frame, then upscale to the
                // same encoder size. The screen preview uses the same extra crop.
                float scale=1f/crop, offset=(1f-scale)/2f;
                transform[0]=scale; transform[5]=scale; transform[12]=offset; transform[13]=offset;
            }
            GLES20.glViewport(0,0,width,height); GLES20.glUseProgram(program);
            int p=GLES20.glGetAttribLocation(program,"position"), t=GLES20.glGetAttribLocation(program,"texCoord");
            vertices.position(0); GLES20.glEnableVertexAttribArray(p); GLES20.glVertexAttribPointer(p,2,GLES20.GL_FLOAT,false,16,vertices);
            vertices.position(2); GLES20.glEnableVertexAttribArray(t); GLES20.glVertexAttribPointer(t,2,GLES20.GL_FLOAT,false,16,vertices);
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program,"texMatrix"),1,false,transform,0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textureId);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"cameraTexture"),0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
            EGLExt.eglPresentationTimeANDROID(display,window,texture.getTimestamp());
            if (!EGL14.eglSwapBuffers(display,window)) throw new IllegalStateException("Mirror EGL swap failed: " + EGL14.eglGetError());
            frames++;
        } catch (Exception error) { RcLog.e("transform","frame rendering failed",error); closed=true; onFailure.run(); }
    }

    void close() {
        closed=true;
        CountDownLatch done=new CountDownLatch(1);
        if (handler.post(() -> { releaseInternal(); done.countDown(); })) {
            try { if (!done.await(3,TimeUnit.SECONDS)) RcLog.w("mirror","release timed out"); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
        thread.quitSafely();
        RcLog.i("transform","released frames=" + frames);
    }

    private void releaseInternal() {
        if (input!=null) { input.release(); input=null; }
        if (texture!=null) { texture.release(); texture=null; }
        if (display!=null && display!=EGL14.EGL_NO_DISPLAY) {
            if (program!=0) GLES20.glDeleteProgram(program);
            if (textureId!=0) GLES20.glDeleteTextures(1,new int[]{textureId},0);
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if (window!=null && window!=EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display,window);
            if (context!=null && context!=EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display,context);
            EGL14.eglTerminate(display); display=null;
        }
    }
}
