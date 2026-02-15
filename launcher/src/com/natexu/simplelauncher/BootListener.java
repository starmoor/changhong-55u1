package com.natexu.simplelauncher;

import android.content.Intent;
import android.os.IBinder;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 开机自启的钩子。YunOS 不给第三方应用发 BOOT_COMPLETED，但系统开机走到 NotificationManagerService.systemReady()
 * 时会主动绑定「设置里已启用的通知监听服务」（bindServiceAsUser + BIND_AUTO_CREATE，services.jar 反汇编确认），
 * 本应用的进程和服务就这样被拉起来。那项设置（secure 表的 enabled_notification_listeners）本应用没权限写，
 * 要靠 root：tools/tv-autostart.sh on。
 *
 * 启动逻辑必须放在 onCreate：这台固件的通知服务还是 4.3 的实现，绑定监听后不回调 onListenerConnected
 * （services.jar 中不存在该回调符号）。只借这个绑定时机，不处理任何通知。
 */
public class BootListener extends NotificationListenerService {

    @Override
    public void onCreate() {
        super.onCreate();
        Boot.syncDebug(this);
        Boot.log("自启钩子：已被系统绑定，后台拉起控制服务和 adb");
        startService(new Intent(this, ControlService.class));
        BootLauncher.onBootListenerCreated(this);
        // 系统刚起来时还在忙，和桌面一样稍等再打 DirtyCOW
        Boot.postDelayed(new Runnable() {
            @Override
            public void run() {
                Boot.startAsync(BootListener.this, 3, null);
            }
        }, 3000);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return super.onBind(intent);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
    }
}
