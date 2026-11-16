package com.gathin.tvhome;

import android.service.notification.NotificationListenerService;

/**
 * Lets Home see what is playing ("Sedang dimainkan" in the Recent row): Android shows other apps'
 * media sessions only to an enabled notification listener. It reads no notifications and does
 * nothing on its own. Enable once over adb:
 *   cmd notification allow_listener com.gathin.tvhome/com.gathin.tvhome.MediaListener
 */
public class MediaListener extends NotificationListenerService {
}
