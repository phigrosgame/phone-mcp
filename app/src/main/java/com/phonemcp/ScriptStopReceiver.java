package com.phonemcp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The "停止全部腳本" button in the notification. */
public class ScriptStopReceiver extends BroadcastReceiver {
    static final String ACTION = "com.phonemcp.STOP_SCRIPTS";

    @Override
    public void onReceive(Context context, Intent intent) {
        PhoneService s = PhoneService.instance;
        if (s != null && s.scripts != null) {
            int n = s.scripts.stopAll();
            PhoneService.log("stopped " + n + " script(s) from the notification");
        }
    }
}
