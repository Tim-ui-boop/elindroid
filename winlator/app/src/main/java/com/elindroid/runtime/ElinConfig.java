package com.elindroid.runtime;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Shared paths and launcher preferences for ElinDroid (Native Unity).
 */
public final class ElinConfig {
    public static final String GAME_EXE = "Elin.exe";
    public static final String PREFS_NAME = "elindroid";

    private ElinConfig() {}

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static File gameDir(Context context) {
        String path = prefs(context).getString("gameDir", null);
        if (path == null) return null;
        File dir = new File(path);
        return new File(dir, GAME_EXE).isFile() ? dir : null;
    }

    public static void setGameDir(Context context, File dir) {
        prefs(context).edit().putString("gameDir", dir.getAbsolutePath()).apply();
    }
}
