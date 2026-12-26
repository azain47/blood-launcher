package dev.azain.bloodlauncher;

import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.provider.MediaStore;
import android.view.Display;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Queries installed apps, default dock targets, 72x72 RGBA8 icons, and device telemetry. */
final class AppRepository {
    static final int ICON_DIM = 72;

    static final class AppRecord {
        final int index;
        final String label;
        final String pkg;
        final String activity;
        final boolean isSystem;
        final ResolveInfo resolveInfo;

        AppRecord(int index, String label, String pkg, String activity, boolean isSystem, ResolveInfo ri) {
            this.index = index;
            this.label = label;
            this.pkg = pkg;
            this.activity = activity;
            this.isSystem = isSystem;
            this.resolveInfo = ri;
        }
    }

    private AppRepository() {}

    static List<AppRecord> queryApps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();
        Intent query = new Intent(Intent.ACTION_MAIN, null);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(query, 0);
        if (resolved == null) return Collections.emptyList();

        List<AppRecord> raw = new ArrayList<>(resolved.size());
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            String act = ri.activityInfo.name;
            if (pkg == null || act == null || pkg.equals(selfPkg)) continue;
            String key = pkg + "/" + act;
            if (!seen.add(key)) continue;
            CharSequence cs = ri.loadLabel(pm);
            String label = (cs != null && cs.length() > 0) ? cs.toString().trim() : pkg;
            boolean sys = (ri.activityInfo.applicationInfo != null)
                && ((ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            raw.add(new AppRecord(0, label, pkg, act, sys, ri));
        }

        Collections.sort(raw, (a, b) -> {
            int cmp = a.label.toLowerCase(Locale.ROOT).compareTo(b.label.toLowerCase(Locale.ROOT));
            if (cmp != 0) return cmp;
            return a.pkg.compareTo(b.pkg);
        });

        List<AppRecord> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            AppRecord r = raw.get(i);
            out.add(new AppRecord(i, r.label, r.pkg, r.activity, r.isSystem, r.resolveInfo));
        }
        return out;
    }

    static byte[] encodeAppEntry(AppRecord r) {
        byte[] lbl = r.label.getBytes(StandardCharsets.UTF_8);
        byte[] pkg = r.pkg.getBytes(StandardCharsets.UTF_8);
        byte[] act = r.activity.getBytes(StandardCharsets.UTF_8);
        int cap = 4 + 1 + 2 + 2 + 2 + lbl.length + pkg.length + act.length;
        ByteBuffer buf = ByteBuffer.allocate(cap).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(r.index);
        buf.put((byte) (r.isSystem ? 1 : 0));
        buf.putShort((short) Math.min(lbl.length, 0xFFFF));
        buf.putShort((short) Math.min(pkg.length, 0xFFFF));
        buf.putShort((short) Math.min(act.length, 0xFFFF));
        buf.put(lbl, 0, Math.min(lbl.length, 0xFFFF));
        buf.put(pkg, 0, Math.min(pkg.length, 0xFFFF));
        buf.put(act, 0, Math.min(act.length, 0xFFFF));
        return buf.array();
    }

    /**
     * Render app icon into straight-alpha RGBA8 bytes prefixed with:
     *   u32 app_index, u16 width, u16 height, then w*h*4 RGBA bytes.
     */
    static byte[] encodeAppIcon(PackageManager pm, AppRecord r, boolean monochrome) {
        Drawable drawable;
        try {
            drawable = r.resolveInfo.loadIcon(pm);
        } catch (Throwable t) {
            return null;
        }
        if (drawable == null) return null;

        Bitmap raw = Bitmap.createBitmap(ICON_DIM, ICON_DIM, Bitmap.Config.ARGB_8888);
        Canvas rawCanvas = new Canvas(raw);
        int pad = 4;
        drawable.setBounds(pad, pad, ICON_DIM - pad, ICON_DIM - pad);
        drawable.draw(rawCanvas);

        Bitmap finalBmp = raw;
        if (monochrome) {
            Bitmap mono = Bitmap.createBitmap(ICON_DIM, ICON_DIM, Bitmap.Config.ARGB_8888);
            Canvas mc = new Canvas(mono);
            // High-contrast crisp monochrome matching Blood OKLCH brutalist UI
            ColorMatrix sat = new ColorMatrix();
            sat.setSaturation(0f);
            float c = 1.32f;
            float t = (1f - c) * 128f + 16f;
            ColorMatrix contrast = new ColorMatrix(new float[] {
                c, 0, 0, 0, t,
                0, c, 0, 0, t,
                0, 0, c, 0, t,
                0, 0, 0, 1, 0,
            });
            sat.postConcat(contrast);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            p.setColorFilter(new ColorMatrixColorFilter(sat));
            mc.drawBitmap(raw, 0f, 0f, p);
            raw.recycle();
            finalBmp = mono;
        }

        int pixelCount = ICON_DIM * ICON_DIM;
        int[] argb = new int[pixelCount];
        finalBmp.getPixels(argb, 0, ICON_DIM, 0, 0, ICON_DIM, ICON_DIM);
        finalBmp.recycle();

        byte[] out = new byte[8 + pixelCount * 4];
        ByteBuffer hdr = ByteBuffer.wrap(out, 0, 8).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(r.index);
        hdr.putShort((short) ICON_DIM);
        hdr.putShort((short) ICON_DIM);

        int o = 8;
        for (int i = 0; i < pixelCount; i++) {
            int px = argb[i];
            out[o++] = (byte) ((px >>> 16) & 0xFF);
            out[o++] = (byte) ((px >>> 8) & 0xFF);
            out[o++] = (byte) (px & 0xFF);
            out[o++] = (byte) ((px >>> 24) & 0xFF);
        }
        return out;
    }

    /** Auto-resolve default Phone, Messages, Browser, Camera packages so dock works out of the box. */
    static List<String> resolveDefaultDockPackages(Context ctx, List<AppRecord> apps) {
        PackageManager pm = ctx.getPackageManager();
        Set<String> installed = new HashSet<>();
        for (AppRecord r : apps) installed.add(r.pkg);

        List<String> dock = new ArrayList<>(4);
        String[] candidates = new String[] {
            resolvePkg(pm, new Intent(Intent.ACTION_DIAL)),
            resolvePkg(pm, new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:"))),
            resolvePkg(pm, new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))),
            resolvePkg(pm, new Intent(MediaStore.ACTION_IMAGE_CAPTURE)),
        };
        for (String p : candidates) {
            if (p != null && installed.contains(p) && !dock.contains(p)) {
                dock.add(p);
            }
        }
        // Fallback fill from common keywords if OEM returns resolver
        String[][] fallbacks = new String[][] {
            { "dialer", "phone", "contacts" },
            { "whatsapp", "messaging", "messages", "telegram" },
            { "chrome", "brave", "firefox", "browser", "sbrowser" },
            { "camera", "gcam" },
        };
        for (int slot = 0; slot < fallbacks.length && dock.size() < 4; slot++) {
            for (AppRecord r : apps) {
                if (dock.contains(r.pkg)) continue;
                String low = (r.pkg + " " + r.label).toLowerCase(Locale.ROOT);
                boolean hit = false;
                for (String kw : fallbacks[slot]) {
                    if (low.contains(kw)) { hit = true; break; }
                }
                if (hit) {
                    dock.add(r.pkg);
                    break;
                }
            }
        }
        for (AppRecord r : apps) {
            if (dock.size() >= 4) break;
            if (!dock.contains(r.pkg)) dock.add(r.pkg);
        }
        return dock;
    }

    private static String resolvePkg(PackageManager pm, Intent intent) {
        try {
            ResolveInfo ri = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) {
                String pkg = ri.activityInfo.packageName;
                if (pkg != null && !pkg.equals("android") && !pkg.contains("resolver")) {
                    return pkg;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * Encode telemetry packet (16 bytes LE):
     *   u8 hour, u8 minute, u8 weekday (0=Sun..6=Sat), u8 month (1..12),
     *   u8 day (1..31), u8 battery_pct (0..100), u8 charging (0/1), u8 refresh_hz,
     *   u32 ram_avail_mb, u32 ram_total_mb
     */
    static byte[] encodeTelemetry(Context ctx, Display display) {
        Calendar cal = Calendar.getInstance();
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int minute = cal.get(Calendar.MINUTE);
        int weekday = Math.max(0, Math.min(6, cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY));
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);

        int batPct = 0;
        boolean charging = false;
        try {
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    batPct = Math.max(0, Math.min(100, (level * 100) / scale));
                }
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = (st == BatteryManager.BATTERY_STATUS_CHARGING
                    || st == BatteryManager.BATTERY_STATUS_FULL);
            }
        } catch (Throwable ignored) {}

        int refreshHz = 60;
        if (display != null) {
            refreshHz = Math.max(30, Math.min(240, Math.round(display.getRefreshRate())));
        }

        int availMb = 0;
        int totalMb = 0;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                availMb = (int) (mi.availMem / (1024L * 1024L));
                totalMb = (int) (mi.totalMem / (1024L * 1024L));
            }
        } catch (Throwable ignored) {}

        ByteBuffer buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) hour);
        buf.put((byte) minute);
        buf.put((byte) weekday);
        buf.put((byte) month);
        buf.put((byte) day);
        buf.put((byte) batPct);
        buf.put((byte) (charging ? 1 : 0));
        buf.put((byte) refreshHz);
        buf.putInt(availMb);
        buf.putInt(totalMb);
        return buf.array();
    }

    static boolean launchApp(Context ctx, String pkg, String activity) {
        try {
            Intent intent;
            if (activity != null && !activity.isEmpty()) {
                intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_LAUNCHER);
                intent.setComponent(new ComponentName(pkg, activity));
            } else {
                intent = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            }
            if (intent == null) return false;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable t) {
            try {
                Intent fallback = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
                if (fallback != null) {
                    fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(fallback);
                    return true;
                }
            } catch (Throwable ignored) {}
            return false;
        }
    }
}
