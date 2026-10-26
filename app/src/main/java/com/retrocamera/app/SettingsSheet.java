package com.retrocamera.app;

import android.app.Activity;
import android.app.Dialog;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Arrays;
import java.util.function.Consumer;

/** Dark bottom/side settings sheet corresponding to the HTML interaction mockup. */
final class SettingsSheet {
    private final Activity activity;
    private final AppSettings settings;
    private final CaptureEngine engine;
    private final boolean front;
    private final Runnable onChanged;
    private final Runnable onHelpRequested;
    private final Dialog dialog;
    private final LinearLayout rows;
    private final boolean landscape;
    private final boolean locked;

    SettingsSheet(Activity activity,AppSettings settings,CaptureEngine engine,boolean front,boolean locked,Runnable onChanged,Runnable onHelpRequested) {
        this.activity=activity; this.settings=settings; this.engine=engine; this.front=front; this.onChanged=onChanged;
        this.onHelpRequested=onHelpRequested;
        this.locked=locked;
        landscape=activity.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        dialog=new Dialog(activity,android.R.style.Theme_Translucent_NoTitleBar);
        dialog.setCanceledOnTouchOutside(true);
        LinearLayout sheet=new LinearLayout(activity); sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(landscape?20:24),dp(landscape?18:23),dp(landscape?20:24),dp(landscape?20:30));
        sheet.setBackground(shape(0xFF1B2325,landscape?new float[]{dp(22),dp(22),0,0,0,0,dp(22),dp(22)}:new float[]{dp(25),dp(25),dp(25),dp(25),0,0,0,0}));
        LinearLayout header=new LinearLayout(activity); header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heading=new LinearLayout(activity); heading.setOrientation(LinearLayout.VERTICAL);
        TextView title=label("拍摄设置",19,Color.WHITE); title.setTypeface(null,Typeface.BOLD);
        heading.addView(title);
        heading.addView(label("设置更改后自动保存",10,0xFF90A1A1));
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        TextView close=label("×",24,Color.WHITE); close.setGravity(Gravity.CENTER);
        close.setBackground(shape(0xFF364044,dp(30))); close.setContentDescription("关闭设置");
        header.addView(close,new LinearLayout.LayoutParams(dp(32),dp(32))); close.setOnClickListener(v->dialog.dismiss());
        sheet.addView(header,new LinearLayout.LayoutParams(-1,dp(48)));
        ScrollView scroll=new ScrollView(activity); scroll.setFillViewport(false); scroll.setVerticalScrollBarEnabled(false);
        rows=new LinearLayout(activity); rows.setOrientation(LinearLayout.VERTICAL); scroll.addView(rows);
        sheet.addView(scroll,new LinearLayout.LayoutParams(-1,landscape?0:Math.min(dp(590),(int)(activity.getResources().getDisplayMetrics().heightPixels*.70f)),landscape?1:0));
        dialog.setContentView(sheet);
        render();
    }

    void show() {
        dialog.show();
        Window window=dialog.getWindow(); if(window==null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        transparentStatusBar(window);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams params=window.getAttributes(); params.dimAmount=.68f;
        params.gravity=landscape?Gravity.RIGHT:Gravity.BOTTOM;
        params.width=landscape?dp(340):WindowManager.LayoutParams.MATCH_PARENT;
        params.height=landscape?WindowManager.LayoutParams.MATCH_PARENT:WindowManager.LayoutParams.WRAP_CONTENT;
        window.setAttributes(params);
    }
    boolean isShowing() {return dialog.isShowing();}
    void dismiss() {dialog.dismiss();}

    private void render() {
        rows.removeAllViews();
        selectRow("回溯时长","只保留最近一段",settings.lookback()+" 秒",!locked,
                new String[]{"10 秒","15 秒","30 秒","60 秒"},i->settings.lookback(new int[]{10,15,30,60}[i]));
        toggleRow("启动自动预拍摄","下次打开应用时自动开始；保存或取消后仍需手动开始",settings.autoPreCapture(),true,settings::autoPreCapture);
        String[] qualities=engine==null?new String[]{"1080p30"}:engine.availableQualities();
        String[] cameraQualities=engine==null?new String[]{"1080p30"}:engine.cameraQualities();
        String[] shownQualities=new String[cameraQualities.length];
        for(int i=0;i<cameraQualities.length;i++) shownQualities[i]=qualityName(cameraQualities[i])
                +(Arrays.asList(qualities).contains(cameraQualities[i])?"":" · 当前组合不可用");
        selectRow("分辨率与帧率",null,qualityName(settings.quality()),!locked && qualities.length>0,
                shownQualities,i->{
                    if(!Arrays.asList(qualities).contains(cameraQualities[i])) {toast("当前保存方式不支持此画质"); return;}
                    settings.quality(cameraQualities[i]); if(engine!=null) engine.open(front);
                });
        boolean hevcAvailable=engine!=null && engine.encoderSupports(true,engine.previewSize(),settings.quality().endsWith("60")?60:30);
        selectRow("视频保存方式","两种都是 MP4 文件",settings.hevc()?"节省空间（MP4）":"兼容优先（MP4）",!locked,
                hevcAvailable?new String[]{"兼容优先（MP4）","节省空间（MP4）"}:new String[]{"兼容优先（MP4）"},i->{
                    if(i==0 && settings.hdr()) { toast("HDR 视频需要 H.265，请先关闭 HDR"); return; }
                    settings.hevc(i==1);
                });
        TextView saveHint=label("兼容优先更容易在其他设备播放；节省空间通常文件更小，但部分旧设备可能无法播放。",11,0xFF90A1A1);
        saveHint.setLineSpacing(dp(2),1f);
        LinearLayout.LayoutParams saveHintParams=new LinearLayout.LayoutParams(-1,-2);
        saveHintParams.topMargin=dp(2); saveHintParams.bottomMargin=dp(12);
        rows.addView(saveHint,saveHintParams);
        boolean hdrAvailable=engine!=null && engine.hdrAvailable();
        toggleRow("HDR",hdrAvailable?null:"当前镜头不可用",settings.hdr(),!locked && hdrAvailable,value->{
            settings.hdr(value); if(value) { settings.hevc(true); toast("HDR 使用 HLG10 / H.265 MP4"); }
            if(engine!=null) engine.open(front);
        });
        toggleRow("录制声音",null,settings.audio(),!locked,settings::audio);
        boolean stabAvailable=engine!=null && engine.stabilizationAvailable();
        String stabNote=!stabAvailable?"当前镜头不可用":engine.previewStabilizationAvailable()?"取景与成片同步防抖":"成片防抖；取景可能不支持";
        toggleRow("视频防抖",stabNote,settings.stabilization(),!locked && stabAvailable,value->{settings.stabilization(value); engine.refreshCaptureControls();});
        toggleRow("动态对焦","开启后持续自动对焦；关闭后可点击对焦",settings.dynamicFocus(),!locked,value->{settings.dynamicFocus(value); if(engine!=null) engine.refreshCaptureControls();});
        toggleRow("镜像成片","仅前置摄像头",settings.mirrorOutput(),!locked,value->{
            settings.mirrorOutput(value);
            if(front && value && settings.hdr()) {settings.hdr(false); toast("前置镜像成片暂不支持 HDR，已关闭 HDR");}
        });
        toggleRow("辅助线","只显示在取景画面；拍摄中也可调整",settings.grid(),true,settings::grid);
        LinearLayout helpRow=baseRow("查看使用说明","预拍摄、录制与保存的操作示例",true);
        TextView arrow=label("›",23,0xFFF2AD73); arrow.setGravity(Gravity.CENTER);
        helpRow.addView(arrow,new LinearLayout.LayoutParams(dp(30),dp(38)));
        helpRow.setOnClickListener(v->onHelpRequested.run());
        TextView version=label("RetroCamera · v"+appVersion(),11,0xFF90A1A1);
        version.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams versionParams=new LinearLayout.LayoutParams(-1,dp(40));
        versionParams.topMargin=dp(8);
        rows.addView(version,versionParams);
    }

    private String appVersion() {
        try { return activity.getPackageManager().getPackageInfo(activity.getPackageName(),0).versionName; }
        catch (android.content.pm.PackageManager.NameNotFoundException error) { return "1.0"; }
    }

    private interface Pick { void at(int index); }
    private void selectRow(String name,String note,String value,boolean enabled,String[] choices,Pick pick) {
        LinearLayout row=baseRow(name,note,enabled);
        TextView selected=label(value,12,Color.WHITE); selected.setGravity(Gravity.CENTER);
        selected.setMinWidth(dp(110)); selected.setPadding(dp(9),dp(7),dp(9),dp(7));
        GradientDrawable box=shape(0xFF303A3D,dp(9)); box.setStroke(dp(1),0xFF526165); selected.setBackground(box);
        row.addView(selected,new LinearLayout.LayoutParams(-2,-2));
        if(enabled) row.setOnClickListener(v->{
            int selectedIndex=-1;
            for(int i=0;i<choices.length;i++) if(choices[i].equals(value) || choices[i].startsWith(value+" · ")) { selectedIndex=i; break; }
            choiceDialog(name,choices,selectedIndex,index->{pick.at(index); onChanged.run(); render();});
        });
    }
    private void toggleRow(String name,String note,boolean checked,boolean enabled,Consumer<Boolean> change) {
        LinearLayout row=baseRow(name,note,enabled);
        CheckBox box=new CheckBox(activity); box.setButtonTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{0xFFEFAC73,0xFF8D9B9C}));
        box.setChecked(checked); box.setEnabled(enabled); box.setContentDescription(name);
        row.addView(box,new LinearLayout.LayoutParams(dp(36),dp(38)));
        box.setOnCheckedChangeListener((button,value)->{change.accept(value); onChanged.run(); render();});
        if(enabled) row.setOnClickListener(v->box.setChecked(!box.isChecked()));
    }
    private LinearLayout baseRow(String name,String note,boolean enabled) {
        View line=new View(activity); line.setBackgroundColor(0x33FFFFFF);
        rows.addView(line,new LinearLayout.LayoutParams(-1,dp(1)));
        LinearLayout row=new LinearLayout(activity); row.setGravity(Gravity.CENTER_VERTICAL); row.setMinimumHeight(dp(52));
        row.setPadding(0,dp(9),0,dp(9)); row.setAlpha(enabled?1f:.45f);
        LinearLayout labels=new LinearLayout(activity); labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(label(name,13,0xFFE3E8E7));
        if(note!=null) {TextView small=label(note,10,0xFF8D9B9C); LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2); p.topMargin=dp(3); labels.addView(small,p);}
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1); lp.rightMargin=dp(10); row.addView(labels,lp);
        rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
        return row;
    }
    private void choiceDialog(String title,String[] choices,int selectedIndex,Pick pick) {
        Dialog picker=new Dialog(activity,android.R.style.Theme_Translucent_NoTitleBar);
        picker.setCanceledOnTouchOutside(true);
        LinearLayout card=new LinearLayout(activity); card.setOrientation(LinearLayout.VERTICAL); card.setPadding(dp(20),dp(16),dp(20),dp(18));
        card.setBackground(shape(0xFF1B2325,dp(18)));
        TextView heading=label(title,17,Color.WHITE); heading.setTypeface(null,Typeface.BOLD);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,dp(44)); card.addView(heading,hp);
        for(int i=0;i<choices.length;i++) {
            final int choice=i;
            boolean selected=i==selectedIndex;
            boolean unavailable=choices[i].contains("当前组合不可用");
            TextView item=label((selected?"✓  ":"     ")+choices[i],14,selected?0xFFF2AD73:0xFFE3E8E7); item.setGravity(Gravity.CENTER_VERTICAL);
            if(unavailable) item.setAlpha(.45f);
            item.setPadding(dp(10),0,dp(10),0);
            GradientDrawable background=shape(selected?0xFF40352F:0xFF303A3D,dp(9));
            if(selected) background.setStroke(dp(1),0xFFF2AD73);
            item.setBackground(background);
            item.setContentDescription(choices[i]+(selected?"，已选中":""));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,dp(44)); p.bottomMargin=dp(7); card.addView(item,p);
            item.setOnClickListener(v->{if(unavailable) {toast("当前镜头或保存方式不支持此画质"); return;} picker.dismiss(); pick.at(choice);});
        }
        picker.setContentView(card); picker.show();
        Window window=picker.getWindow(); if(window==null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        transparentStatusBar(window);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        WindowManager.LayoutParams p=window.getAttributes(); p.width=dp(300); p.height=WindowManager.LayoutParams.WRAP_CONTENT; p.gravity=Gravity.CENTER; p.dimAmount=.48f; window.setAttributes(p);
    }
    private String qualityName(String quality) {
        if(quality.startsWith("4K")) return "4K / "+quality.substring(2)+"fps";
        if(quality.startsWith("2K")) return "2K / "+quality.substring(2)+"fps";
        return "1080p / "+quality.substring(5)+"fps";
    }
    private void transparentStatusBar(Window window) {
        WindowManager.LayoutParams params=window.getAttributes();
        params.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        window.setAttributes(params);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.BLACK);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
    }
    private TextView label(String text,int sp,int color) {TextView v=new TextView(activity);v.setText(text);v.setTextColor(color);v.setTextSize(sp);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private GradientDrawable shape(int color,int radius) {GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(radius);return d;}
    private GradientDrawable shape(int color,float[] radii) {GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadii(radii);return d;}
    private int dp(float v) {return (int)(v*activity.getResources().getDisplayMetrics().density+.5f);}
    private void toast(String text) {Toast.makeText(activity,text,Toast.LENGTH_SHORT).show();}
}
