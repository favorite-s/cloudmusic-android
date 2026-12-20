package com.grok.cloudmusic;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

/** 轻触感反馈：播放、收藏、删除、切标签时震一下，接近 iOS 的轻触手感。 */
public class Haptics {

    public static void tap(Context context) {
        if (context == null) {
            return;
        }
        try {
            Vibrator vibrator = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator == null || !vibrator.hasVibrator()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(10, 80));
            } else {
                vibrator.vibrate(10);
            }
        } catch (Throwable ignored) {
        }
    }
}
