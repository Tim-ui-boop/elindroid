package com.elindroid.ui;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;

import androidx.activity.ComponentActivity;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;

import com.elindroid.runtime.ElinRuntime;
import com.winlator.core.AppUtils;
import com.winlator.core.FileUtils;

import java.io.File;
import java.io.InputStream;

/**
 * Two-screen Material 3 Compose launcher host for ElinDroid (Native Unity).
 * Keeps platform intents (folder picker, Turnip zip picker, All Files Access) in Java while
 * delegating rendering and state to ElinLauncherComposeHost.kt / ElinLauncherViewModel.kt.
 *
 * Kept as MainActivity.java so AndroidManifest.xml and tools/check-repo.py stay in sync.
 */
public class MainActivity extends ComponentActivity {
    private static final int REQUEST_STORAGE = 1;
    private static final int REQUEST_PICK_FOLDER = 2;
    private static final int REQUEST_PICK_DRIVER = 3;

    private static final String ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION =
        "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION";
    private static final String ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION =
        "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION";

    private ElinLauncherViewModel viewModel;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppUtils.keepScreenOn(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            getWindow().setStatusBarColor(Color.parseColor("#131813"));
            getWindow().setNavigationBarColor(Color.parseColor("#131813"));
        }

        viewModel = new ViewModelProvider(this).get(ElinLauncherViewModel.class);

        ElinLauncherComposeHost.install(
            this,
            viewModel,
            this::pickFolder,
            this::requestStoragePermission,
            this::pickDriver,
            this::launchNative
        );

        if (!hasStoragePermission()) {
            requestStoragePermission();
        }
        viewModel.refresh();
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED
            && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            == PackageManager.PERMISSION_GRANTED;
    }

    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                startActivity(new Intent(
                    ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())
                ));
            } catch (ActivityNotFoundException e) {
                startActivity(new Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            ActivityCompat.requestPermissions(
                this,
                new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                },
                REQUEST_STORAGE
            );
        }
    }

    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_PICK_FOLDER);
        } catch (ActivityNotFoundException e) {
            File guess = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "Elin"
            );
            if (new File(guess, ElinRuntime.GAME_EXE).isFile()) {
                viewModel.acceptFolder(guess);
            } else {
                viewModel.setStatusError(
                    "No file picker available. Copy the Elin folder to Download/Elin and tap Folder again."
                );
            }
        }
    }

    private void pickDriver() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(
            Intent.EXTRA_MIME_TYPES,
            new String[]{"application/zip", "application/octet-stream", "application/x-zip-compressed"}
        );
        try {
            startActivityForResult(intent, REQUEST_PICK_DRIVER);
        } catch (ActivityNotFoundException e) {
            viewModel.setStatusError("No file picker available to choose a Turnip driver zip.");
        }
    }

    private void launchNative() {
        viewModel.launchNative(this::startActivity);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_DRIVER) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                Uri uri = data.getData();
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) {
                        viewModel.setStatusError("Could not open the selected driver zip.");
                    } else {
                        viewModel.importDriver(in);
                    }
                } catch (Exception e) {
                    viewModel.setStatusError("Could not open driver zip: " + e.getMessage());
                }
            }
            return;
        }
        if (requestCode != REQUEST_PICK_FOLDER || resultCode != RESULT_OK || data == null) return;
        Uri uri = data.getData();
        if (uri == null) return;
        try {
            getContentResolver().takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            );
        } catch (Exception ignored) {}
        String path = FileUtils.getFilePathFromUri(uri);
        if (path == null) {
            viewModel.setStatusError("Please pick a folder on internal storage (not an SD card).");
            return;
        }
        viewModel.acceptFolder(new File(path));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (viewModel != null) viewModel.refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (viewModel != null) viewModel.refresh();
    }
}
