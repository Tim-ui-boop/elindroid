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

import com.elindroid.runtime.DriverManager;
import com.elindroid.runtime.ElinRuntime;
import com.elindroid.runtime.NativeLaunch;
import com.winlator.core.AppUtils;
import com.winlator.core.FileUtils;
import java.io.File;
import java.io.InputStream;

/**
 * Start screen: install the runtime on first run, let the user pick the Elin folder, launch.
 */
public class MainActivity extends AppCompatActivity {
    private static final int REQUEST_STORAGE = 1, REQUEST_PICK_FOLDER = 2, REQUEST_PICK_DRIVER = 3;

    private LinearLayout layout;
    private TextView status;
    private ProgressBar progress;
    private Button playButton, folderButton, driverButton, nativeButton;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppUtils.keepScreenOn(this);
        buildUi();
        if (!hasStoragePermission()) requestStoragePermission();
        refresh();
        if (ElinRuntime.gameDir(this) != null && DriverManager.hasDriver(this)
            && ElinRuntime.bundledVersion(this) != null
            && (!ElinRuntime.isInstalled(this) || !ElinRuntime.isPrefixReady(this))) installRuntime();
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager();
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    // The "All files access" intents are hidden from the public SDK; their action strings are stable.
    private static final String ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION = "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION";
    private static final String ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION = "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION";

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(new Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
            }
            catch (android.content.ActivityNotFoundException e) {
                startActivity(new Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        }
        else ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(android.view.Gravity.CENTER);
        layout.setPadding(dp(24), dp(24), dp(24), dp(24));
        scroll.addView(layout);
        setContentView(scroll);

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

        driverButton = new Button(this);
        driverButton.setText("Choose graphics driver (Adreno)");
        driverButton.setOnClickListener(v -> pickDriver());
        layout.addView(driverButton);

        TextView driver = new TextView(this);
        driver.setTag("driver");
        driver.setPadding(0, dp(8), 0, dp(16));
        layout.addView(driver);

        playButton = new Button(this);
        playButton.setText("Play");
        playButton.setEnabled(false);
        playButton.setOnClickListener(v -> launch());
        layout.addView(playButton);

        // Native Unity route (experimental): Unity's own Android player runs Elin's C# on ARM64 Mono.
        // Needs only the game folder (no Wine runtime, no driver import).
        nativeButton = new Button(this);
        nativeButton.setText("Play — Native engine (experimental)");
        nativeButton.setEnabled(false);
        nativeButton.setOnClickListener(v -> launchNative());
        layout.addView(nativeButton);

        android.widget.CheckBox gfxDirectToggle = new android.widget.CheckBox(this);
        gfxDirectToggle.setText("Single-thread rendering (-force-gfx-direct)");
        gfxDirectToggle.setChecked(ElinRuntime.isGfxDirect(this));
        gfxDirectToggle.setOnCheckedChangeListener((buttonView, isChecked) -> ElinRuntime.setGfxDirect(this, isChecked));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gp.topMargin = dp(12);
        layout.addView(gfxDirectToggle, gp);

        android.widget.CheckBox gnAudioToggle = new android.widget.CheckBox(this);
        gnAudioToggle.setText("Direct AAudio (gamenative-audio; off = legacy ALSA)");
        gnAudioToggle.setChecked(ElinRuntime.useGameNativeAudio(this));
        gnAudioToggle.setOnCheckedChangeListener((buttonView, isChecked) -> ElinRuntime.setUseGameNativeAudio(this, isChecked));
        layout.addView(gnAudioToggle, gp);

        android.widget.CheckBox dxvkSarekToggle = new android.widget.CheckBox(this);
        dxvkSarekToggle.setText("Use DXVK 1.x compatibility (Sarek 1.11.0)");
        dxvkSarekToggle.setChecked(ElinRuntime.useDxvkSarek(this));
        dxvkSarekToggle.setOnCheckedChangeListener((buttonView, isChecked) -> ElinRuntime.setUseDxvkSarek(this, isChecked));
        layout.addView(dxvkSarekToggle, gp);

        android.widget.CheckBox tuDebugToggle = new android.widget.CheckBox(this);
        tuDebugToggle.setText("Turnip safe mode (sysmem, nolrz)");
        tuDebugToggle.setChecked(ElinRuntime.useTuDebugSafe(this));
        tuDebugToggle.setOnCheckedChangeListener((buttonView, isChecked) -> ElinRuntime.setUseTuDebugSafe(this, isChecked));
        layout.addView(tuDebugToggle, gp);

        android.widget.CheckBox wineAudioDebugToggle = new android.widget.CheckBox(this);
        wineAudioDebugToggle.setText("Verbose Wine audio log (+mmdevapi, +alsa)");
        wineAudioDebugToggle.setChecked(ElinRuntime.isWineAudioDebug(this));
        wineAudioDebugToggle.setOnCheckedChangeListener((buttonView, isChecked) -> ElinRuntime.setWineAudioDebug(this, isChecked));
        layout.addView(wineAudioDebugToggle, gp);

        final String[] resValues = new String[]{"auto", "1280x720", "1600x900", "1920x1080"};
        final String[] resLabels = new String[]{
            "Resolution: Auto (1600x720)",
            "Resolution: 1280x720 (16:9)",
            "Resolution: 1600x900 (16:9)",
            "Resolution: 1920x1080 (16:9)"
        };
        android.widget.TextView resLabel = new TextView(this);
        resLabel.setText("Display resolution:");
        resLabel.setPadding(0, dp(12), 0, dp(4));
        layout.addView(resLabel);

        android.widget.Spinner resSpinner = new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> resAdapter = new android.widget.ArrayAdapter<>(
            this, android.R.layout.simple_spinner_dropdown_item, resLabels);
        resSpinner.setAdapter(resAdapter);
        String currentRes = ElinRuntime.resolutionMode(this);
        int selectedRes = 0;
        for (int i = 0; i < resValues.length; i++) {
            if (resValues[i].equals(currentRes)) {
                selectedRes = i;
                break;
            }
        }
        resSpinner.setSelection(selectedRes);
        resSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                ElinRuntime.setResolutionMode(MainActivity.this, resValues[position]);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        layout.addView(resSpinner, new LinearLayout.LayoutParams(dp(280), LinearLayout.LayoutParams.WRAP_CONTENT));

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
        TextView driver = layout.findViewWithTag("driver");
        driver.setText(DriverManager.hasDriver(this) ? "Driver: " + DriverManager.driverLabel(this)
            : "No driver yet. Import a Turnip zip for your Adreno chipset.");
        boolean ready = game != null && DriverManager.hasDriver(this)
            && ElinRuntime.isInstalled(this) && ElinRuntime.isPrefixReady(this);
        playButton.setEnabled(ready && !busy);
        nativeButton.setEnabled(game != null && !busy && NativeLaunch.isSupported(this));
        folderButton.setEnabled(!busy);
        driverButton.setEnabled(!busy);
        String msg = "";
        if (ElinRuntime.bundledVersion(this) == null) {
            msg = NativeLaunch.isSupported(this)
                ? (game == null ? "Native-only build. Choose your Elin folder, then tap Play — Native engine."
                    : "Native-only build ready. Tap Play — Native engine (experimental).")
                : "No Wine runtime bundled in this build.";
        }
        else if (ElinRuntime.isInstalled(this)) {
            if (!ElinRuntime.isPrefixReady(this)) {
                msg = "Proton prefix needs setup before first play.";
            }
            else if (game != null && DriverManager.hasDriver(this)) {
                msg = "Ready to play.";
            }
        }
        else {
            msg = "The bionic Proton runtime installs once game folder and driver are chosen (~1–2 minutes).";
        }
        status.setText(msg);
    }

