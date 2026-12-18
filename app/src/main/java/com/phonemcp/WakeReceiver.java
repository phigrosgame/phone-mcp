package com.phonemcp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Does nothing but start the app's process. The Shizuku guard sends it when the system has
 * killed the app, and Android then binds the accessibility service again.
 */
public class WakeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        PhoneService.log("被守護叫醒");
    }
}
