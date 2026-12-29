package com.elindroid.ui;

import android.app.Activity;
import android.graphics.Color;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import com.elindroid.ui.VirtualControlsProfile.Element;
import com.elindroid.ui.VirtualControlsProfile.ElementType;
import com.elindroid.ui.VirtualControlsProfile.Shape;
import com.winlator.inputcontrols.Binding;

import java.util.ArrayList;
import java.util.List;

/**
 * In-game toolbar and property dialogs for editing the virtual controller overlay.
 */
public final class VirtualControlsEditor implements VirtualControlsOverlay.Listener {
    private final Activity activity;
    private final VirtualControlsOverlay overlay;
    private final HorizontalScrollView toolbarScroll;
    private final Button editBtn, dupBtn, delBtn, snapBtn;

    public VirtualControlsEditor(Activity activity, FrameLayout root, VirtualControlsOverlay overlay) {
        this.activity = activity;
        this.overlay = overlay;
        overlay.setListener(this);

        toolbarScroll = new HorizontalScrollView(activity);
        toolbarScroll.setHorizontalScrollBarEnabled(false);
        toolbarScroll.setBackgroundColor(0xDD1C1F1C);
        toolbarScroll.setVisibility(View.GONE);

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(4), dp(2), dp(4), dp(2));

        bar.addView(makeBtn("+ Key", v -> addButtonPrompt()));
        bar.addView(makeBtn("+ D-Pad", v -> {
            Element el = new Element(ElementType.D_PAD, Shape.CIRCLE, 0.25f, 0.55f, 1.1f, 0.75f, "", false,
                Binding.KEY_W, Binding.KEY_D, Binding.KEY_S, Binding.KEY_A);
            overlay.addElement(el);
            showElementDialog(el);
        }));

        editBtn = makeBtn("Edit", v -> {
            Element sel = overlay.getSelected();
            if (sel != null) showElementDialog(sel);
        });
        bar.addView(editBtn);

        dupBtn = makeBtn("Copy", v -> overlay.duplicateSelected());
        bar.addView(dupBtn);

        delBtn = makeBtn("Delete", v -> overlay.removeSelected());
        bar.addView(delBtn);

        snapBtn = makeBtn("Snap: ON", v -> {
            boolean next = !overlay.isSnapToGrid();
            overlay.setSnapToGrid(next);
            ((Button) v).setText(next ? "Snap: ON" : "Snap: OFF");
        });
        bar.addView(snapBtn);

        bar.addView(makeBtn("Opacity", v -> showGlobalOpacityDialog()));
        bar.addView(makeBtn("Profiles", v -> showProfilesDialog()));

        Button done = makeBtn("Done", v -> exit());
        done.setTextColor(0xFFB6F2B4);
        bar.addView(done);