    private void pickDriver() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/zip", "application/octet-stream", "application/x-zip-compressed"});
        try {
            startActivityForResult(intent, REQUEST_PICK_DRIVER);
        }
        catch (android.content.ActivityNotFoundException e) {
            status.setText("No file picker available.");
        }
    }

    private void importDriver(Uri uri) {
        busy = true;
        refresh();
        progress.setVisibility(View.VISIBLE);
        status.setText("Checking driver…");
        new Thread(() -> {
            String error = null;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                DriverManager.importZip(this, in);
            }
            catch (Exception e) {
                error = e.getMessage();
            }
            final String err = error;
            runOnUiThread(() -> {
                busy = false;
                progress.setVisibility(View.GONE);
                if (err != null) status.setText("Driver rejected: " + err);
                refresh();
                if (err == null && ElinRuntime.bundledVersion(this) != null
                    && (!ElinRuntime.isInstalled(this) || !ElinRuntime.isPrefixReady(this))) installRuntime();
            });
        }, "DriverImport").start();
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
        if (requestCode == REQUEST_PICK_DRIVER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) importDriver(data.getData());
            return;
        }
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
        if (DriverManager.hasDriver(this) && ElinRuntime.bundledVersion(this) != null
            && (!ElinRuntime.isInstalled(this) || !ElinRuntime.isPrefixReady(this))) installRuntime();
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
        if (busy || !ElinRuntime.isInstalled(this) || !ElinRuntime.isPrefixReady(this)) return;
        startActivity(new Intent(this, GameActivity.class));
    }

    /** Native Unity route: prepares the player's data archive (once) and starts the ":unity" player. */
    private void launchNative() {
        if (busy) return;
        final File game = ElinRuntime.gameDir(this);
        if (game == null || !NativeLaunch.isSupported(this)) return;
        busy = true;
        refresh();
        progress.setVisibility(View.VISIBLE);
        status.setText("Preparing native engine…");
        new Thread(() -> {
            try {
                Intent intent = NativeLaunch.prepare(this, game, text -> runOnUiThread(() -> status.setText(text)));
                runOnUiThread(() -> {
                    busy = false;
                    progress.setVisibility(View.GONE);
                    refresh();
                    startActivity(intent);
                });
            }
            catch (Exception e) {
                final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
                runOnUiThread(() -> {
                    busy = false;
                    progress.setVisibility(View.GONE);
                    status.setText("Native engine: " + msg);
                    refresh();
                });
            }
        }, "NativePrepare").start();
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
