package com.iamkinghabib.androfall;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** External stop switch (e.g. automation apps): halts the task and the cursor. */
public class StopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        AgentEngine.stop("Stop received.");
        OverlayService.start(context, OverlayService.ACTION_STOP);
    }
}