        toolbarScroll.addView(bar);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.TOP);
        root.addView(toolbarScroll, lp);
        updateSelectionButtons(null);
    }

    public void enter() {
        overlay.setEditMode(true);
        toolbarScroll.setVisibility(View.VISIBLE);
        toolbarScroll.bringToFront();
        updateSelectionButtons(overlay.getSelected());
        Toast.makeText(activity, "Drag buttons to move. Double-tap or tap Edit to change keys.", Toast.LENGTH_SHORT).show();
    }

    public void exit() {
        overlay.setEditMode(false);
        toolbarScroll.setVisibility(View.GONE);
    }

    public boolean isEditing() {
        return overlay.isEditMode();
    }

    @Override
    public void onSelectionChanged(Element element) {
        updateSelectionButtons(element);
    }

    @Override
    public void onEditRequested(Element element) {
        showElementDialog(element);
    }

    private void updateSelectionButtons(Element el) {
        boolean has = el != null;
        editBtn.setEnabled(has);
        dupBtn.setEnabled(has);
        delBtn.setEnabled(has);
        float a = has ? 1.0f : 0.4f;
        editBtn.setAlpha(a);
        dupBtn.setAlpha(a);
        delBtn.setAlpha(a);
    }

    private int dp(int v) {
        return Math.round(v * activity.getResources().getDisplayMetrics().density);
    }

    private Button makeBtn(String text, View.OnClickListener onClick) {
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
        Element el = new Element(ElementType.BUTTON, Shape.ROUND_RECT, 0.50f, 0.50f, 1.0f, 0.75f, "", false, Binding.KEY_SPACE);
        overlay.addElement(el);
        showElementDialog(el);
    }

    private void showGlobalOpacityDialog() {
        final VirtualControlsProfile p = overlay.getProfile();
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
            .setPositiveButton("Save", (d, w) -> VirtualControlsProfile.save(activity, p))
            .show();
    }

    private void showProfilesDialog() {
        final List<String> names = VirtualControlsProfile.listProfileNames(activity);
        List<String> options = new ArrayList<>(names);
        options.add("+ New Profile");
        options.add("Reset Elin Default");
        if (!"Elin Default".equals(overlay.getProfile().name)) {
            options.add("Delete \"" + overlay.getProfile().name + "\"");
        }

        new AlertDialog.Builder(activity)
            .setTitle("Control Profiles (Active: " + overlay.getProfile().name + ")")
            .setItems(options.toArray(new String[0]), (dialog, which) -> {
                if (which < names.size()) {
                    String picked = names.get(which);
                    VirtualControlsProfile.setActiveProfileName(activity, picked);
                    overlay.setProfile(VirtualControlsProfile.load(activity, picked));
                    Toast.makeText(activity, "Loaded: " + picked, Toast.LENGTH_SHORT).show();
                }
                else {
                    String action = options.get(which);
                    if ("+ New Profile".equals(action)) {
                        promptNewProfile();
                    }
                    else if ("Reset Elin Default".equals(action)) {
                        VirtualControlsProfile def = VirtualControlsProfile.elinDefault();
                        VirtualControlsProfile.save(activity, def);
                        VirtualControlsProfile.setActiveProfileName(activity, def.name);
                        overlay.setProfile(def);
                        Toast.makeText(activity, "Reset Elin Default", Toast.LENGTH_SHORT).show();
                    }
                    else if (action.startsWith("Delete ")) {
                        String old = overlay.getProfile().name;
                        VirtualControlsProfile.delete(activity, old);
                        VirtualControlsProfile.setActiveProfileName(activity, "Elin Default");
                        overlay.setProfile(VirtualControlsProfile.load(activity, "Elin Default"));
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
                String n = VirtualControlsProfile.sanitizeName(input.getText().toString());
                VirtualControlsProfile copy = VirtualControlsProfile.load(activity, overlay.getProfile().name);
                // Copy current in-memory edits instead of disk if user hasn't exited edit mode yet.
                copy.name = n;
                copy.elements.clear();
                copy.globalOpacity = overlay.getProfile().globalOpacity;
                for (Element e : overlay.getProfile().elements) {
                    copy.elements.add(new Element(e.type, e.shape, e.x, e.y, e.scale, e.opacity, e.label, e.toggleSwitch,
                        e.bindings[0], e.bindings[1], e.bindings[2], e.bindings[3]));
                }
                VirtualControlsProfile.save(activity, copy);
                VirtualControlsProfile.setActiveProfileName(activity, n);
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

        final EditText labelInput;
        final CheckBox toggleBox;
        final Shape[] pickedShape = new Shape[]{el.shape};
        final Binding[] pickedBindings = new Binding[]{
            el.bindings[0], el.bindings[1], el.bindings[2], el.bindings[3]
        };

        if (el.type == ElementType.BUTTON) {
            TextView lblTitle = new TextView(activity);
            lblTitle.setText("Label (blank = auto from key)");
            box.addView(lblTitle);

            labelInput = new EditText(activity);
            labelInput.setText(el.label);
            labelInput.setSingleLine(true);
            labelInput.setHint("e.g. INV, WAIT, ESC");
            box.addView(labelInput);

            final Button bindBtn = new Button(activity);
            bindBtn.setAllCaps(false);
            bindBtn.setText("Key / Mouse: " + formatBinding(pickedBindings[0]));
            bindBtn.setOnClickListener(v -> showBindingPicker("Select Key / Mouse", pickedBindings[0], chosen -> {
                pickedBindings[0] = chosen;
                bindBtn.setText("Key / Mouse: " + formatBinding(chosen));
            }));
            box.addView(bindBtn);

            final Button shapeBtn = new Button(activity);
            shapeBtn.setAllCaps(false);
            shapeBtn.setText("Shape: " + pickedShape[0].name());
            shapeBtn.setOnClickListener(v -> {
                Shape[] all = Shape.values();
                int next = (pickedShape[0].ordinal() + 1) % all.length;
                pickedShape[0] = all[next];
                shapeBtn.setText("Shape: " + pickedShape[0].name());
            });
            box.addView(shapeBtn);

            toggleBox = new CheckBox(activity);
            toggleBox.setText("Toggle (sticky hold — good for Shift/Ctrl/Alt)");
            toggleBox.setChecked(el.toggleSwitch);
            box.addView(toggleBox);
        }
        else {
            labelInput = null;
            toggleBox = null;

            TextView presetLabel = new TextView(activity);
            presetLabel.setText("Quick presets");
            box.addView(presetLabel);

            LinearLayout presetRow = new LinearLayout(activity);
            presetRow.setOrientation(LinearLayout.HORIZONTAL);
            final Button[] dirBtns = new Button[4];
            final String[] dirNames = new String[]{"Up", "Right", "Down", "Left"};

            Button wasd = makeBtn("WASD", v -> {
                pickedBindings[0] = Binding.KEY_W;
                pickedBindings[1] = Binding.KEY_D;
                pickedBindings[2] = Binding.KEY_S;
                pickedBindings[3] = Binding.KEY_A;
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            wasd.setTextColor(0xFFB6F2B4);
            presetRow.addView(wasd);

            Button arrows = makeBtn("Arrows", v -> {
                pickedBindings[0] = Binding.KEY_UP;
                pickedBindings[1] = Binding.KEY_RIGHT;
                pickedBindings[2] = Binding.KEY_DOWN;
                pickedBindings[3] = Binding.KEY_LEFT;
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            arrows.setTextColor(0xFFB6F2B4);
            presetRow.addView(arrows);

            Button numpad = makeBtn("Numpad", v -> {
                pickedBindings[0] = Binding.KEY_KP_8;
                pickedBindings[1] = Binding.KEY_KP_6;
                pickedBindings[2] = Binding.KEY_KP_2;
                pickedBindings[3] = Binding.KEY_KP_4;
                for (int i = 0; i < 4; i++) dirBtns[i].setText(dirNames[i] + ": " + formatBinding(pickedBindings[i]));
            });
            numpad.setTextColor(0xFFB6F2B4);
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
        opLbl.setText("Button opacity: " + Math.round(el.opacity * 100) + "%");
        box.addView(opLbl);

        final SeekBar opBar = new SeekBar(activity);
        opBar.setMax(85);
        opBar.setProgress(Math.round((el.opacity - 0.15f) * 100));
        opBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                opLbl.setText("Button opacity: " + (progress + 15) + "%");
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
                VirtualControlsProfile.save(activity, overlay.getProfile());
                overlay.invalidate();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private interface BindingCallback {
        void onPicked(Binding b);
    }

    private void showBindingPicker(String title, Binding current, final BindingCallback cb) {
        final List<Binding> all = VirtualControlsProfile.assignableBindings();
        String[] labels = new String[all.size()];
        int checked = 0;
        for (int i = 0; i < all.size(); i++) {
            Binding b = all.get(i);
            labels[i] = formatBinding(b);
            if (b == current) checked = i;
        }
        new AlertDialog.Builder(activity)
            .setTitle(title)
            .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                cb.onPicked(all.get(which));
                dialog.dismiss();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private static String formatBinding(Binding b) {
        if (b == null || b == Binding.NONE) return "(None)";
        switch (b) {
            case MOUSE_LEFT_BUTTON: return "Mouse Left Click";
            case MOUSE_RIGHT_BUTTON: return "Mouse Right Click";
            case MOUSE_MIDDLE_BUTTON: return "Mouse Middle Click";
            case MOUSE_SCROLL_UP: return "Mouse Wheel Up";
            case MOUSE_SCROLL_DOWN: return "Mouse Wheel Down";
            default:
                return (b.isKeyboard() ? "Key: " : "") + b.toString();
        }
    }
}
