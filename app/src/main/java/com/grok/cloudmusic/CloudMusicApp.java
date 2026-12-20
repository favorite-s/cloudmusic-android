package com.grok.cloudmusic;

import android.app.Application;

/** 应用入口：只做一件事——安装诊断日志的崩溃捕获。 */
public class CloudMusicApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Diag.installCrashHandler(this);
    }
}
