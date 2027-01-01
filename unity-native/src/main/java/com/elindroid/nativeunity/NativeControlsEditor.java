package com.elindroid.nativeunity;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ArrayAdapter;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import com.elindroid.nativeunity.NativeControlsProfile.Element;
import com.elindroid.nativeunity.NativeControlsProfile.ElementType;
import com.elindroid.nativeunity.NativeControlsProfile.Shape;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * In-game floating controls menu + GameNative-style visual layout editor for ElinDroid Native.
 * Uses only framework android.app.AlertDialog/widgets so unity-native needs zero AppCompat dependency.
 */
public final class NativeControlsEditor implements NativeControlsOverlay.Listener {
    private final Activity activity;
    private final NativeControlsOverlay overlay;
    private final LinearLayout cornerBar;
    private final Button hideShowBtn;
    private final HorizontalScrollView toolbarScroll;
    private final Button editBtn, dupBtn, delBtn, snapBtn;

    public NativeControlsEditor(Activity activity, FrameLayout root, NativeControlsOverlay overlay) {
        this.activity = activity;
        this.overlay = overlay;
        overlay.setListener(this);

        // Compact corner toggle strip (top-center, unobtrusive over gameplay).
        cornerBar = new LinearLayout(activity);
        cornerBar.setOrientation(LinearLayout.HORIZONTAL);
        cornerBar.setGravity(Gravity.CENTER_VERTICAL);
        cornerBar.setBackgroundColor(0x99161A16);
        cornerBar.setPadding(dp(4), dp(2), dp(4), dp(2));

        hideShowBtn = makeChip(overlay.isOverlayVisible() ? "Pad: On" : "Pad: Off", v -> {
            boolean next = !overlay.isOverlayVisible();
            overlay.setOverlayVisible(next);
            ((Button) v).setText(next ? "Pad: On" : "Pad: Off");
        });
        Button kbBtn = makeChip("Keys", v -> {
            if (activity instanceof NativeUnityActivity) {
                ((NativeUnityActivity) activity).toggleSoftKeyboard();
            }
        });
        Button editToggle = makeChip("Edit", v -> enter());
        cornerBar.addView(hideShowBtn);
        cornerBar.addView(kbBtn);
        cornerBar.addView(editToggle);

        FrameLayout.LayoutParams cornerLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cornerLp.topMargin = dp(6);
        root.addView(cornerBar, cornerLp);

        // Full editor toolbar shown at the top while in Edit mode.
        toolbarScroll = new HorizontalScrollView(activity);
        toolbarScroll.setHorizontalScrollBarEnabled(false);
        toolbarScroll.setBackgroundColor(0xE6161A16);
        toolbarScroll.setVisibility(View.GONE);

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));

        bar.addView(makeBarBtn("+ Button", v -> addButtonPrompt()));
        bar.addView(makeBarBtn("+ D-Pad", v -> {
            Element dpad = new Element(ElementType.D_PAD, Shape.CIRCLE, 0.25f, 0.65f, 1.0f, 0.72f, "", false,
                    "KEY_W", "KEY_D", "KEY_S", "KEY_A");
            overlay.addElement(dpad);
            Toast.makeText(activity, "Added D-Pad (double-tap or tap Edit to map)", Toast.LENGTH_SHORT).show();
        }));

        editBtn = makeBarBtn("Edit", v -> {
            Element sel = overlay.getSelectedElement();
            if (sel != null) showElementDialog(sel);
        });
        dupBtn = makeBarBtn("Copy", v -> overlay.duplicateSelected());
        delBtn = makeBarBtn("Delete", v -> overlay.deleteSelected());
        bar.addView(editBtn);
        bar.addView(dupBtn);
        bar.addView(delBtn);

        snapBtn = makeBarBtn(snapLabel(), v -> {
            NativeControlsProfile p = overlay.getProfile();
            p.snapToGrid = !p.snapToGrid;
            ((Button) v).setText(snapLabel());
            NativeControlsProfile.save(activity, p);
        });
        bar.addView(snapBtn);

        bar.addView(makeBarBtn("Opacity", v -> showGlobalOpacityDialog()));
        bar.addView(makeBarBtn("Profiles", v -> showProfilesDialog()));

        Button doneBtn = makeBarBtn("Done", v -> exit());
        doneBtn.setTextColor(0xFFB6F2B4);
        bar.addView(doneBtn);

        toolbarScroll.addView(bar);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP);
        root.addView(toolbarScroll, lp);

        updateSelectionButtons(null);
    }

    public boolean isEditing() {
        return overlay.isEditMode();
    }

    public void enter() {
        overlay.setEditMode(true);
        cornerBar.setVisibility(View.GONE);
        toolbarScroll.setVisibility(View.VISIBLE);
        snapBtn.setText(snapLabel());
        updateSelectionButtons(overlay.getSelectedElement());
        Toast.makeText(activity, "Drag controls to move. Double-tap or tap Edit to map any key.", Toast.LENGTH_LONG).show();
    }

    public void exit() {
        overlay.setEditMode(false);
        toolbarScroll.setVisibility(View.GONE);
        cornerBar.setVisibility(View.VISIBLE);
        hideShowBtn.setText(overlay.isOverlayVisible() ? "Pad: On" : "Pad: Off");
    }

    @Override
    public void onSelectionChanged(Element element) {
        updateSelectionButtons(element);
    }

    @Override
    public void onEditRequested(Element element) {
        showElementDialog(element);
    }

    private void updateSelectionButtons(Element sel) {
        boolean has = sel != null;
        editBtn.setEnabled(has);
        dupBtn.setEnabled(has);
        delBtn.setEnabled(has);
        editBtn.setAlpha(has ? 1f : 0.35f);
        dupBtn.setAlpha(has ? 1f : 0.35f);
        delBtn.setAlpha(has ? 1f : 0.35f);
    }

    private String snapLabel() {
        return overlay.getProfile().snapToGrid ? "Snap: On" : "Snap: Off";
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private Button makeChip(String text, View.OnClickListener onClick) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTextColor(0xFFEAEAEA);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setPadding(dp(8), dp(4), dp(8), dp(4));
        b.setOnClickListener(onClick);
        return b;
    }

    private Button makeBarBtn(String text, View.OnClickListener onClick) {
        Button b = new Button(activity);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(onClick);
        return b;
    }

    private void addButtonPrompt() {
        Element el = new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.50f, 0.50f, 0.90f, 0.72f, "", false, "KEY_SPACE");
        overlay.addElement(el);
        showElementDialog(el);
    }

    private void showGlobalOpacityDialog() {
        final NativeControlsProfile p = overlay.getProfile();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        final TextView label = new TextView(activity);
        label.setText("Overlay opacity: " + Math.round(p.globalOpacity * 100) + "%");
        box.addView(label);

        final SeekBar bar = new SeekBar(activity);
        bar.setMax(85);
        bar.setProgress(Math.round((p.globalOpacity - 0.15f) * 100));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                p.globalOpacity = (progress + 15) / 100f;
                label.setText("Overlay opacity: " + (progress + 15) + "%");
                overlay.invalidate();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(bar);

        new AlertDialog.Builder(activity)
                .setTitle("Controller Opacity")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> NativeControlsProfile.save(activity, p))
                .show();
    }

    private void showProfilesDialog() {
        final List<String> names = NativeControlsProfile.listNames(activity);
        List<String> options = new ArrayList<>(names);
        options.add("+ New Profile");
        options.add("Reset Elin Default");
        if (!"Elin Default".equals(overlay.getProfile().name)) {
            options.add("Delete \"" + overlay.getProfile().name + "\"");
        }

        new AlertDialog.Builder(activity)
                .setTitle("Profiles (Active: " + overlay.getProfile().name + ")")
                .setItems(options.toArray(new String[0]), (dialog, which) -> {
                    if (which < names.size()) {
                        String picked = names.get(which);
                        NativeControlsProfile.setActiveName(activity, picked);
                        overlay.setProfile(NativeControlsProfile.load(activity, picked));
                        Toast.makeText(activity, "Loaded: " + picked, Toast.LENGTH_SHORT).show();
                    } else {
                        String action = options.get(which);
                        if ("+ New Profile".equals(action)) {
                            promptNewProfile();
                        } else if ("Reset Elin Default".equals(action)) {
                            NativeControlsProfile def = NativeControlsProfile.elinDefault();
                            NativeControlsProfile.save(activity, def);
                            NativeControlsProfile.setActiveName(activity, def.name);
                            overlay.setProfile(def);
                            Toast.makeText(activity, "Reset Elin Default", Toast.LENGTH_SHORT).show();
                        } else if (action.startsWith("Delete ")) {
                            String old = overlay.getProfile().name;
                            NativeControlsProfile.delete(activity, old);
                            NativeControlsProfile.setActiveName(activity, "Elin Default");
                            overlay.setProfile(NativeControlsProfile.load(activity, "Elin Default"));
                            Toast.makeText(activity, "Deleted: " + old, Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private void promptNewProfile() {
        final EditText input = new EditText(activity);
        input.setHint("Profile name");
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        new AlertDialog.Builder(activity)
                .setTitle("New Profile (copies current layout)")
                .setView(input)
                .setPositiveButton("Create", (d, w) -> {
                    String n = NativeControlsProfile.sanitizeName(input.getText().toString());
                    NativeControlsProfile copy = overlay.getProfile().copyAs(n);
                    NativeControlsProfile.save(activity, copy);
                    NativeControlsProfile.setActiveName(activity, n);
                    overlay.setProfile(copy);
                    Toast.makeText(activity, "Created: " + n, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showElementDialog(final Element el) {
        ScrollView scroll = new ScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));
        scroll.addView(box);

        final NativeInputBinding[] pickedBindings = new NativeInputBinding[4];
        for (int i = 0; i < 4; i++) pickedBindings[i] = el.bindings[i];
        final Shape[] pickedShape = new Shape[] { el.shape };

        final EditText labelInput;
        final CheckBox toggleBox;

        if (el.type == ElementType.BUTTON) {
            TextView lblTitle = new TextView(activity);
            lblTitle.setText("Label (blank = auto from key)");
            box.addView(lblTitle);

            labelInput = new EditText(activity);
            labelInput.setText(el.label);
            labelInput.setSingleLine(true);
            labelInput.setHint("e.g. ESC, F5, Inv, Alt");
            box.addView(labelInput);

            TextView bindTitle = new TextView(activity);
            bindTitle.setPadding(0, dp(8), 0, dp(2));
            bindTitle.setText("Mapped key / mouse button");
            box.addView(bindTitle);

            final Button bindBtn = new Button(activity);
            bindBtn.setAllCaps(false);
            bindBtn.setText(formatBinding(pickedBindings[0]));
            bindBtn.setOnClickListener(v -> showBindingPicker("Choose Key / Mouse Button", pickedBindings[0], chosen -> {
                pickedBindings[0] = chosen;
                bindBtn.setText(formatBinding(chosen));
            }));
            box.addView(bindBtn);

            toggleBox = new CheckBox(activity);
            toggleBox.setText("Toggle switch (tap to lock on/off, great for Shift/Ctrl/Alt)");
            toggleBox.setChecked(el.toggleSwitch);
            box.addView(toggleBox);

            TextView shapeTitle = new TextView(activity);
            shapeTitle.setPadding(0, dp(8), 0, dp(2));
            shapeTitle.setText("Shape");
            box.addView(shapeTitle);

            LinearLayout shapeRow = new LinearLayout(activity);
            shapeRow.setOrientation(LinearLayout.HORIZONTAL);
            final Shape[] shapes = new Shape[] { Shape.CIRCLE, Shape.ROUND_RECT, Shape.RECT };
            final String[] sNames = new String[] { "Circle", "Rounded", "Rect" };
            final Button[] sBtns = new Button[3];
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                Button sb = new Button(activity);
                sb.setText(sNames[i]);
                sb.setAllCaps(false);
                sb.setTextColor(pickedShape[0] == shapes[i] ? 0xFFB6F2B4 : Color.WHITE);
                sb.setOnClickListener(v -> {
                    pickedShape[0] = shapes[idx];
                    for (int j = 0; j < 3; j++) sBtns[j].setTextColor(j == idx ? 0xFFB6F2B4 : Color.WHITE);
                });
                sBtns[i] = sb;
                shapeRow.addView(sb);
            }
            box.addView(shapeRow);
        } else {
            labelInput = null;
            toggleBox = null;

            final String[] dirNames = new String[] { "Up", "Right", "Down", "Left" };
            final Button[] dirBtns = new Button[4];

            LinearLayout presetRow = new LinearLayout(activity);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            Button wasd = new Button(activity);
            wasd.setText("WASD");
            wasd.setAllCaps(false);
            wasd.setTextColor(0xFFB6F2B4);
            wasd.setOnClickListener(v -> {
                pickedBindings[0] = NativeInputBinding.byId("KEY_W");
                pickedBindings[1] = NativeInputBinding.byId("KEY_D");
                pickedBindings[2] = NativeInputBinding.byId("KEY_S");
                pickedBindings[3] = NativeInputBinding.byId("KEY_A");
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            presetRow.addView(wasd);

            Button arrows = new Button(activity);
            arrows.setText("Arrows");
            arrows.setAllCaps(false);
            arrows.setTextColor(0xFFB6F2B4);
            arrows.setOnClickListener(v -> {
                pickedBindings[0] = NativeInputBinding.byId("KEY_UP");
                pickedBindings[1] = NativeInputBinding.byId("KEY_RIGHT");
                pickedBindings[2] = NativeInputBinding.byId("KEY_DOWN");
                pickedBindings[3] = NativeInputBinding.byId("KEY_LEFT");
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            presetRow.addView(arrows);

            Button numpad = new Button(activity);
            numpad.setText("Numpad");
            numpad.setAllCaps(false);
            numpad.setTextColor(0xFFB6F2B4);
            numpad.setOnClickListener(v -> {
                pickedBindings[0] = NativeInputBinding.byId("KEY_KP8");
                pickedBindings[1] = NativeInputBinding.byId("KEY_KP6");
                pickedBindings[2] = NativeInputBinding.byId("KEY_KP2");
                pickedBindings[3] = NativeInputBinding.byId("KEY_KP4");
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            presetRow.addView(numpad);
            box.addView(presetRow);

            for (int i = 0; i < 4; i++) {
                final int dirIdx = i;
                final Button db = new Button(activity);
                db.setAllCaps(false);
                db.setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
                db.setOnClickListener(v -> showBindingPicker("D-Pad " + dirNames[dirIdx], pickedBindings[dirIdx], chosen -> {
                    pickedBindings[dirIdx] = chosen;
                    db.setText(dirNames[dirIdx] + ": " + formatBinding(chosen));
                }));
                dirBtns[i] = db;
                box.addView(db);
            }
        }

        final TextView scaleLbl = new TextView(activity);
        scaleLbl.setPadding(0, dp(10), 0, 0);
        scaleLbl.setText("Size: " + Math.round(el.scale * 100) + "%");
        box.addView(scaleLbl);

        final SeekBar scaleBar = new SeekBar(activity);
        scaleBar.setMax(200);
        scaleBar.setProgress(Math.round((el.scale - 0.5f) * 100));
        scaleBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                scaleLbl.setText("Size: " + (progress + 50) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(scaleBar);

        final TextView opLbl = new TextView(activity);
        opLbl.setPadding(0, dp(8), 0, 0);
        opLbl.setText("Opacity: " + Math.round(el.opacity * 100) + "%");
        box.addView(opLbl);

        final SeekBar opBar = new SeekBar(activity);
        opBar.setMax(85);
        opBar.setProgress(Math.round((el.opacity - 0.15f) * 100));
        opBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                opLbl.setText("Opacity: " + (progress + 15) + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(opBar);

        new AlertDialog.Builder(activity)
                .setTitle(el.type == ElementType.D_PAD ? "Edit D-Pad" : "Edit Button")
                .setView(scroll)
                .setPositiveButton("Save", (d, w) -> {
                    if (labelInput != null) el.label = labelInput.getText().toString().trim();
                    if (toggleBox != null) el.toggleSwitch = toggleBox.isChecked();
                    el.shape = pickedShape[0];
                    for (int i = 0; i < 4; i++) el.bindings[i] = pickedBindings[i];
                    el.scale = (scaleBar.getProgress() + 50) / 100f;
                    el.opacity = (opBar.getProgress() + 15) / 100f;
                    NativeControlsProfile.save(activity, overlay.getProfile());
                    overlay.invalidate();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private interface BindingCallback {
        void onPicked(NativeInputBinding b);
    }

    /**
     * Full searchable + categorized keyboard/mouse picker covering every UnityEngine.KeyCode
     * (Esc, Tab, Shift/Ctrl/Alt/Win, F1-F15, letters, numbers, numpad, arrows, nav, symbols, mouse).
     */
    private void showBindingPicker(String title, NativeInputBinding current, final BindingCallback cb) {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(4));

        final EditText search = new EditText(activity);
        search.setHint("Search any key (e.g. esc, f5, shift, num, ~, mouse)...");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(search);

        HorizontalScrollView catScroll = new HorizontalScrollView(activity);
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catRow = new LinearLayout(activity);
        catRow.setOrientation(LinearLayout.HORIZONTAL);
        catScroll.addView(catRow);
        root.addView(catScroll);

        final ListView listView = new ListView(activity);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(260));
        root.addView(listView, listLp);

        final List<NativeInputBinding> shown = new ArrayList<>();
        final List<String> displayNames = new ArrayList<>();
        final ArrayAdapter<String> adapter = new ArrayAdapter<>(activity,
                android.R.layout.simple_list_item_1, displayNames);
        listView.setAdapter(adapter);

        final String[] activeCat = new String[] { "All" };
        final List<Button> catButtons = new ArrayList<>();

        final Runnable refresh = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            displayNames.clear();
            List<NativeInputBinding> source = NativeInputBinding.inCategory(activeCat[0]);
            for (NativeInputBinding b : source) {
                if (!q.isEmpty()) {
                    String hay = (b.fullName + " " + b.label + " " + b.category + " " + b.id).toLowerCase(Locale.ROOT);
                    if (!hay.contains(q)) continue;
                }
                shown.add(b);
                String mark = (current != null && b.id.equals(current.id)) ? "✓ " : "";
                String tag = (!b.isNone() && "All".equals(activeCat[0])) ? "  [" + b.category + "]" : "";
                displayNames.add(mark + b.fullName + tag);
            }
            adapter.notifyDataSetChanged();
        };

        List<String> cats = new ArrayList<>();
        cats.add("All");
        cats.addAll(NativeInputBinding.categories());
        for (final String cat : cats) {
            final Button cbBtn = makeChip(cat, v -> {
                activeCat[0] = cat;
                for (Button other : catButtons) {
                    other.setTextColor(cat.equals(other.getText().toString()) ? 0xFFB6F2B4 : 0xFFE0E0E0);
                }
                refresh.run();
            });
            cbBtn.setTextColor("All".equals(cat) ? 0xFFB6F2B4 : 0xFFE0E0E0);
            catButtons.add(cbBtn);
            catRow.addView(cbBtn);
        }

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refresh.run(); }
        });

        refresh.run();

        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(root)
                .setNegativeButton("Cancel", null)
                .create();

        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < shown.size()) {
                cb.onPicked(shown.get(position));
                dialog.dismiss();
            }
        });

        dialog.show();
    }

    private static String formatBinding(NativeInputBinding b) {
        if (b == null || b.isNone()) return "(None)";
        return b.fullName;
    }
}
