package dev.azain.bloodlauncher;

import java.lang.ref.WeakReference;

/** JNI callback endpoint invoked by Blood (launcher_bridge.c) on native commands. */
public final class LauncherBridge {
    public static final int CMD_LAUNCH = 1;
    public static final int CMD_APP_INFO = 2;
    public static final int CMD_UNINSTALL = 3;
    public static final int CMD_SAVE_PREFS = 4;
    public static final int CMD_HAPTIC = 5;
    public static final int CMD_EXPAND_SHADE = 6;
    public static final int CMD_REFRESH = 7;
    public static final int CMD_SET_MONO = 8;
    public static final int CMD_OPEN_SETTINGS = 9;

    private static volatile WeakReference<LauncherActivity> active = new WeakReference<>(null);

    private LauncherBridge() {}

    static void attach(LauncherActivity activity) {
        active = new WeakReference<>(activity);
    }

    static void detach(LauncherActivity activity) {
        LauncherActivity cur = active.get();
        if (cur == activity) {
            active = new WeakReference<>(null);
        }
    }

    /** Called from C via JNI on the Blood render thread. */
    public static void onNativeCommand(int cmd, byte[] payload) {
        LauncherActivity activity = active.get();
        if (activity == null) return;
        byte[] copy = payload == null ? new byte[0] : payload.clone();
        activity.handleNativeCommand(cmd, copy);
    }
}
