package app.clean.photos;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/** Crop, quarter turns, mirroring and straightening of the current photo. */
public final class EditActivity extends Activity implements EditView.Listener {
    static final String EXTRA_ID = "id";
    private static final String[] FORMATS = {"Свободно", "Как у фото", "1:1", "4:3", "3:4", "3:2", "2:3", "16:9", "9:16"};
    private static final float[] RATIOS = {0, -1, 1, 4 / 3f, 3 / 4f, 3 / 2f, 2 / 3f, 16 / 9f, 9 / 16f};

    private Item item;
    private EditView view;
    private SeekBar tilt;
    private TextView tiltLabel, format;
    private int formatIndex;
    private float dp;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(0xFF000000);
        getWindow().setNavigationBarColor(0xFF000000);
        item = Session.find(getIntent().getIntExtra(EXTRA_ID, -1));
        if (item == null || item.busy() || item.current() == null) { finish(); return; }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);

        LinearLayout top = row();
        top.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView cancel = button("Отмена", false);
        cancel.setOnClickListener(v -> finish());
        top.addView(cancel, new LinearLayout.LayoutParams(-2, dp(42)));
        TextView title = text("Обрезка и поворот", 17, 0xFFFFFFFF);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView done = button("Готово", true);
        done.setOnClickListener(v -> apply());
        top.addView(done, new LinearLayout.LayoutParams(-2, dp(42)));
        root.addView(top);

        view = new EditView(this);
        view.listener = this;
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout tiltRow = row();
        tiltRow.setPadding(dp(16), dp(6), dp(16), 0);
        tiltLabel = text("", 14, 0xFFFFFFFF);
        tiltLabel.setOnClickListener(v -> tilt.setProgress(450));
        tiltRow.addView(tiltLabel, new LinearLayout.LayoutParams(dp(120), -2));
        tilt = new SeekBar(this);
        tilt.setMax(900);
        tilt.setProgress(450);
        tilt.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user) { view.g.angle = (p - 450) / 10f; view.invalidate(); }
                showTilt();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        tiltRow.addView(tilt, new LinearLayout.LayoutParams(0, dp(40), 1));
        root.addView(tiltRow);

        LinearLayout tools = row();
        tools.setPadding(dp(8), dp(6), dp(8), dp(12));
        TextView left = tool("⟲ 90°"), right = tool("⟳ 90°"), flipH = tool("⇆"), flipV = tool("⇅");
        format = tool("Свободно");
        TextView reset = tool("Сброс");
        left.setOnClickListener(v -> turn(false));
        right.setOnClickListener(v -> turn(true));
        flipH.setOnClickListener(v -> { view.g.mirror(true); syncTilt(); view.invalidate(); });
        flipV.setOnClickListener(v -> { view.g.mirror(false); syncTilt(); view.invalidate(); });
        format.setOnClickListener(v -> pickFormat());
        reset.setOnClickListener(v -> {
            view.g = new Geometry();
            view.ratio = 0;
            formatIndex = 0;
            format.setText(FORMATS[0]);
            syncTilt();
            view.invalidate();
        });
        TextView[] all = {left, right, flipH, flipV, format, reset};
        for (TextView t : all) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), t == format ? 1.6f : 1);
            lp.leftMargin = dp(3);
            lp.rightMargin = dp(3);
            tools.addView(t, lp);
        }
        root.addView(tools);
        setContentView(root);
        showTilt();

        final File f = item.current();
        Session.preview.execute(() -> {
            Bitmap b = null;
            try { b = Images.decode(f, Images.DISPLAY); } catch (Throwable ignored) { }
            final Bitmap fb = b;
            Session.main.post(() -> { if (!isFinishing()) view.setImage(fb); });
        });
    }

    private void turn(boolean cw) {
        view.g.turn(cw);
        if (view.ratio > 0) view.ratio = 1 / view.ratio;
        if (formatIndex >= 3) {                 // 4:3 <-> 3:4 and so on
            formatIndex = formatIndex % 2 == 1 ? formatIndex + 1 : formatIndex - 1;
            if (formatIndex >= FORMATS.length) formatIndex = FORMATS.length - 1;
            format.setText(FORMATS[formatIndex]);
        }
        view.invalidate();
    }

    private void pickFormat() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Формат кадра")
                .setItems(FORMATS, (d, w) -> {
                    formatIndex = w;
                    format.setText(FORMATS[w]);
                    float r = RATIOS[w];
                    if (r < 0) {
                        float[] t = Geometry.turned(view.imgW(), view.imgH(), view.g.quarter);
                        r = t[0] / t[1];
                    }
                    view.ratio = r;
                    view.g.aspect(r, view.imgW(), view.imgH());
                    view.invalidate();
                })
                .show();
    }

    private void syncTilt() {
        tilt.setProgress(Math.round(view.g.angle * 10) + 450);
        showTilt();
    }

    private void showTilt() {
        tiltLabel.setText(String.format(Locale.getDefault(), "Наклон %.1f°", view == null ? 0f : view.g.angle));
    }

    @Override
    public void changed() {
    }

    private void apply() {
        if (!view.g.identity()) Processor.edit(this, item, view.g.copy());
        finish();
    }

    // ---- small UI helpers ----

    private TextView tool(String s) {
        TextView t = button(s, false);
        t.setTextSize(14);
        t.setPadding(dp(4), 0, dp(4), 0);
        return t;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView button(String s, boolean primary) {
        TextView b = text(s, 15, primary ? 0xFF000000 : 0xFFFFFFFF);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setPadding(dp(16), 0, dp(16), 0);
        b.setSingleLine(true);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(22));
        bg.setColor(primary ? 0xFFFFFFFF : 0xFF242426);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33000000 : 0x33FFFFFF), bg, null));
        b.setClickable(true);
        return b;
    }

    private int dp(float v) {
        return Math.round(v * dp);
    }
}
