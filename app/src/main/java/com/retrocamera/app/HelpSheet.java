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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** First-run guide, also available from the bottom of Settings. */
final class HelpSheet {
    private final Activity activity;
    private final AppSettings settings;
    private final Dialog dialog;
    private final CheckBox skipNextTime;
    private final boolean landscape;

    HelpSheet(Activity activity,AppSettings settings,Runnable onDismiss) {
        this.activity=activity; this.settings=settings;
        landscape=activity.getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        dialog=new Dialog(activity,android.R.style.Theme_Translucent_NoTitleBar);
        LinearLayout card=new LinearLayout(activity); card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(landscape?16:20),dp(landscape?12:18),dp(landscape?16:20),dp(landscape?12:18));
        card.setBackground(round(0xFF1B2325,dp(22)));

        LinearLayout heading=new LinearLayout(activity); heading.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(activity); icon.setImageResource(R.drawable.ic_launcher);
        heading.addView(icon,new LinearLayout.LayoutParams(dp(landscape?34:44),dp(landscape?34:44)));
        LinearLayout titles=new LinearLayout(activity); titles.setOrientation(LinearLayout.VERTICAL);
        TextView title=label("用 RetroCamera 留住精彩瞬间",landscape?16:18,Color.WHITE); title.setTypeface(null,Typeface.BOLD); titles.addView(title);
        TextView subtitle=label("先开始预拍摄，精彩出现后再决定保存",landscape?10:11,0xFFF2AD73); titles.addView(subtitle);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(0,-2,1); tp.leftMargin=dp(10); heading.addView(titles,tp);
        card.addView(heading,new LinearLayout.LayoutParams(-1,dp(landscape?40:52)));

