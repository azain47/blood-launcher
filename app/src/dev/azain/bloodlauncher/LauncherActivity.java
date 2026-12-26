package dev.azain.bloodlauncher;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.Window;
import android.view.WindowManager;

import org.bloodlang.ui.BloodView;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thin Android HOME Activity hosting Blood's Vulkan 1.1 BloodView over the live wallpaper.
 */
public final class LauncherActivity extends Activity {
    static {
        System.loadLibrary("bloodlauncher");
    }

    private static final int BLOOD_VIEW_ID = 0x424C4401;
    private static final String PREFS_NAME = "blood_launcher_prefs";
    private static final String KEY_STATE = "state_v1";

    // Java -> Blood EV_EXTERNAL event codes (must match core/src/protocol.blood)
    private static final int EV_APPS_BEGIN = 100;
    private static final int EV_APP_ENTRY = 101;
    private static final int EV_APPS_COMMIT = 102;
    private static final int EV_APP_ICON = 103;
    private static final int EV_TELEMETRY = 104;
    private static final int EV_PREFS_LOAD = 105;
    private static final int EV_HOME_PRESSED = 106;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final AtomicInteger iconEpoch = new AtomicInteger(0);

    private BloodView view;
    private volatile List<AppRepository.AppRecord> cachedApps = Collections.emptyList();
    private volatile boolean monoIcons = true;
    private boolean receiversRegistered = false;

