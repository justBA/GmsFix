package com.anb.gmsfix;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.BatteryManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Theo dõi Greezer (HyperOS) đóng băng GMS qua "dumpsys greezer" (chỉ cần quyền DUMP).
 *
 * Trên ROM CN, GMS nằm trong danh sách đen systemblack. Mỗi lần freeze có resCtrl NET_SOCKET thì socket
 * FCM bị cắt, đến khi GMS được thaw mới reconnect. Bình thường NO_RESTRICT_APP chặn việc này,
 * nhưng có những đợt kéo dài nhiều giờ GMS vẫn bị freeze liên tục (nghi do Greezer ở sleep mode).
 * Lớp này ghi lại từng đợt (thời điểm, số lần, đang sạc hay không) để lần sau có dữ liệu đúng lúc.
 */
final class GreezerWatch {

    /** "2026-12-09T07:18:57.737845 - FZ uid = 10133 pid = [...]  reason : from system caller : 1 resCtrl:SENSOR|NET_SOCKET|..." */
    private static final Pattern FZ = Pattern.compile(
            "(?m)^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2})\\.\\d+ - FZ uid = (\\d+) .*?reason : (.+?) caller : \\d+(?: resCtrl:(\\S+))?");
    /** "[com.google.android.gms] uid=10133\n    frozen=30877s  bg=63979s ..." */
    private static final Pattern RATE = Pattern.compile(
            "\\[com\\.google\\.android\\.gms] uid=\\d+\\s+frozen=(\\d+)s\\s+bg=(\\d+)s");

    static final long HOUR = 3600_000L;
    /** Từ bao nhiêu lần freeze cắt socket trong 1 giờ thì coi là một đợt. */
    static final int EPISODE_MIN = 3;
    /** Sau một đợt, bao lâu không freeze thì coi đợt đã kết thúc. */
    static final long QUIET_MS = 45 * 60_000L;
    /** Không báo lại trong khoảng này. */
    static final long REALERT_MS = 6 * HOUR;

    static final class Stats {
        int netFreezes24 = -1;    // số lần freeze có NET_SOCKET trong 24h
        int netFreezes1h = 0;
        long lastFreeze = 0;      // epoch ms
        int frozenPct = -1;       // % thời gian chạy nền bị freeze (từ lúc GMS khởi động)
        String topReason = null;

        /** Dòng ngắn cho màn hình chính, null nếu không đọc được. */
        String line() {
            if (netFreezes24 < 0) return null;
            if (netFreezes24 == 0) return I18n.t("Greezer: không đóng băng GMS trong 24h");
            String s = I18n.t("Greezer: GMS bị đóng băng ") + netFreezes24 + I18n.t(" lần/24h");
            if (frozenPct >= 0) s += " (" + frozenPct + I18n.t("% thời gian") + ")";
            if (lastFreeze > 0) s += I18n.t(", gần nhất ") + hm(lastFreeze);
            return s;
        }
    }

    private GreezerWatch() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("gmsfix", Context.MODE_PRIVATE);
    }

    /** Chạy trên thread nền. Đọc greezer, cập nhật đợt đóng băng, báo nếu cần. */
    static Stats check(Context ctx) {
        Stats st = new Stats();
        if (ctx.checkSelfPermission(android.Manifest.permission.DUMP) != PackageManager.PERMISSION_GRANTED) return st;
        int gmsUid;
        try {
            gmsUid = ctx.getPackageManager().getPackageUid("com.google.android.gms", 0);
        } catch (Exception e) {
            return st;
        }
        String out;
        try {
            out = Shell.exec(Shell.Mode.DIRECT, "dumpsys greezer").out;
        } catch (Exception e) {
            return st;
        }
        if (out == null || !out.contains("Greezer History")) return st;
        parse(out, gmsUid, System.currentTimeMillis(), st);
        updateEpisode(ctx, st);
        return st;
    }

    static void parse(String out, int gmsUid, long now, Stats st) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US); // giờ máy
        st.netFreezes24 = 0;
        java.util.Map<String, Integer> reasons = new java.util.HashMap<>();
        Matcher m = FZ.matcher(out);
        while (m.find()) {
            if (Integer.parseInt(m.group(2)) != gmsUid) continue;
            String res = m.group(4);
            if (res == null || !res.contains("NET_SOCKET")) continue;
            long t;
            try {
                Date d = f.parse(m.group(1));
                t = d == null ? 0 : d.getTime();
            } catch (Exception e) {
                continue;
            }
            if (t > now - 24 * HOUR) {
                st.netFreezes24++;
                reasons.merge(m.group(3).trim(), 1, Integer::sum);
            }
            if (t > now - HOUR) st.netFreezes1h++;
            if (t > st.lastFreeze) st.lastFreeze = t;
        }
        int best = 0;
        for (java.util.Map.Entry<String, Integer> e : reasons.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                st.topReason = e.getKey();
            }
        }
        Matcher r = RATE.matcher(out);
        if (r.find()) {
            long fz = Long.parseLong(r.group(1)), bg = Long.parseLong(r.group(2));
            if (bg > 0) st.frozenPct = (int) Math.min(100, fz * 100 / bg);
        }
    }

    /** Một đợt = từ EPISODE_MIN lần/giờ; kết thúc khi yên QUIET_MS. Ghi lịch sử lúc bắt đầu và lúc kết thúc. */
    private static void updateEpisode(Context ctx, Stats st) {
        SharedPreferences p = prefs(ctx);
        long now = System.currentTimeMillis();
        long epStart = p.getLong("gzEpStart", 0);
        SharedPreferences.Editor e = p.edit().putInt("gzLast24", st.netFreezes24).putLong("gzLastFreeze", st.lastFreeze);
        if (epStart == 0 && st.netFreezes1h >= EPISODE_MIN) {
            e.putLong("gzEpStart", now);
            String ctxInfo = (charging(ctx) ? I18n.t("đang sạc") : I18n.t("dùng pin"))
                    + (st.topReason != null ? I18n.t(", lý do chính: ") + st.topReason : "");
            String text = I18n.t("HyperOS đóng băng GMS ") + st.netFreezes1h + I18n.t(" lần trong 1 giờ qua, mỗi lần cắt kết nối FCM (")
                    + ctxInfo + ").";
            AlertCenter.addHistory(ctx, AlertCenter.Type.GMS_FROZEN,
                    I18n.t("Bắt đầu đợt GMS bị đóng băng ⏐ ") + text);
            if (now - p.getLong("gzAlerted", 0) > REALERT_MS) {
                e.putLong("gzAlerted", now);
                AlertCenter.raiseGreezer(ctx, I18n.t("GMS bị HyperOS đóng băng"),
                        text + I18n.t("\nThông báo có thể trễ. KeepAlive sẽ đánh thức GMS định kỳ; mở GMS Fix để xem chi tiết."));
            }
        } else if (epStart != 0 && st.lastFreeze > 0 && now - st.lastFreeze > QUIET_MS) {
            AlertCenter.addHistory(ctx, AlertCenter.Type.GMS_FROZEN,
                    I18n.t("Hết đợt GMS bị đóng băng ⏐ Từ ") + hm(epStart) + I18n.t(" đến ") + hm(st.lastFreeze) + ".");
            e.putLong("gzEpStart", 0);
        }
        e.apply();
    }

    private static boolean charging(Context ctx) {
        BatteryManager bm = ctx.getSystemService(BatteryManager.class);
        return bm != null && bm.isCharging();
    }

    static String hm(long t) {
        return new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date(t));
    }
}
