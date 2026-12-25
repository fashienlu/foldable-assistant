package com.bliss.headless;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Upgrade receiver only records state and posts a user-visible prompt; it starts nothing. */
public final class SessionRecoveryReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            SessionRecovery.onPackageReplaced(context);
        } else if (SessionRecovery.ACTION_DEFER.equals(intent.getAction())) {
            SessionRecovery.defer(context);
        } else if (SessionRecovery.ACTION_CANCEL.equals(intent.getAction())) {
            SessionRecovery.cancel(context);
        }
    }
}
