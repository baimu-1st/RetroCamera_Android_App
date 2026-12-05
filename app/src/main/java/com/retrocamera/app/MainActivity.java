package com.retrocamera.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public final class MainActivity extends Activity implements CaptureEngine.Listener {
    private static final int PERMISSIONS = 42;
    private enum State { IDLE, PRE, RECORDING, SAVING }
    private State state = State.IDLE;
    private float probeZoom = -1f;
    private String[] probeSweep;
    private int probeSweepStep;
    private AppSettings settings;
    private CaptureEngine engine;
    private FrameLayout root;
    private FrameLayout previewFrame;
    private TextureView preview;
    private GridOverlay grid;
    private CameraShadeView shade;
    private FocusIndicatorView focusIndicator;
    private ExposureRulerView exposureRuler;
    private TextView stateText, edgeText, timerText, qualityText;
    private ZoomBarView zoomBar;
    private ZoomCompassView compass;
    private CaptureShutterView mainButton;
    private ImageButton cancelButton, flipButton, albumButton;
    private ImageButton flashButton, settingsButton;
    private LinearLayout topLeftControls, topRightControls, toolIconGroup;
    private SettingsSheet activeSettingsSheet;
    private HelpSheet activeHelpSheet;
    private boolean helpPromptedThisLaunch;
    private boolean autoPrePending;
    private Uri lastUri;
    private boolean front;
    private boolean volumePressed;
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private int timerGeneration;
    private long recordBaseUs, recordStartUs;
    private long displayedSeconds = -1;
    private float touchStartX,touchStartY,touchStartExposure;
    private boolean exposureDragging;
    private final Runnable hideExposure = new Runnable() {
        @Override public void run() {
            if(engine!=null && engine.exposureSettling() && state!=State.SAVING) root.postDelayed(this,120);
            else if(exposureRuler!=null) exposureRuler.setVisibility(View.GONE);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        configureSystemBars();
        settings = new AppSettings(this);
        autoPrePending=settings.autoPreCapture();
        // Dev-only: lets a test run open straight at a given zoom, e.g.
        //   adb shell am start -n com.retrocamera.app.dev/com.retrocamera.app.MainActivity --ef probeZoom 3.5
        if (BuildConfig.DEBUG) probeZoom = getIntent().getFloatExtra("probeZoom", -1f);
        // Dev-only exposure sweep, e.g. --es probeSweep "0.5,0" walks the ruler through those
        // values so two arrival paths at the same stop can be compared in the log.
        if (BuildConfig.DEBUG) {
            String sweep = getIntent().getStringExtra("probeSweep");
            if (sweep != null && !sweep.isEmpty()) probeSweep = sweep.split(",");
        }
        buildUi();
        if (hasCameraPermission()) initCamera(); else requestPermissions(new String[]{Manifest.permission.CAMERA,Manifest.permission.RECORD_AUDIO}, PERMISSIONS);
        RcLog.i("activity", "created sdk=" + android.os.Build.VERSION.SDK_INT + " device=" + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
    }

    private void configureSystemBars() {
        boolean landscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        WindowManager.LayoutParams windowParams = getWindow().getAttributes();
        windowParams.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(windowParams);
        getWindow().getDecorView().setSystemUiVisibility(landscape
                ? View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                : 0);
        getWindow().setStatusBarColor(landscape ? Color.TRANSPARENT : Color.BLACK);
        getWindow().setNavigationBarColor(landscape ? Color.TRANSPARENT : Color.BLACK);
        if (android.os.Build.VERSION.SDK_INT >= 29) { getWindow().setStatusBarContrastEnforced(false); getWindow().setNavigationBarContrastEnforced(false); }
    }

    private boolean hasCameraPermission() { return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED; }
    private void initCamera() {
        if (engine == null) engine = new CaptureEngine(this, preview, settings, this);
        if (preview.isAvailable()) engine.ensureOpen(front);
        preview.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) { engine.ensureOpen(front); updatePreviewMirror(); }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) { updatePreviewMirror(); }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) { if (state == State.PRE) finishCapture(false, "预拍摄已结束"); else if (state == State.RECORDING) finishCapture(true, "拍摄中断，正在保存"); engine.closeCamera(); return true; }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != PERMISSIONS) return;
        RcLog.i("permission", "camera=" + hasCameraPermission() + " audio=" + (checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED));
        if (hasCameraPermission()) initCamera(); else toast("需要相机权限才能使用");
    }

    private int dp(float value) { return (int)(value * getResources().getDisplayMetrics().density + .5f); }
    private TextView label(String value, int sp) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(sp); view.setTextColor(Color.WHITE);
        view.setShadowLayer(dp(3),0,dp(1),Color.BLACK); view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private GradientDrawable circle(int fill,int border,int borderWidth) {
        GradientDrawable shape=new GradientDrawable(); shape.setShape(GradientDrawable.OVAL); shape.setColor(fill);
        if(borderWidth>0) shape.setStroke(dp(borderWidth),border);
        return shape;
    }
    private GradientDrawable rounded(int fill,int radiusDp,int border,int borderWidth) {
        GradientDrawable shape=new GradientDrawable(); shape.setColor(fill); shape.setCornerRadius(dp(radiusDp));
        if(borderWidth>0) shape.setStroke(dp(borderWidth),border);
        return shape;
    }
    private ImageButton iconButton(int drawable,String description) {
        ImageButton b=new ImageButton(this); b.setImageResource(drawable); b.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        b.setBackground(circle(0x660E1214,0x55FFFFFF,1)); b.setPadding(dp(11),dp(11),dp(11),dp(11));
        b.setContentDescription(description); return b;
    }
    private ImageButton sideButton(int drawable,String description) {
        ImageButton b=new ImageButton(this); b.setImageResource(drawable); b.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        b.setBackground(rounded(0x33FFFFFF,15,0x66FFFFFF,1)); b.setPadding(dp(12),dp(12),dp(12),dp(12));
        b.setContentDescription(description); return b;
    }

    private void buildUi() {
        root = new FrameLayout(this); root.setBackgroundColor(Color.BLACK); setContentView(root);
        previewFrame = new FrameLayout(this);
        root.addView(previewFrame, new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        root.addOnLayoutChangeListener((view,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom) -> {
            if(right-left!=oldRight-oldLeft || bottom-top!=oldBottom-oldTop) updatePreviewBounds();
        });
        preview = new TextureView(this); previewFrame.addView(preview, new FrameLayout.LayoutParams(-1,-1));
        preview.setOnTouchListener(this::handlePreviewTouch);
        shade=new CameraShadeView(this); previewFrame.addView(shade,new FrameLayout.LayoutParams(-1,-1));
        grid = new GridOverlay(this); previewFrame.addView(grid,new FrameLayout.LayoutParams(-1,-1)); grid.setVisibility(settings.grid()?View.VISIBLE:View.GONE);
        focusIndicator=new FocusIndicatorView(this); previewFrame.addView(focusIndicator,new FrameLayout.LayoutParams(-1,-1));
        exposureRuler=new ExposureRulerView(this); exposureRuler.setVisibility(View.GONE);
        flashButton = iconButton(R.drawable.ic_flash,"后置补光灯"); flashButton.setOnClickListener(v -> { if (engine!=null) { engine.toggleTorch(); updateFlashButton(); } });
        settingsButton = iconButton(R.drawable.ic_settings_tune,"拍摄设置"); settingsButton.setOnClickListener(v -> showSettings());
        LinearLayout topLeft = new LinearLayout(this); topLeft.setOrientation(LinearLayout.VERTICAL);
        LinearLayout first = new LinearLayout(this); first.setGravity(Gravity.CENTER_VERTICAL);
        toolIconGroup=first;
        first.addView(flashButton,new LinearLayout.LayoutParams(dp(38),dp(38)));
        LinearLayout.LayoutParams settingsParams=new LinearLayout.LayoutParams(dp(38),dp(38)); settingsParams.leftMargin=dp(7);
        first.addView(settingsButton,settingsParams); topLeft.addView(first);
        qualityText = label("1080p / 30fps",11); qualityText.setTypeface(null,Typeface.BOLD); qualityText.setPadding(dp(7),dp(3),dp(7),dp(3));
        qualityText.setBackground(rounded(0x8C0B1011,7,0,0));
        LinearLayout.LayoutParams qualityParams=new LinearLayout.LayoutParams(-2,-2); qualityParams.topMargin=dp(2); topLeft.addView(qualityText,qualityParams);
        FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT); tl.setMargins(dp(21),dp(29),0,0); root.addView(topLeft,tl);
        topLeftControls=topLeft;
        LinearLayout topRight = new LinearLayout(this); topRight.setOrientation(LinearLayout.VERTICAL); topRight.setGravity(Gravity.RIGHT);
        stateText = label("待命 · 未预拍摄",11); stateText.setTypeface(null,Typeface.BOLD); stateText.setGravity(Gravity.CENTER);
        stateText.setPadding(dp(10),dp(3),dp(10),dp(3)); stateText.setBackground(rounded(0xA30B1011,10,0,0));
        topRight.addView(stateText,new LinearLayout.LayoutParams(-2,-2));
        edgeText=label("回溯 30 秒 · 点击开始",11); edgeText.setGravity(Gravity.RIGHT); edgeText.setTypeface(null,Typeface.BOLD);
        LinearLayout.LayoutParams edgeParams=new LinearLayout.LayoutParams(-2,-2); edgeParams.topMargin=dp(2); topRight.addView(edgeText,edgeParams);
        timerText = label("00:00",16); timerText.setGravity(Gravity.RIGHT); timerText.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
        LinearLayout.LayoutParams timerParams = new LinearLayout.LayoutParams(-2,-2); timerParams.topMargin=dp(1); topRight.addView(timerText,timerParams);
        FrameLayout.LayoutParams tr = new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.RIGHT); tr.setMargins(0,dp(29),dp(21),0); root.addView(topRight,tr);
        topRightControls=topRight;
        mainButton = new CaptureShutterView(this); mainButton.setOnClickListener(v -> advance());
        cancelButton = sideButton(R.drawable.ic_close,"取消预拍摄"); cancelButton.setOnClickListener(v -> { if (state==State.PRE) finishCapture(false,"预拍摄已取消"); });
        flipButton = sideButton(R.drawable.ic_flip_camera,"切换前后摄像头"); flipButton.setOnClickListener(v -> flip());
        albumButton = sideButton(R.drawable.ic_gallery,"打开系统相册"); albumButton.setOnClickListener(v -> openGallery());
        zoomBar = new ZoomBarView(this);
        zoomBar.setListener(new ZoomBarView.Listener() {
            @Override public void onZoom(float value, boolean dragging) {
                if (engine==null) return;
                engine.zoomTo(value); zoomBar.setCurrent(engine.zoom()); updatePreviewMirror();
                if (dragging) { compass.setZoom(engine.zoom()); compass.setVisibility(View.VISIBLE); }
            }
            @Override public void onDragEnd() { compass.setVisibility(View.GONE); if(engine!=null) engine.logZoom(); }
        });
        compass = new ZoomCompassView(this); compass.setVisibility(View.GONE);
        layoutControls(); updateUi();
    }

    private boolean handlePreviewTouch(View view,MotionEvent event) {
        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchStartX=event.getX(); touchStartY=event.getY();
                touchStartExposure=engine==null?0f:engine.exposureEv();
                exposureDragging=false;
                root.removeCallbacks(hideExposure);
                return true;
            case MotionEvent.ACTION_MOVE:
                if(engine==null || state==State.SAVING || !engine.exposureAvailable()) return true;
                float dx=event.getX()-touchStartX,dy=event.getY()-touchStartY;
                if(!exposureDragging && Math.abs(dy)>dp(12) && Math.abs(dy)>Math.abs(dx)*1.2f) exposureDragging=true;
                if(exposureDragging) {
                    // 130dp of travel per EV keeps the 1/6 EV steps of this sensor distinguishable
                    // instead of jumping several steps on a small finger movement.
                    engine.setExposureEv(touchStartExposure-dy/dp(130));
                    exposureRuler.setExposure(engine.exposureEv(),engine.minExposureEv(),engine.maxExposureEv());
                    exposureRuler.setVisibility(View.VISIBLE);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if(exposureDragging) {
                    if(engine!=null) engine.logExposure();
                    root.postDelayed(hideExposure,900);
                } else if(engine!=null && state!=State.SAVING && Math.abs(event.getX()-touchStartX)<dp(15) && Math.abs(event.getY()-touchStartY)<dp(15)) {
                    engine.focus(event.getX()/view.getWidth(),event.getY()/view.getHeight());
                    focusIndicator.show(event.getX(),event.getY());
                }
                exposureDragging=false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                exposureDragging=false; exposureRuler.setVisibility(View.GONE); return true;
            default: return true;
        }
    }

    private void layoutControls() {
        for (View view : new View[]{mainButton,cancelButton,flipButton,albumButton,zoomBar,compass,exposureRuler}) if (view.getParent() instanceof ViewGroup) ((ViewGroup)view.getParent()).removeView(view);
        boolean landscape = getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        zoomBar.setVertical(landscape);
        topLeftControls.removeAllViews();
        toolIconGroup.removeAllViews();
        topLeftControls.setOrientation(landscape?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        topLeftControls.setGravity(landscape?Gravity.TOP:Gravity.CENTER_VERTICAL);
        toolIconGroup.setOrientation(landscape?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qualityPosition=new LinearLayout.LayoutParams(-2,-2);
        if(landscape) {
            topLeftControls.addView(qualityText,qualityPosition);
            toolIconGroup.addView(settingsButton,new LinearLayout.LayoutParams(dp(38),dp(38)));
            LinearLayout.LayoutParams flashPosition=new LinearLayout.LayoutParams(dp(38),dp(38)); flashPosition.topMargin=dp(8);
            toolIconGroup.addView(flashButton,flashPosition);
            LinearLayout.LayoutParams iconPosition=new LinearLayout.LayoutParams(-2,-2); iconPosition.topMargin=dp(8);
            topLeftControls.addView(toolIconGroup,iconPosition);
        } else {
            toolIconGroup.addView(flashButton,new LinearLayout.LayoutParams(dp(38),dp(38)));
            LinearLayout.LayoutParams settingsPosition=new LinearLayout.LayoutParams(dp(38),dp(38)); settingsPosition.leftMargin=dp(7);
            toolIconGroup.addView(settingsButton,settingsPosition);
            topLeftControls.addView(toolIconGroup,new LinearLayout.LayoutParams(-2,-2));
            qualityPosition.leftMargin=dp(8);
            topLeftControls.addView(qualityText,qualityPosition);
        }
        FrameLayout.LayoutParams toolsPosition=new FrameLayout.LayoutParams(-2,-2,landscape?Gravity.BOTTOM|Gravity.LEFT:Gravity.TOP|Gravity.LEFT);
        toolsPosition.setMargins(dp(landscape?18:21),landscape?0:dp(7),0,landscape?dp(23):0);
        topLeftControls.setLayoutParams(toolsPosition);
        FrameLayout.LayoutParams statusPosition=new FrameLayout.LayoutParams(-2,-2,landscape?Gravity.TOP|Gravity.LEFT:Gravity.TOP|Gravity.RIGHT);
        statusPosition.setMargins(landscape?dp(18):0,landscape?dp(29):dp(7),landscape?0:dp(21),0);
        topRightControls.setLayoutParams(statusPosition);
        topRightControls.setGravity(landscape?Gravity.LEFT:Gravity.RIGHT);
        if (!landscape) {
            place(mainButton,dp(82),dp(82),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,0,0,0,dp(12));
            place(cancelButton,dp(48),dp(48),Gravity.BOTTOM|Gravity.LEFT,dp(29),0,0,dp(29));
            place(flipButton,dp(48),dp(48),Gravity.BOTTOM|Gravity.RIGHT,0,0,dp(29),dp(29));
            place(albumButton,dp(48),dp(48),Gravity.BOTTOM|Gravity.LEFT,dp(29),0,0,dp(29));
            place(zoomBar,dp(220),dp(52),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,0,0,0,dp(126));
            place(compass,dp(220),dp(58),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,0,0,0,dp(169));
            place(exposureRuler,dp(96),dp(252),Gravity.RIGHT|Gravity.CENTER_VERTICAL,0,0,dp(14),0);
        } else {
            place(mainButton,dp(82),dp(82),Gravity.RIGHT|Gravity.CENTER_VERTICAL,0,0,dp(12),0);
            place(cancelButton,dp(48),dp(48),Gravity.RIGHT|Gravity.BOTTOM,0,0,dp(29),dp(24));
            place(flipButton,dp(48),dp(48),Gravity.RIGHT|Gravity.TOP,0,dp(29),dp(29),0);
            place(albumButton,dp(48),dp(48),Gravity.RIGHT|Gravity.BOTTOM,0,0,dp(29),dp(24));
            place(zoomBar,dp(68),dp(220),Gravity.RIGHT|Gravity.CENTER_VERTICAL,0,0,dp(116),0);
            place(compass,dp(180),dp(58),Gravity.RIGHT|Gravity.CENTER_VERTICAL,0,0,dp(221),0);
            place(exposureRuler,dp(96),dp(252),Gravity.RIGHT|Gravity.CENTER_VERTICAL,0,0,dp(236),0);
        }
    }
    private void updatePreviewBounds() {
        if (root==null || previewFrame==null || root.getWidth()==0 || root.getHeight()==0) return;
        int screenWidth=root.getWidth(), screenHeight=root.getHeight();
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        int frameWidth,frameHeight;
        if (landscape ? screenWidth*9L>screenHeight*16L : screenWidth*16L>screenHeight*9L) {
            frameHeight=screenHeight;
            frameWidth=Math.round(screenHeight*(landscape?16f/9f:9f/16f));
        } else {
            frameWidth=screenWidth;
            frameHeight=Math.round(screenWidth*(landscape?9f/16f:16f/9f));
        }
        FrameLayout.LayoutParams current=(FrameLayout.LayoutParams)previewFrame.getLayoutParams();
        int gravity=landscape?Gravity.LEFT|Gravity.CENTER_VERTICAL:Gravity.TOP|Gravity.CENTER_HORIZONTAL;
        int topMargin=landscape?0:Math.min(screenHeight-frameHeight,dp(72));
        int leftMargin=landscape?Math.round((screenWidth-frameWidth)*.625f):0;
        if(current.width==frameWidth && current.height==frameHeight && current.gravity==gravity && current.topMargin==topMargin && current.leftMargin==leftMargin) return;
        FrameLayout.LayoutParams bounds=new FrameLayout.LayoutParams(frameWidth,frameHeight,gravity);
        bounds.topMargin=topMargin;
        bounds.leftMargin=leftMargin;
        previewFrame.setLayoutParams(bounds);
        RcLog.i("preview","viewport="+frameWidth+"x"+frameHeight+" screen="+screenWidth+"x"+screenHeight+" landscape="+landscape+" top="+topMargin+" left="+leftMargin);
        preview.post(this::updatePreviewMirror);
    }
    private void place(View v,int w,int h,int gravity,int l,int t,int r,int b) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w,h,gravity); p.setMargins(l,t,r,b); previewFrame.addView(v,p);
    }

    private void updateUi() {
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        stateText.setGravity(landscape?Gravity.LEFT|Gravity.CENTER_VERTICAL:Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        stateText.setPadding(landscape?0:dp(10),dp(3),landscape?0:dp(10),dp(3));
        edgeText.setGravity(landscape?Gravity.LEFT:Gravity.RIGHT);
        timerText.setGravity(landscape?Gravity.LEFT:Gravity.RIGHT);
        edgeText.setPadding(0,0,landscape?0:dp(10),0);
        switch (state) {
            case IDLE: stateText.setText(landscape?"待命\n未预拍摄":"● 待命"); edgeText.setText(landscape?"回溯 "+settings.lookback()+" 秒\n点击开始":"回溯 "+settings.lookback()+" 秒 · 点击开始"); edgeText.setVisibility(View.VISIBLE); timerText.setVisibility(View.GONE); mainButton.setPhase(CaptureShutterView.IDLE); cancelButton.setVisibility(View.GONE); break;
            case PRE: stateText.setText("● 预拍摄中"); edgeText.setVisibility(View.GONE); timerText.setVisibility(View.VISIBLE); mainButton.setPhase(CaptureShutterView.PRE); cancelButton.setVisibility(View.VISIBLE); break;
            case RECORDING: stateText.setText("● 录制中"); edgeText.setVisibility(View.GONE); timerText.setVisibility(View.VISIBLE); mainButton.setPhase(CaptureShutterView.RECORDING); cancelButton.setVisibility(View.GONE); break;
            case SAVING: stateText.setText("保存中…"); edgeText.setVisibility(View.GONE); timerText.setVisibility(View.GONE); mainButton.setPhase(CaptureShutterView.SAVING); cancelButton.setVisibility(View.GONE); break;
        }
        stateText.setTextColor(state==State.PRE?0xFFF4BD84:state==State.RECORDING?0xFFFF8D8E:Color.WHITE);
        mainButton.setEnabled(state!=State.SAVING);
        flipButton.setEnabled(state==State.IDLE);
        albumButton.setVisibility(state==State.IDLE?View.VISIBLE:View.GONE);
        String quality=engine==null?"1080p / 30fps":engine.qualityLabel();
        qualityText.setText(quality.replace(" / ","\n")+(settings.hdr()?"\nHDR":""));
        grid.setVisibility(settings.grid()?View.VISIBLE:View.GONE);
        if (engine!=null) { flashButton.setVisibility(View.VISIBLE); flashButton.setEnabled(engine.hasTorch()); flashButton.setAlpha(engine.hasTorch()?1f:.4f); updateFlashButton(); zoomBar.setRange(engine.minZoom(),engine.maxZoom()); zoomBar.setCurrent(engine.zoom()); }
        if (state==State.PRE || state==State.RECORDING) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        RcLog.i("state", state.name());
    }
    private void updateFlashButton() {
        boolean lit=engine!=null && engine.torchOn();
        flashButton.setImageTintList(ColorStateList.valueOf(lit?0xFFF0AF51:Color.WHITE));
        flashButton.setContentDescription(engine!=null && !engine.hasTorch()?"当前镜头不支持补光灯":lit?"关闭补光灯":"打开补光灯");
    }

    private void startTimer() {
        int generation = ++timerGeneration;
        displayedSeconds = -1;
        tickTimer(generation);
    }

    private void tickTimer(int generation) {
        if (generation != timerGeneration || state != State.PRE && state != State.RECORDING) return;
        long seconds;
        if (state == State.PRE) {
            seconds = Math.min(settings.lookback(), engine == null ? 0 : engine.cachedDurationUs() / 1_000_000L);
        } else {
            long elapsedUs = Math.max(0, SystemClock.elapsedRealtimeNanos() / 1000 - recordStartUs);
            seconds = (recordBaseUs + elapsedUs) / 1_000_000L;
        }
        if (seconds != displayedSeconds) {
            displayedSeconds = seconds;
            timerText.setText(formatDuration(seconds));
        }
        timerHandler.postDelayed(() -> tickTimer(generation), 200);
    }

    private static String formatDuration(long seconds) {
        if (seconds >= 3600) return String.format(Locale.US,"%02d:%02d:%02d",seconds/3600,(seconds/60)%60,seconds%60);
        return String.format(Locale.US,"%02d:%02d",seconds/60,seconds%60);
    }

    private void advance() {
        if (engine==null) { toast("相机尚未就绪"); return; }
        if (state==State.IDLE) {
            try { engine.start(getWindowManager().getDefaultDisplay().getRotation()); state=State.PRE; updateUi(); startTimer(); }
            catch (Exception error) { RcLog.e("capture", "start failed", error); toast("无法开始预拍摄："+error.getMessage()); engine.stop(false); }
        } else if (state==State.PRE) { recordBaseUs=Math.min(settings.lookback()*1_000_000L,engine.cachedDurationUs()); recordStartUs=SystemClock.elapsedRealtimeNanos()/1000; RcLog.i("timer","record baseUs="+recordBaseUs); engine.trigger(); state=State.RECORDING; updateUi(); startTimer(); }
        else if (state==State.RECORDING) finishCapture(true,"正在保存视频");
    }
    private void finishCapture(boolean save,String message) { if (state!=State.PRE && state!=State.RECORDING) return; timerGeneration++; state=State.SAVING; updateUi(); toast(message); engine.stop(save); }

    private void flip() { if (state!=State.IDLE || engine==null) return; front=!front; engine.open(front); updatePreviewMirror(); updateUi(); }
    private void updatePreviewMirror() {
        if (preview==null || preview.getWidth()==0 || engine==null) return;
        int w=preview.getWidth(), h=preview.getHeight();
        android.util.Size video=engine.previewSize();
        int displayDegrees=getWindowManager().getDefaultDisplay().getRotation()*90;
        int sensorDegrees=engine.sensorOrientation();
        int relativeDegrees=(sensorDegrees-displayDegrees*(front?1:-1)+360)%360;
        boolean axesSwapped=relativeDegrees%180!=0;
        // TextureView compensates sensor orientation, but not display rotation. Correct
        // both axes before rotating, then center-crop at one uniform image scale.
        float sx,sy;
        if(sensorDegrees%180==0) {
            sx=(float)w/(axesSwapped?video.getWidth():video.getHeight());
            sy=(float)h/(axesSwapped?video.getHeight():video.getWidth());
        } else {
            sx=(float)w/(axesSwapped?video.getHeight():video.getWidth());
            sy=(float)h/(axesSwapped?video.getWidth():video.getHeight());
        }
        float fill=Math.max(sx,sy);
        float extra=engine.zoom()/Math.max(1f,engine.hardwareMaxZoom());
        fill*=Math.max(1f,extra);
        float centerX=w/2f,centerY=h/2f;
        Matrix m=new Matrix();
        if(axesSwapped) m.setScale(fill/sx,fill/sy,centerX,centerY);
        else m.setScale((float)h/w*fill/sy,(float)w/h*fill/sx,centerX,centerY);
        m.postRotate(-displayDegrees,centerX,centerY);
        preview.setTransform(m);
    }
    private void openGallery() {
        try {
            Intent intent = null;
            if (android.os.Build.MANUFACTURER.equalsIgnoreCase("Xiaomi")) intent = getPackageManager().getLaunchIntentForPackage("com.miui.gallery");
            if (intent == null) intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY);
            if (intent.resolveActivity(getPackageManager()) == null && lastUri != null) intent = new Intent(Intent.ACTION_VIEW).setDataAndType(lastUri,"video/mp4");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); startActivity(intent);
        } catch (Exception error) { RcLog.e("gallery", "launch failed", error); toast("无法打开系统相册"); }
    }

    private void showSettings() {
        if (activeSettingsSheet!=null && activeSettingsSheet.isShowing()) return;
        activeSettingsSheet=new SettingsSheet(this,settings,engine,front,state!=State.IDLE,() -> { updateUi(); updatePreviewMirror(); },this::showHelp);
        activeSettingsSheet.show();
    }
    private void showHelp() {
        if(activeHelpSheet!=null && activeHelpSheet.isShowing()) return;
        activeHelpSheet=new HelpSheet(this,settings,()->preview.post(this::maybeStartAutoPreCapture));
        activeHelpSheet.show();
    }
    private void maybeShowFirstRunHelp() {
        if(helpPromptedThisLaunch || settings.skipHelp() || !hasWindowFocus()) return;
        helpPromptedThisLaunch=true;
        showHelp();
    }
    private void maybeStartAutoPreCapture() {
        if(!autoPrePending || engine==null || !engine.isCameraReady() || state!=State.IDLE || !hasWindowFocus()) return;
        if(activeHelpSheet!=null && activeHelpSheet.isShowing() || activeSettingsSheet!=null && activeSettingsSheet.isShowing()) return;
        autoPrePending=false;
        if(!settings.autoPreCapture()) return;
        RcLog.i("capture","automatic pre-capture at application launch front="+front+" quality="+settings.quality());
        advance();
    }

    @Override public boolean onKeyDown(int keyCode,KeyEvent event) {
        if (keyCode==KeyEvent.KEYCODE_VOLUME_UP || keyCode==KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!volumePressed && event.getRepeatCount()==0) { volumePressed=true; RcLog.i("input", "volume key="+keyCode+" state="+state); advance(); }
            return true;
        }
        return super.onKeyDown(keyCode,event);
    }
    @Override public boolean onKeyUp(int keyCode,KeyEvent event) { if (keyCode==KeyEvent.KEYCODE_VOLUME_UP || keyCode==KeyEvent.KEYCODE_VOLUME_DOWN) { volumePressed=false; return true; } return super.onKeyUp(keyCode,event); }
    @Override protected void onPause() { super.onPause(); volumePressed=false; root.removeCallbacks(hideExposure); exposureRuler.setVisibility(View.GONE); if (state==State.PRE) finishCapture(false,"预拍摄中断"); else if (state==State.RECORDING) finishCapture(true,"拍摄中断，正在保存"); if(engine!=null) engine.closeCamera(); RcLog.i("lifecycle", "pause state="+state); }
    @Override protected void onResume() { super.onResume(); if(engine!=null && preview.isAvailable() && state==State.IDLE) engine.ensureOpen(front); }
    @Override public void onWindowFocusChanged(boolean hasFocus) { super.onWindowFocusChanged(hasFocus); if(hasFocus && engine!=null && engine.isCameraOpen()) {maybeShowFirstRunHelp(); maybeStartAutoPreCapture();} }
    @Override protected void onDestroy() { autoPrePending=false; timerGeneration++; timerHandler.removeCallbacksAndMessages(null); if(activeHelpSheet!=null) activeHelpSheet.dismiss(); if(activeSettingsSheet!=null) activeSettingsSheet.dismiss(); if(engine!=null) engine.closeCamera(); super.onDestroy(); }
    @Override public void onConfigurationChanged(Configuration configuration) { super.onConfigurationChanged(configuration); configureSystemBars(); layoutControls(); updateUi(); shade.refreshOrientation(); root.post(this::updatePreviewBounds); updatePreviewMirror(); boolean helpWasShowing=activeHelpSheet!=null && activeHelpSheet.isShowing(); boolean skipChecked=helpWasShowing && activeHelpSheet.skipChecked(); if(helpWasShowing) {activeHelpSheet.dismiss(); activeHelpSheet=null;} if(activeSettingsSheet!=null && activeSettingsSheet.isShowing()) {activeSettingsSheet.dismiss(); activeSettingsSheet=null; showSettings();} if(helpWasShowing) {showHelp(); activeHelpSheet.setSkipChecked(skipChecked);} RcLog.i("ui", "orientation="+configuration.orientation); }
    @Override public void onError(String message) { RcLog.w("ui", message); if(state==State.RECORDING) finishCapture(true,message+"，正在保存"); else if(state==State.PRE) finishCapture(false,message); else { state=State.IDLE; updateUi(); toast(message); } }
    @Override public void onSaved(Uri uri) { lastUri=uri; state=State.IDLE; updateUi(); if(hasWindowFocus() && preview.isAvailable()) engine.ensureOpen(front); toast("视频已保存到 RetroCamera"); }
    @Override public void onDiscarded() { state=State.IDLE; updateUi(); if(hasWindowFocus() && preview.isAvailable()) engine.ensureOpen(front); }
    @Override public void onAudioUnavailable() { toast("麦克风暂不可用，画面继续录制"); }
    @Override public void onCameraReady() { if (probeZoom > 0f && engine != null) { float z = probeZoom; probeZoom = -1f; RcLog.i("probe", "applying probeZoom=" + z); engine.zoomTo(z); } if (probeSweep != null && engine != null) preview.post(this::advanceProbeSweep); updateUi(); updatePreviewMirror(); preview.post(()->{maybeShowFirstRunHelp(); maybeStartAutoPreCapture();}); }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!BuildConfig.DEBUG) return;
        setIntent(intent);
        // Lets a test inject another sweep into the running session, so two arrival paths at the
        // same exposure stop can be compared without restarting the camera.
        String sweep = intent.getStringExtra("probeSweep");
        if (sweep != null && !sweep.isEmpty() && engine != null) {
            probeSweep = sweep.split(",");
            probeSweepStep = 0;
            RcLog.i("probe", "sweep injected while running: " + sweep);
            preview.post(this::advanceProbeSweep);
        }
    }

    /** Dev-only: applies the next exposure step in the sweep, 3.5s apart. */
    private void advanceProbeSweep() {
        if (probeSweep == null || probeSweepStep >= probeSweep.length || engine == null) return;
        String raw = probeSweep[probeSweepStep].trim();
        float ev;
        try { ev = Float.parseFloat(raw); } catch (NumberFormatException error) { probeSweep = null; return; }
        RcLog.i("probe", "sweep step=" + probeSweepStep + " ev=" + ev);
        engine.setExposureEv(ev);
        probeSweepStep++;
        // 900ms is short enough to act like a continuous drag rather than a sequence of jumps.
        if (probeSweepStep < probeSweep.length) preview.postDelayed(this::advanceProbeSweep, 900);
    }
    @Override public void onSettingsAdjusted(String message) { toast(message); updateUi(); }
    private void toast(String value) { Toast.makeText(this,value,Toast.LENGTH_SHORT).show(); }
}
