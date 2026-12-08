package com.anb.gmsfix;

import android.Manifest;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.widget.RemoteViews;

import androidx.core.content.ContextCompat;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Widget màn hình chính: trạng thái FCM + nút Fix ngay. */
public class FcmWidget extends AppWidgetProvider {

    private static final String ACTION_REFRESH = BuildConfig.APPLICATION_ID + ".WIDGET_REFRESH";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent.getAction();
        if (!ACTION_REFRESH.equals(action) && !AppWidgetManager.ACTION_APPWIDGET_UPDATE.equals(action)) {
            super.onReceive(ctx, intent);
            return;
        }
        render(ctx, null);
        PendingResult pr = goAsync();
        new Thread(() -> {
            try {
                boolean hasDump = ctx.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED;
                render(ctx, FcmStatus.query(Shell.available(false), hasDump));
            } finally {
                pr.finish();
            }
        }).start();
    }

    /** status null = đang đọc. Gọi được từ MainActivity để đồng bộ ngay sau khi đọc FCM. */
    static void render(Context ctx, FcmStatus status) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, FcmWidget.class));
        if (ids.length == 0) return;

        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_fcm);
        int color;
        int icon;
        boolean healthy = false;
        if (status == null) {
            v.setTextViewText(R.id.wStatus, I18n.t("Đang đọc…"));
            v.setTextViewText(R.id.wSub, "FCM");
            color = ContextCompat.getColor(ctx, R.color.neutral);
            icon = R.drawable.ic_w_help;
        } else {
            healthy = status.state == FcmStatus.State.CONNECTED;
            v.setTextViewText(R.id.wStatus, status.label());
            v.setTextViewText(R.id.wSub, "FCM · " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()));
            color = ContextCompat.getColor(ctx, status.colorRes());
            switch (status.state) {
                case CONNECTED: icon = R.drawable.ic_w_check; break;
                case DISCONNECTED:
                case NO_SERVICE: icon = R.drawable.ic_w_cloud_off; break;
                default: icon = R.drawable.ic_w_help;
            }
            int stopped = status.stoppedApps.size();
            if (stopped > 0) {
                v.setTextViewText(R.id.wWarn, stopped + I18n.t(" app bị dừng, mất tin"));
                v.setViewVisibility(R.id.wWarn, android.view.View.VISIBLE);
            }
        }
        // Huy hiệu: vòng tròn màu trạng thái nhạt + icon cùng màu.
        v.setImageViewResource(R.id.wIcon, icon);
        v.setInt(R.id.wIcon, "setColorFilter", color);
        v.setInt(R.id.wBadge, "setColorFilter", color);
        v.setInt(R.id.wBadge, "setImageAlpha", 56);

        // Nút Fix: nhạt khi đang ổn, nổi bật khi có lỗi.
        int btnText = ContextCompat.getColor(ctx, healthy || status == null ? R.color.widget_text : R.color.widget_btn_text);
        v.setInt(R.id.wFix, "setBackgroundResource", healthy || status == null ? R.drawable.widget_btn_tonal : R.drawable.widget_btn);
        v.setTextColor(R.id.wFixText, btnText);
        v.setInt(R.id.wFixIcon, "setColorFilter", btnText);
        v.setTextViewText(R.id.wFixText, I18n.isEn() ? "Fix now" : "Fix ngay");

        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        v.setOnClickPendingIntent(R.id.wRefresh, PendingIntent.getBroadcast(ctx, 0,
                new Intent(ctx, FcmWidget.class).setAction(ACTION_REFRESH), flags));
        v.setOnClickPendingIntent(R.id.wFix, PendingIntent.getActivity(ctx, 1,
                new Intent(ctx, MainActivity.class)
                        .putExtra(MainActivity.EXTRA_FIX, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP), flags));
        v.setOnClickPendingIntent(R.id.widgetRoot, PendingIntent.getActivity(ctx, 2,
                new Intent(ctx, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags));
        mgr.updateAppWidget(ids, v);
    }
}