        TextView example=label("例如拍宠物：它可能在你举起手机几分钟后，才突然做出可爱的动作。",13,0xFFE5EAE7);
        example.setLineSpacing(dp(3),1f);
        HelpTimelineView timeline=new HelpTimelineView(activity,settings.lookback());
        TextView tip=label("音量上键或下键也能依次完成这三步，适合自拍杆遥控器。预拍摄时可点取消；应用退到后台会结束拍摄。",11,0xFF9FAEAC);
        tip.setLineSpacing(dp(3),1f);
        if(landscape) {
            LinearLayout columns=new LinearLayout(activity); columns.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout visual=new LinearLayout(activity); visual.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(-1,-2); ep.topMargin=dp(7); visual.addView(example,ep);
            LinearLayout.LayoutParams tpVisual=new LinearLayout.LayoutParams(-1,dp(118)); tpVisual.topMargin=dp(9); visual.addView(timeline,tpVisual);
            ScrollView visualScroll=scroll(visual);
            columns.addView(visualScroll,new LinearLayout.LayoutParams(0,-1,1));
            LinearLayout instructions=new LinearLayout(activity); instructions.setOrientation(LinearLayout.VERTICAL);
            addSteps(instructions,tip);
            ScrollView instructionScroll=scroll(instructions);
            LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(0,-1,1.15f); ip.leftMargin=dp(18);
            columns.addView(instructionScroll,ip);
            LinearLayout.LayoutParams body=new LinearLayout.LayoutParams(-1,0,1); body.topMargin=dp(7);
            card.addView(columns,body);
        } else {
            LinearLayout content=new LinearLayout(activity); content.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams ep=new LinearLayout.LayoutParams(-1,-2); ep.topMargin=dp(18); content.addView(example,ep);
            LinearLayout.LayoutParams timelineParams=new LinearLayout.LayoutParams(-1,dp(118)); timelineParams.topMargin=dp(13); content.addView(timeline,timelineParams);
            addSteps(content,tip);
            LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,0,1); sp.topMargin=dp(8);
            card.addView(scroll(content),sp);
        }

        skipNextTime=new CheckBox(activity); skipNextTime.setText("下次不再显示"); skipNextTime.setTextColor(0xFFE5EAE7);
        skipNextTime.setTextSize(12); skipNextTime.setChecked(settings.skipHelp());
        skipNextTime.setButtonTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{0xFFF2AD73,0xFF9FAEAC}));
        TextView done=label("开始使用",14,0xFF182526); done.setTypeface(null,Typeface.BOLD); done.setGravity(Gravity.CENTER);
        done.setBackground(round(0xFFF2AD73,dp(11))); done.setOnClickListener(v->dialog.dismiss());
        if(landscape) {
            LinearLayout footer=new LinearLayout(activity); footer.setGravity(Gravity.CENTER_VERTICAL);
            footer.addView(skipNextTime,new LinearLayout.LayoutParams(0,dp(42),1));
            footer.addView(done,new LinearLayout.LayoutParams(dp(165),dp(42)));
            LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,dp(46)); fp.topMargin=dp(5); card.addView(footer,fp);
        } else {
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(42)); cp.topMargin=dp(5); card.addView(skipNextTime,cp);
            card.addView(done,new LinearLayout.LayoutParams(-1,dp(44)));
        }
        dialog.setContentView(card);
        dialog.setOnDismissListener(ignored->{settings.skipHelp(skipNextTime.isChecked()); onDismiss.run();});
    }

    void show() {
        dialog.show();
        Window window=dialog.getWindow(); if(window==null) return;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND | WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.setStatusBarColor(Color.TRANSPARENT); window.setNavigationBarColor(Color.BLACK);
        if(android.os.Build.VERSION.SDK_INT>=29) {window.setStatusBarContrastEnforced(false); window.setNavigationBarContrastEnforced(false);}
        WindowManager.LayoutParams p=window.getAttributes();
        p.layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        p.width=Math.min(dp(landscape?560:420),activity.getResources().getDisplayMetrics().widthPixels-dp(28));
        p.height=Math.min(dp(landscape?440:620),activity.getResources().getDisplayMetrics().heightPixels-dp(72));
        p.gravity=Gravity.CENTER; p.dimAmount=.72f;
        window.setAttributes(p);
    }
    boolean isShowing() {return dialog.isShowing();}
    boolean skipChecked() {return skipNextTime.isChecked();}
    void setSkipChecked(boolean value) {skipNextTime.setChecked(value);}
    void dismiss() {dialog.dismiss();}

    private ScrollView scroll(LinearLayout content) {
        ScrollView view=new ScrollView(activity); view.setVerticalScrollBarEnabled(false); view.addView(content); return view;
    }
    private void addSteps(LinearLayout content,TextView tip) {
        step(content,"1","点快门，开始预拍摄","只临时保留最近 " + settings.lookback() + " 秒。等多久都可以；此时取消，不会保存视频。");
        step(content,"2","精彩出现后，再点一次","应用会把前面保留的画面接到正式录制之前。");
        step(content,"3","拍够了，再点一次","停止并保存一个 MP4 视频，可从相册按钮查看。");
        LinearLayout.LayoutParams tipParams=new LinearLayout.LayoutParams(-1,-2); tipParams.topMargin=dp(14); tipParams.bottomMargin=dp(8); content.addView(tip,tipParams);
    }

    private void step(LinearLayout parent,String number,String title,String detail) {
        LinearLayout row=new LinearLayout(activity); row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,-2); rp.topMargin=dp(15); parent.addView(row,rp);
        TextView badge=label(number,12,0xFF152224); badge.setGravity(Gravity.CENTER); badge.setTypeface(null,Typeface.BOLD);
        badge.setBackground(round(0xFFF2AD73,dp(16)));
        row.addView(badge,new LinearLayout.LayoutParams(dp(25),dp(25)));
        LinearLayout words=new LinearLayout(activity); words.setOrientation(LinearLayout.VERTICAL);
        TextView name=label(title,13,Color.WHITE); name.setTypeface(null,Typeface.BOLD); words.addView(name);
        TextView note=label(detail,11,0xFF9FAEAC); note.setLineSpacing(dp(2),1f);
        LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,-2); np.topMargin=dp(3); words.addView(note,np);
        LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(0,-2,1); wp.leftMargin=dp(10); row.addView(words,wp);
    }
    private TextView label(String value,int sp,int color) {TextView v=new TextView(activity);v.setText(value);v.setTextSize(sp);v.setTextColor(color);v.setGravity(Gravity.CENTER_VERTICAL);return v;}
    private GradientDrawable round(int fill,int radius) {GradientDrawable d=new GradientDrawable();d.setColor(fill);d.setCornerRadius(radius);return d;}
    private int dp(float v) {return (int)(v*activity.getResources().getDisplayMetrics().density+.5f);}
}