    private final BroadcastReceiver sysReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_TIME_TICK.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_BATTERY_CHANGED.equals(action)) {
                pushTelemetryAsync();
            }
        }
    };

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            reloadAppsAsync();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window win = getWindow();
        win.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
        if (Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false);
        }

        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedPrefs = sp.getString(KEY_STATE, "");
        monoIcons = !savedPrefs.contains("mono=0");

        // Encoded sRGB blending + translucent surface lets the live system wallpaper shine through
        view = new BloodView(this, BloodView.Blending.SRGB, BloodView.SurfaceMode.TRANSLUCENT);
        view.setId(BLOOD_VIEW_ID);
        view.setDarkStatusBarIcons(false);
        setContentView(view);

        LauncherBridge.attach(this);
        registerSystemReceivers();

        // Push persisted prefs, live telemetry, and full app list + icons off the main thread
        view.post(() -> {
            if (!savedPrefs.isEmpty()) {
                view.postEvent(EV_PREFS_LOAD, savedPrefs.getBytes(StandardCharsets.UTF_8));
            }
            pushTelemetryAsync();
            reloadAppsAsync();
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (view != null) {
            view.postEvent(EV_HOME_PRESSED, null);
            pushTelemetryAsync();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushTelemetryAsync();
    }

    @Override
    protected void onDestroy() {
        iconEpoch.incrementAndGet();
        unregisterSystemReceivers();
        LauncherBridge.detach(this);
        bg.shutdownNow();
        super.onDestroy();
    }

    private void registerSystemReceivers() {
        if (receiversRegistered) return;
        IntentFilter sys = new IntentFilter();
        sys.addAction(Intent.ACTION_TIME_TICK);
        sys.addAction(Intent.ACTION_TIME_CHANGED);
        sys.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        sys.addAction(Intent.ACTION_BATTERY_CHANGED);

        IntentFilter pkg = new IntentFilter();
        pkg.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkg.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkg.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkg.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkg.addDataScheme("package");

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(sysReceiver, sys, Context.RECEIVER_NOT_EXPORTED);
            registerReceiver(pkgReceiver, pkg, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(sysReceiver, sys);
            registerReceiver(pkgReceiver, pkg);
        }
        receiversRegistered = true;
    }

    private void unregisterSystemReceivers() {
        if (!receiversRegistered) return;
        try { unregisterReceiver(sysReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(pkgReceiver); } catch (Throwable ignored) {}
        receiversRegistered = false;
    }

    private void pushTelemetryAsync() {
        final BloodView target = view;
        if (target == null) return;
        bg.execute(() -> {
            byte[] pkt = AppRepository.encodeTelemetry(this, target.getDisplay());
            target.postEvent(EV_TELEMETRY, pkt);
        });
    }

    private void reloadAppsAsync() {
        final BloodView target = view;
        if (target == null) return;
        final int epoch = iconEpoch.incrementAndGet();
        bg.execute(() -> {
            List<AppRepository.AppRecord> apps = AppRepository.queryApps(this);
            cachedApps = apps;

            // Default dock packages encoded in EV_APPS_COMMIT payload (newline-separated)
            List<String> defaultDock = AppRepository.resolveDefaultDockPackages(this, apps);
            StringBuilder dockSb = new StringBuilder();
            for (int i = 0; i < defaultDock.size(); i++) {
                if (i > 0) dockSb.append('\n');
                dockSb.append(defaultDock.get(i));
            }

            ByteBuffer hdr = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
            hdr.putInt(apps.size());
            target.postEvent(EV_APPS_BEGIN, hdr.array());

            for (AppRepository.AppRecord app : apps) {
                if (iconEpoch.get() != epoch) return;
                target.postEvent(EV_APP_ENTRY, AppRepository.encodeAppEntry(app));
            }
            target.postEvent(EV_APPS_COMMIT, dockSb.toString().getBytes(StandardCharsets.UTF_8));

            streamIcons(target, apps, epoch, monoIcons);
        });
    }

    private void restreamIconsAsync(boolean mono) {
        monoIcons = mono;
        final BloodView target = view;
        final List<AppRepository.AppRecord> apps = cachedApps;
        if (target == null || apps.isEmpty()) return;
        final int epoch = iconEpoch.incrementAndGet();
        bg.execute(() -> streamIcons(target, apps, epoch, mono));
    }

    private void streamIcons(BloodView target, List<AppRepository.AppRecord> apps, int epoch, boolean mono) {
        PackageManager pm = getPackageManager();
        for (AppRepository.AppRecord app : apps) {
            if (iconEpoch.get() != epoch) return;
            byte[] pkt = AppRepository.encodeAppIcon(pm, app, mono);
            if (pkt != null) {
                target.postEvent(EV_APP_ICON, pkt);
            }
        }
    }

    void handleNativeCommand(int cmd, byte[] payload) {
        main.post(() -> {
            switch (cmd) {
                case LauncherBridge.CMD_LAUNCH: {
                    String text = new String(payload, StandardCharsets.UTF_8);
                    int nl = text.indexOf('\n');
                    String pkg = nl >= 0 ? text.substring(0, nl) : text;
                    String act = nl >= 0 ? text.substring(nl + 1) : "";
                    AppRepository.launchApp(this, pkg, act);
                    break;
                }
                case LauncherBridge.CMD_APP_INFO: {
                    String pkg = new String(payload, StandardCharsets.UTF_8).trim();
                    if (!pkg.isEmpty()) {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                        i.setData(Uri.fromParts("package", pkg, null));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try { startActivity(i); } catch (Throwable ignored) {}
                    }
                    break;
                }
                case LauncherBridge.CMD_UNINSTALL: {
                    String pkg = new String(payload, StandardCharsets.UTF_8).trim();
                    if (!pkg.isEmpty()) {
                        Intent i = new Intent(Intent.ACTION_DELETE);
                        i.setData(Uri.fromParts("package", pkg, null));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        try { startActivity(i); } catch (Throwable ignored) {}
                    }
                    break;
                }
                case LauncherBridge.CMD_SAVE_PREFS: {
                    String text = new String(payload, StandardCharsets.UTF_8);
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(KEY_STATE, text)
                        .apply();
                    break;
                }
                case LauncherBridge.CMD_HAPTIC: {
                    if (view != null) {
                        int kind = payload.length > 0 ? (payload[0] & 0xFF) : 0;
                        int code = HapticFeedbackConstants.CLOCK_TICK;
                        if (kind == 1) code = HapticFeedbackConstants.LONG_PRESS;
                        else if (kind == 2 && Build.VERSION.SDK_INT >= 30) code = HapticFeedbackConstants.CONFIRM;
                        view.performHapticFeedback(code, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
                    }
                    break;
                }
                case LauncherBridge.CMD_EXPAND_SHADE: {
                    expandNotificationShade();
                    break;
                }
                case LauncherBridge.CMD_REFRESH: {
                    pushTelemetryAsync();
                    reloadAppsAsync();
                    break;
                }
                case LauncherBridge.CMD_SET_MONO: {
                    boolean wantMono = payload.length == 0 || payload[0] != 0;
                    restreamIconsAsync(wantMono);
                    break;
                }
                case LauncherBridge.CMD_OPEN_SETTINGS: {
                    Intent i = new Intent(Settings.ACTION_SETTINGS);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(i); } catch (Throwable ignored) {}
                    break;
                }
                default:
                    break;
            }
        });
    }

    @SuppressWarnings("WrongConstant")
    private void expandNotificationShade() {
        try {
            Object sb = getSystemService("statusbar");
            if (sb != null) {
                Class<?> cls = Class.forName("android.app.StatusBarManager");
                Method m = cls.getMethod("expandNotificationsPanel");
                m.invoke(sb);
            }
        } catch (Throwable ignored) {}
    }
}
