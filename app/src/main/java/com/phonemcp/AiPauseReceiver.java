package com.phonemcp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The 暫停 AI / 繼續 button in the notification. */
public class AiPauseReceiver extends BroadcastReceiver {
    static final String PAUSE = "com.phonemcp.AI_PAUSE";
    static final String RESUME = "com.phonemcp.AI_RESUME";

    @Override
    public void onReceive(Context context, Intent intent) {
        Presence.setPaused(PAUSE.equals(intent.getAction()));
    }
}
