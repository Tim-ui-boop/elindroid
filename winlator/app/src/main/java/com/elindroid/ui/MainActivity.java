package com.elindroid.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.elindroid.runtime.ElinRuntime;
import com.winlator.core.AppUtils;
import com.winlator.core.FileUtils;

import java.io.File;

/**
 * Start screen: install the runtime on first run, let the user pick the Elin folder, launch.
 */
public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_STORAGE = 1, REQUEST_PICK_FOLDER = 2;

    private LinearLayout layout;
    private TextView status;
    private ProgressBar progress;
    private Button playButton, folderButton;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppUtils.keepScreenOn(this);
        buildUi();
        if (!hasStoragePermission()) requestStoragePermission();
        refresh();
        if (ElinRuntime.gameDir(this) != null && !ElinRuntime.isInstalled(this)) installRuntime();
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(new Intent(Intent.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
            }
            catch (android.content.ActivityNotFoundException e) {
                startActivity(new Intent(Intent.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        }
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(android.view.Gravity.CENTER);
        layout.setPadding(dp(24), dp(24), dp(24), dp(24));
        setContentView(layout);

        TextView title = new TextView(this);
        title.setText("ElinDroid");
        title.setTextSize(32);
        title.setPadding(0, 0, 0, dp(8));
        layout.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Unofficial launcher. Needs your own copy of Elin (Windows).");
        sub.setTextSize(14);
        sub.setPadding(0, 0, 0, dp(24));
        layout.addView(sub);

        folderButton = new Button(this);
        folderButton.setText("Choose Elin folder");
        folderButton.setOnClickListener(v -> pickFolder());
        layout.addView(folderButton);

        TextView folder = new TextView(this);
        folder.setId(View.generateViewId());
        folder.setTag("folder");
        folder.setPadding(0, dp(8), 0, dp(16));
        layout.addView(folder);

        playButton = new Button(this);
        playButton.setText("Play");
        playButton.setEnabled(false);
        playButton.setOnClickListener(v -> launch());
        layout.addView(playButton);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(240), dp(12));
        pp.topMargin = dp(24);
        layout.addView(progress, pp);

        status = new TextView(this);
        status.setPadding(0, dp(8), 0, 0);
        status.setGravity(android.view.Gravity.CENTER);
        layout.addView(status);
    }

    private void refresh() {
        File game = ElinRuntime.gameDir(this);
        TextView folder = layout.findViewWithTag("folder");
        folder.setText(game == null ? "No game folder selected." : "Game: " + game.getName());
        boolean ready = game != null && ElinRuntime.isInstalled(this);
        playButton.setEnabled(ready && !busy);
        folderButton.setEnabled(!busy);
        status.setText(ElinRuntime.isInstalled(this) ? "" : "The compatibility runtime installs on first start (one-time, ~1 minute).");
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_PICK_FOLDER);
        }
        catch (android.content.ActivityNotFoundException e) {
            // Fallback: use the well-known Downloads location.
            File guess = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Elin");
            if (new File(guess, ElinRuntime.GAME_EXE).isFile()) acceptFolder(guess);
            else status.setText("No file picker available. Copy the Elin folder to Download/Elin and tap again.");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_FOLDER || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }
        catch (Exception ignored) {}
        String path = FileUtils.getFilePathFromUri(uri);
        if (path == null) {
            status.setText("Please pick a folder on the phone's internal storage (not an SD card).");
            return;
        }
        acceptFolder(new File(path));
    }

    private void acceptFolder(File dir) {
        // The user may have picked the parent; look one level down for Elin.exe.
        if (!new File(dir, ElinRuntime.GAME_EXE).isFile()) {
            File[] children = dir.listFiles();
            File found = null;
            if (children != null) for (File c : children) if (new File(c, ElinRuntime.GAME_EXE).isFile()) { found = c; break; }
            if (found == null) {
                status.setText("Elin.exe not found in that folder.");
                return;
            }
            dir = found;
        }
        ElinRuntime.setGameDir(this, dir);
        refresh();
        if (!ElinRuntime.isInstalled(this)) installRuntime();
    }

    private void installRuntime() {
        if (busy) return;
        busy = true;
        refresh();
        progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                if (!ElinRuntime.isInstalled(this)) ElinRuntime.install(this, text -> runOnUiThread(() -> status.setText(text)));
                else if (!ElinRuntime.isPrefixReady(this)) ElinRuntime.setupPrefix(this, text -> runOnUiThread(() -> status.setText(text)));
                runOnUiThread(() -> {
                    busy = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                });
            }
            catch (Exception e) {
                runOnUiThread(() -> {
                    busy = false;
                    progress.setVisibility(View.GONE);
                    status.setText("Runtime install failed: " + e.getMessage());
                });
            }
        }, "RuntimeInstall").start();
    }

    private void launch() {
        if (busy || !ElinRuntime.isInstalled(this)) return;
        startActivity(new Intent(this, GameActivity.class));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (layout != null) refresh();
    }
}
