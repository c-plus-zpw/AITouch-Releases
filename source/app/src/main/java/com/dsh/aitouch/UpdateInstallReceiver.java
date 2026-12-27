package com.dsh.aitouch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;

/**
 * 接收本应用 PackageInstaller 会话结果。
 *
 * 普通应用没有系统安装权限：收到 PENDING_USER_ACTION 后必须打开系统确认页，
 * 由用户点“安装/更新”；这里不绕过也不伪造系统确认。
 */
public final class UpdateInstallReceiver extends BroadcastReceiver {
    static final String ACTION_STATUS = "com.dsh.aitouch.action.UPDATE_INSTALL_STATUS";

    @Override
    public void onReceive(Context c, Intent i) {
        if (c == null || i == null) return;
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm;
            if (Build.VERSION.SDK_INT >= 33) {
                confirm = i.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            } else {
                confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
            }
            if (confirm != null) {
                try {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(confirm);
                    return;
                } catch (Throwable t) {
                    Toast.makeText(c, "无法打开系统安装界面，请回到 AI 触控重试",
                            Toast.LENGTH_LONG).show();
                    return;
                }
            }
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(c, "AI 触控已更新", Toast.LENGTH_LONG).show();
            return;
        }
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(c, "已取消安装更新", Toast.LENGTH_SHORT).show();
            return;
        }
        String msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (msg == null || msg.isEmpty()) msg = "系统安装器返回错误 " + status;
        Toast.makeText(c, "安装更新失败：" + msg, Toast.LENGTH_LONG).show();
    }
}
