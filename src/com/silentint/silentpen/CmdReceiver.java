package com.silentint.silentpen;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 通知栏「清屏」按钮的接收器。 */
public class CmdReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Intent s = new Intent(context, PenOverlayService.class);
        s.setAction(intent.getAction());
        context.startService(s);
    }
}
