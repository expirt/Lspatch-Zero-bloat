package org.lsposed.lspatch.loader;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

/**
 * Lightweight, zero-overhead NotificationListenerService embedded in meta-loader
 * so NotificationManagerService keeps the patched app's process bound in the background
 * when granted via Keep Alive & Background Grant (cmd notification allow_listener).
 */
public class DummyNotificationListenerService extends NotificationListenerService {

    private static final String TAG = "LSPatch-NotifListener";

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        Log.i(TAG, "Dummy notification listener connected - process kept alive");
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        // Zero-overhead dummy: do not inspect or store notifications
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        // Zero-overhead dummy: do nothing
    }
}
