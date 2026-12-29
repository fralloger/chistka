package app.clean.photos;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class MainActivity extends Activity implements Session.Listener, PaintView.Callback {
    private static final int REQ_PICK = 7;
    private static final int BG = 0xFF0B0B0C, BTN = 0xFF242426, SUB = 0xFF9A9AA0;

    private float dp;
    private View emptyView, editorView;
    private boolean detecting;
    private TextView btnFind, btnMore;
    private TextView emptyModel, title, status, btnAll, btnUndo, btnCompare, btnRevert, btnCopy, btnGo;
    private final TextView[] tools = new TextView[3];
    private PaintView paint;
    private SeekBar size;
    private TextView chip;
    private LinearLayout strip;
    private HorizontalScrollView stripScroll;

    private Item shown;
    private int shownVersions = -1;
    private boolean shownHasFile;
    private int loadToken;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        setContentView(buildUi());
        Session.listener = this;
        Session.start(this);
        getSystemService(android.app.NotificationManager.class).cancel(WorkService.ID_UPDATE);
        if (!Session.updateChecked) {
            Session.updateChecked = true;
            checkUpdate(false);
        }
        boolean fromHistory = (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0;
        rebuildStrip();
        if (state == null && !fromHistory && handleIntent(getIntent())) return;
        select(Session.current >= 0 ? Session.current : Session.items.isEmpty() ? -1 : 0);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        Session.visible = true;
        getSystemService(android.app.NotificationManager.class).cancel(WorkService.ID_DONE);
    }

    @Override
    protected void onPause() {
        Session.visible = false;
        super.onPause();
    }

    // ---- updates ----

    private void checkUpdate(final boolean manual) {
        final android.content.SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!manual && now - prefs.getLong("lastCheck", 0) < 6 * 60 * 60 * 1000L) return;
        prefs.edit().putLong("lastCheck", now).apply();
        if (manual) toast("Проверяю обновления…");
        final android.content.Context app = getApplicationContext();
        new Thread(() -> {
            Updater.Release r = null;
            String err = null;
            try { r = Updater.check(app); } catch (Exception e) { err = e.getMessage(); }
            final Updater.Release fr = r;
            final String fe = err;
            Session.main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fr != null) offerUpdate(fr);
                else if (manual) toast(fe != null ? "Не удалось проверить: " + fe
                        : "Установлена последняя версия " + Updater.installed(this));
            });
        }, "update-check").start();
    }

    private void offerUpdate(final Updater.Release r) {
        String size = r.size > 0 ? " (" + Math.round(r.size / 1e6) + " МБ)" : "";
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Вышла версия " + r.version)
                .setMessage("Сейчас стоит " + Updater.installed(this) + ". Скачать обновление" + size
                        + "? Оно скачается в фоне, потом Android попросит подтвердить установку.")
                .setPositiveButton("Обновить", (d, w) -> { askNotifications(); Updater.start(this, r); })
                .setNegativeButton("Позже", null)
                .show();
    }

    /** Android 13+: the progress and "done" notifications need permission; asked once. */
    private void askNotifications() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        android.content.SharedPreferences prefs = getSharedPreferences("app", MODE_PRIVATE);
        if (prefs.getBoolean("askedNotify", false)) return;
        prefs.edit().putBoolean("askedNotify", true).apply();
        requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 8);
    }

    @Override
    protected void onDestroy() {
        if (Session.listener == this) Session.listener = null;
        super.onDestroy();
    }

    // ---- incoming photos ----

    private boolean handleIntent(Intent i) {
        String a = i.getAction();
        boolean send = Intent.ACTION_SEND.equals(a), multi = Intent.ACTION_SEND_MULTIPLE.equals(a);
        if (!send && !multi) return false;
        List<Uri> uris = new ArrayList<>();
        if (send) {
            Object u = i.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u instanceof Uri) uris.add((Uri) u);
        } else {
            ArrayList<Parcelable> l = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (l != null) for (Parcelable p : l) if (p instanceof Uri) uris.add((Uri) p);
        }
        if (uris.isEmpty()) addClip(i.getClipData(), uris);
        return addUris(uris);
    }

    private static void addClip(ClipData clip, List<Uri> out) {
        if (clip == null) return;
        for (int k = 0; k < clip.getItemCount(); k++) {
            Uri u = clip.getItemAt(k).getUri();
            if (u != null) out.add(u);
        }
    }

    private boolean addUris(List<Uri> uris) {
        if (uris.isEmpty()) return false;
        int first = Session.add(this, uris);
        rebuildStrip();
        select(first >= 0 ? first : Math.max(0, Session.current));
        return true;
    }

    private void pick() {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
            i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit());
        } else {
            i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        try {
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            toast("Не нашёл выбор фото: " + e.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        addClip(data.getClipData(), uris);
        if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
        addUris(uris);
    }

    // ---- selection & loading ----

    private void select(int idx) {
        if (idx < 0 || idx >= Session.items.size()) {
            Session.current = -1;
            emptyView.setVisibility(View.VISIBLE);
            editorView.setVisibility(View.GONE);
            shown = null;
            refresh();
            return;
        }
        Session.current = idx;
        emptyView.setVisibility(View.GONE);
        editorView.setVisibility(View.VISIBLE);
        for (int k = 0; k < strip.getChildCount(); k++) {
            ThumbView t = (ThumbView) strip.getChildAt(k);
            t.selected = k == idx;
            t.invalidate();
        }
        final View tv = strip.getChildAt(idx);
        if (tv != null) stripScroll.post(() ->
                stripScroll.smoothScrollTo(Math.max(0, tv.getLeft() - (stripScroll.getWidth() - tv.getWidth()) / 2), 0));
        Item it = Session.items.get(idx);
        loadShown(it, false);
        refresh();
    }

    private void loadShown(final Item it, final boolean keepView) {
        final int token = ++loadToken;
        shown = it;
        shownVersions = it.versions.size();
        final File f = it.current();
        shownHasFile = f != null;
        if (f == null) {
            paint.setImage(it, null, false);
            refresh();
            return;
        }
        final File orig = it.orig;
        final boolean wantAlt = !it.versions.isEmpty();
        Session.preview.execute(() -> {
            Bitmap b = null;
            try { b = Images.decode(f, Images.DISPLAY); } catch (Throwable ignored) { }
            final Bitmap fb = b;
            Session.main.post(() -> {
                if (token != loadToken) return;
                paint.setImage(it, fb, keepView);
                refresh();
            });
            if (!wantAlt) return;
            Bitmap a = null;
            try { a = Images.decode(orig, Images.DISPLAY); } catch (Throwable ignored) { }
            final Bitmap fa = a;
            Session.main.post(() -> {
                if (token != loadToken) return;
                paint.setAlt(fa);
                refresh();
            });
        });
    }

    @Override
    public void onItemChanged(Item it) {
        ThumbView tv = thumbFor(it);
        if (tv != null) tv.invalidate();
        if (it == Session.current()) {
            if (shown != it || it.versions.size() != shownVersions || (!shownHasFile && it.current() != null))
                loadShown(it, shown == it);
            else if (paint.item() == it) paint.renderOverlay();
        }
        refresh();
    }

    @Override
    public void onModelState() {
        refresh();
    }

    @Override
    public void onStrokesChanged() {
        ThumbView tv = thumbFor(Session.current());
        if (tv != null) tv.invalidate();
        refresh();
    }

    private ThumbView thumbFor(Item it) {
        for (int k = 0; k < strip.getChildCount(); k++) {
            ThumbView t = (ThumbView) strip.getChildAt(k);
            if (t.item == it) return t;
        }
        return null;
    }

    private void refresh() {
        String model = Session.modelState == Session.MODEL_LOADING ? "Нейросеть загружается…"
                : Session.modelState == Session.MODEL_READY ? "Нейросеть готова, работает без интернета"
                : "Нейросеть не загрузилась: " + Session.modelError;
        emptyModel.setText(model);
        Item it = Session.current();
        if (it == null) return;
        int idx = Session.current, n = Session.items.size();
        title.setText(n > 1 ? "Фото " + (idx + 1) + " из " + n : "Фото");

        String st, over = null;
        boolean locked = it.busy() || it.orig == null;
        if (it.loadError != null) {
            st = it.loadError + ". Удержи миниатюру, чтобы убрать её из списка";
            over = "Не открылось";
        } else if (it.orig == null) {
            st = "Загрузка…";
            over = "Загрузка…";
        } else if (it.state == Item.QUEUED) {
            st = Session.modelState == Session.MODEL_LOADING ? "Жду, пока загрузится нейросеть…" : "В очереди";
            over = "В очереди…";
        } else if (it.state == Item.WORKING) {
            st = it.task + "…" + (it.progress != null ? " часть " + it.progress : "");
            over = st;
        } else if (it.state == Item.ERROR) {
            st = "Ошибка: " + it.error;
        } else if (!it.strokes.isEmpty()) {
            st = paint.tool == Stroke.RECT
                    ? "Красным — то, что уберётся. Лишнюю рамку убери касанием"
                    : "Красным — то, что уберётся. Готово — жми «Убрать»";
        } else if (!it.versions.isEmpty()) {
            st = "Сохранено в Pictures/Clean" + (it.versions.size() > 1 ? " · версий: " + it.versions.size() : "")
                    + ". Осталось что-то — закрась и убери ещё раз";
        } else {
            st = paint.tool == Stroke.RECT
                    ? "«Найти» отметит надписи сам, или обведи рамкой. Двумя пальцами — зум"
                    : "Закрась надпись пальцем. Двумя пальцами — приблизить";
        }
        if (Session.modelState == Session.MODEL_FAILED) st = "Нейросеть не загрузилась: " + Session.modelError;
        status.setText(st);
        paint.setStatus(locked, over);

        enable(btnGo, !locked && !it.strokes.isEmpty());
        enable(btnUndo, !locked && !it.strokes.isEmpty());
        enable(btnRevert, !it.busy() && !it.versions.isEmpty());
        enable(btnCompare, !it.versions.isEmpty() && paint.hasAlt());
        enable(btnCopy, !locked && !it.strokes.isEmpty() && n > 1);
        int marked = 0;
        for (Item x : Session.items) if (!x.busy() && x.orig != null && !x.strokes.isEmpty()) marked++;
        btnAll.setVisibility(marked >= 2 ? View.VISIBLE : View.GONE);
        btnAll.setText("Все (" + marked + ")");
        enable(btnFind, !detecting && !locked);
        if (detecting) status.setText("Ищу надписи…");
        boolean frameTool = paint.tool == Stroke.RECT;
        size.setVisibility(frameTool ? View.GONE : View.VISIBLE);
        chip.setVisibility(frameTool ? View.VISIBLE : View.GONE);
        chip.setText(paint.refine ? "✓ Только буквы" : "Только буквы");
        ((GradientDrawable) ((RippleDrawable) chip.getBackground()).getDrawable(0)).setColor(paint.refine ? 0xFFFFFFFF : BTN);
        chip.setTextColor(paint.refine ? 0xFF000000 : 0xFFFFFFFF);
        for (int k = 0; k < tools.length; k++) {
            boolean on = paint.tool == k;
            ((GradientDrawable) ((RippleDrawable) tools[k].getBackground()).getDrawable(0)).setColor(on ? 0xFFFFFFFF : BTN);
            tools[k].setTextColor(on ? 0xFF000000 : 0xFFFFFFFF);
        }
    }

    // ---- actions ----

    private void go() {
        Item it = Session.current();
        if (it == null) return;
        if (it.strokes.isEmpty()) { toast("Сначала закрась то, что нужно убрать"); return; }
        askNotifications();
        Processor.submit(this, it);
        // move on to the next photo that has not been cleaned yet
        int n = Session.items.size();
        for (int k = 1; k < n; k++) {
            int j = (Session.current + k) % n;
            Item x = Session.items.get(j);
            if (!x.busy() && x.versions.isEmpty() && x.loadError == null) { select(j); return; }
        }
        refresh();
    }

    /** «⋯»: crop/turn, upscaling, updates. */
    private void showMenu() {
        final Item it = Session.current();
        android.widget.PopupMenu pm = new android.widget.PopupMenu(this, btnMore);
        android.view.Menu m = pm.getMenu();
        boolean ready = it != null && !it.busy() && it.current() != null;
        m.add(0, 1, 0, "Обрезка и поворот").setEnabled(ready);
        int[] wh = ready ? size(it.current()) : null;
        boolean x2 = ready && wh != null && Upscaler.fits(wh[0], wh[1], 2);
        boolean x4 = ready && wh != null && Upscaler.fits(wh[0], wh[1], 4);
        m.add(0, 2, 0, x2 ? "Улучшить ×2 (" + mp(wh, 2) + ")" : "Улучшить ×2 — фото уже большое").setEnabled(x2);
        m.add(0, 3, 0, x4 ? "Улучшить ×4 (" + mp(wh, 4) + ")" : "Улучшить ×4 — фото уже большое").setEnabled(x4);
        int many = 0;
        for (Item x : Session.items) if (!x.busy() && x.current() != null) many++;
        if (many > 1) m.add(0, 4, 0, "Улучшить ×2 все подходящие (" + many + ")");
        m.add(0, 5, 0, "Проверить обновления");
        pm.setOnMenuItemClickListener(mi -> {
            switch (mi.getItemId()) {
                case 1:
                    startActivity(new Intent(this, EditActivity.class).putExtra(EditActivity.EXTRA_ID, it.id));
                    return true;
                case 2: case 3:
                    askNotifications();
                    Processor.upscale(this, it, mi.getItemId() == 2 ? 2 : 4);
                    refresh();
                    return true;
                case 4:
                    upscaleAll();
                    return true;
                case 5:
                    checkUpdate(true);
                    return true;
            }
            return false;
        });
        pm.show();
    }

    private void upscaleAll() {
        askNotifications();
        int n = 0, big = 0;
        for (Item x : new ArrayList<>(Session.items)) {
            if (x.busy() || x.current() == null) continue;
            int[] wh = size(x.current());
            if (wh != null && Upscaler.fits(wh[0], wh[1], 2)) { Processor.upscale(this, x, 2); n++; } else big++;
        }
        toast("Улучшаю ×2: " + n + " фото" + (big > 0 ? ", пропущено больших: " + big : ""));
        refresh();
    }

    /** Pixel size with EXIF orientation applied. */
    private static int[] size(File f) {
        android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        android.graphics.BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth <= 0) return null;
        int r = Images.orientation(f);
        return r >= 5 && r <= 8 ? new int[]{o.outHeight, o.outWidth} : new int[]{o.outWidth, o.outHeight};
    }

    private static String mp(int[] wh, int k) {
        return wh[0] * k + "×" + wh[1] * k;
    }

    private void findText() {
        final Item it = Session.current();
        if (it == null || detecting) return;
        final List<Item> others = new ArrayList<>();
        for (Item x : Session.items) if (x != it && !x.busy() && x.orig != null) others.add(x);
        if (others.isEmpty()) {
            detect(java.util.Collections.singletonList(it));
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Найти надписи")
                .setItems(new String[]{"На этом фото", "На всех фото (" + (others.size() + 1) + ")"}, (d, w) -> {
                    if (w == 0) {
                        detect(java.util.Collections.singletonList(it));
                    } else {
                        List<Item> all = new ArrayList<>();
                        all.add(it);
                        all.addAll(others);
                        detect(all);
                    }
                })
                .show();
    }

    /** Runs the text detector and puts a "letters only" frame on every caption it finds. */
    private void detect(List<Item> targets) {
        final List<Item> items = new ArrayList<>(targets);
        final List<File> files = new ArrayList<>();
        for (Item x : items) files.add(x.current());
        detecting = true;
        refresh();
        final android.content.Context app = getApplicationContext();
        Session.detect.execute(() -> {
            int found = 0, photos = 0;
            String error = null;
            for (int k = 0; k < items.size(); k++) {
                final Item x = items.get(k);
                final List<float[]> frames;
                try {
                    Bitmap b = Images.decode(files.get(k), Images.DISPLAY);
                    frames = TextDetector.get(app).detect(b);
                    b.recycle();
                } catch (Throwable t) {
                    error = String.valueOf(t.getMessage());
                    break;
                }
                if (frames.isEmpty()) continue;
                found += frames.size();
                photos++;
                Session.main.post(() -> {
                    if (x.busy()) return;
                    for (float[] f : frames) {
                        if (overlapsFrame(x, f)) continue;     // found before: do not stack frames
                        Stroke s = new Stroke(Stroke.RECT, 0);
                        s.add(f[0], f[1]);
                        s.add(f[2], f[3]);
                        s.refine = true;
                        s.inner = new float[]{f[4], f[5], f[6], f[7]};
                        x.strokes.add(s);
                    }
                    Session.changed(x);
                });
            }
            final int fFound = found, fPhotos = photos;
            final String fError = error;
            Session.main.post(() -> {
                detecting = false;
                if (fError != null) toast("Поиск не удался: " + fError);
                else if (fFound == 0) toast("Надписей не нашлось — обведи рамкой сам");
                else toast("Найдено надписей: " + fFound + (items.size() > 1 ? " на " + fPhotos + " фото" : "")
                            + ". Проверь красное и жми «Убрать»");
                refresh();
            });
        });
    }

    private static boolean overlapsFrame(Item x, float[] f) {
        for (Stroke s : x.strokes) {
            if (s.type != Stroke.RECT || s.n < 4) continue;
            float l = Math.max(f[0], Math.min(s.p[0], s.p[2])), r = Math.min(f[2], Math.max(s.p[0], s.p[2]));
            float t = Math.max(f[1], Math.min(s.p[1], s.p[3])), b = Math.min(f[3], Math.max(s.p[1], s.p[3]));
            if (r <= l || b <= t) continue;
            float inter = (r - l) * (b - t), area = (f[2] - f[0]) * (f[3] - f[1]);
            if (inter > 0.6f * area) return true;
        }
        return false;
    }

    private void goAll() {
        askNotifications();
        for (Item x : new ArrayList<>(Session.items))
            if (!x.busy() && x.orig != null && !x.strokes.isEmpty()) Processor.submit(this, x);
        refresh();
    }

    private void undoStroke() {
        Item it = Session.current();
        if (it == null || it.strokes.isEmpty()) return;
        it.strokes.remove(it.strokes.size() - 1);
        paint.renderOverlay();
        onStrokesChanged();
    }

    private void clearStrokes() {
        Item it = Session.current();
        if (it == null || it.strokes.isEmpty()) return;
        it.strokes.clear();
        paint.renderOverlay();
        onStrokesChanged();
        toast("Разметка стёрта");
    }

    private void copyToAll() {
        Item it = Session.current();
        if (it == null || it.strokes.isEmpty()) return;
        int count = 0;
        for (Item x : Session.items) {
            if (x == it || x.busy() || x.loadError != null || !x.strokes.isEmpty()) continue;
            for (Stroke s : it.strokes) x.strokes.add(s.copy());
            count++;
            ThumbView tv = thumbFor(x);
            if (tv != null) tv.invalidate();
        }
        refresh();
        if (count == 0) {
            toast("На остальных фото уже есть своя разметка");
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Разметка скопирована")
                .setMessage("Та же область отмечена ещё на " + count + " фото. Убрать сразу на всех или сначала проверить каждое?")
                .setPositiveButton("Убрать на всех", (d, w) -> goAll())
                .setNegativeButton("Проверю сам", null)
                .show();
    }

    private void askRemove(final Item it) {
        if (it.busy()) { toast("Подожди, это фото сейчас обрабатывается"); return; }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setMessage("Убрать фото из списка? Уже сохранённый результат останется в галерее.")
                .setPositiveButton("Убрать", (d, w) -> {
                    Session.remove(it);
                    rebuildStrip();
                    select(Session.current);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ---- UI ----

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        // empty state
        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(32), 0, dp(32), 0);
        TextView logo = text("Чистка", 40, 0xFFFFFFFF);
        logo.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        empty.addView(logo);
        TextView sub = text("Убирает надписи и водяные знаки прямо на телефоне", 16, SUB);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(8), 0, dp(28));
        empty.addView(sub);
        TextView pickBtn = button("Выбрать фото", true);
        pickBtn.setOnClickListener(v -> pick());
        empty.addView(pickBtn, new LinearLayout.LayoutParams(dp(220), dp(52)));
        TextView hint = text("Или в Галерее выдели одно или несколько фото → «Поделиться» → «Чистка»", 14, SUB);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(24), 0, dp(8));
        empty.addView(hint);
        emptyModel = text("", 13, 0xFF6C6C72);
        emptyModel.setGravity(Gravity.CENTER);
        empty.addView(emptyModel);
        TextView ver = text("Версия " + Updater.installed(this) + " · проверить обновления", 13, 0xFF8E8E93);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, dp(16), 0, dp(8));
        ver.setOnClickListener(v -> checkUpdate(true));
        empty.addView(ver);
        emptyView = empty;
        root.addView(empty, new FrameLayout.LayoutParams(-1, -1));

        // editor
        LinearLayout ed = new LinearLayout(this);
        ed.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = row();
        top.setPadding(dp(8), dp(6), dp(8), dp(6));
        TextView add = button("+", false);
        add.setTextSize(22);
        add.setPadding(0, 0, 0, dp(2));
        add.setOnClickListener(v -> pick());
        top.addView(add, new LinearLayout.LayoutParams(dp(44), dp(44)));
        title = text("", 17, 0xFFFFFFFF);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setSingleLine(true);
        title.setOnLongClickListener(v -> { checkUpdate(true); return true; });
        title.setPadding(dp(12), 0, dp(8), 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        btnFind = button("Найти", false);
        btnFind.setTextSize(13);
        btnFind.setPadding(dp(14), 0, dp(14), 0);
        btnFind.setOnClickListener(v -> findText());
        top.addView(btnFind, new LinearLayout.LayoutParams(-2, dp(40)));
        btnAll = button("", true);
        btnAll.setTextSize(13);
        btnAll.setPadding(dp(14), 0, dp(14), 0);
        btnAll.setOnClickListener(v -> goAll());
        LinearLayout.LayoutParams allLp = new LinearLayout.LayoutParams(-2, dp(40));
        allLp.leftMargin = dp(6);
        top.addView(btnAll, allLp);
        btnMore = button("⋯", false);
        btnMore.setTextSize(20);
        btnMore.setPadding(0, 0, 0, dp(4));
        btnMore.setOnClickListener(v -> showMenu());
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(dp(44), dp(40));
        moreLp.leftMargin = dp(6);
        top.addView(btnMore, moreLp);
        ed.addView(top);
        status = text("", 13, SUB);
        status.setMaxLines(2);
        status.setPadding(dp(16), 0, dp(16), dp(6));
        ed.addView(status);

        paint = new PaintView(this);
        paint.callback = this;
        ed.addView(paint, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout toolRow = row();
        toolRow.setPadding(dp(8), dp(8), dp(8), dp(4));
        String[] names = {"Кисть", "Ластик", "Рамка"};
        for (int k = 0; k < 3; k++) {
            final int tool = k;
            TextView t = button(names[k], false);
            t.setTextSize(13);
            t.setPadding(dp(12), 0, dp(12), 0);
            t.setOnClickListener(v -> { paint.tool = tool; refresh(); });
            tools[k] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(38));
            lp.rightMargin = dp(4);
            toolRow.addView(t, lp);
        }
        size = new SeekBar(this);
        size.setMax(100);
        size.setProgress(20);
        size.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                paint.brushPx = dp * (6 + p * 1.14f);
                if (user) paint.previewBrush();
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        paint.brushPx = dp * (6 + 20 * 1.14f);
        toolRow.addView(size, new LinearLayout.LayoutParams(0, dp(38), 1));
        chip = button("Только буквы", false);
        chip.setTextSize(13);
        chip.setOnClickListener(v -> {
            paint.setRefineAll(!paint.refine);
            onStrokesChanged();
            toast(paint.refine ? "Уберутся только найденные буквы" : "Уберётся вся рамка");
        });
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(0, dp(38), 1);
        chipLp.leftMargin = dp(4);
        chipLp.rightMargin = dp(4);
        toolRow.addView(chip, chipLp);
        btnUndo = button("↶", false);
        btnUndo.setTextSize(20);
        btnUndo.setOnClickListener(v -> undoStroke());
        btnUndo.setOnLongClickListener(v -> { clearStrokes(); return true; });
        toolRow.addView(btnUndo, new LinearLayout.LayoutParams(dp(44), dp(38)));
        ed.addView(toolRow);

        stripScroll = new HorizontalScrollView(this);
        stripScroll.setHorizontalScrollBarEnabled(false);
        strip = row();
        strip.setPadding(dp(6), 0, dp(6), 0);
        stripScroll.addView(strip);
        ed.addView(stripScroll, new LinearLayout.LayoutParams(-1, dp(72)));

        LinearLayout act = row();
        act.setPadding(dp(8), dp(4), dp(8), dp(10));
        btnCompare = button("Было", false);
        btnCompare.setOnTouchListener((v, e) -> {
            if (!v.isEnabled()) return false;
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) paint.setShowAlt(true);
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) paint.setShowAlt(false);
            return false;
        });
        btnCompare.setOnClickListener(v -> { });
        btnRevert = button("Откат", false);
        btnRevert.setOnClickListener(v -> {
            Item it = Session.current();
            if (it != null) Processor.revert(this, it);
        });
        btnCopy = button("На все", false);
        btnCopy.setOnClickListener(v -> copyToAll());
        btnGo = button("Убрать", true);
        btnGo.setOnClickListener(v -> go());
        TextView[] acts = {btnCompare, btnRevert, btnCopy};
        for (TextView b : acts) {
            b.setPadding(dp(12), 0, dp(12), 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(48));
            lp.rightMargin = dp(6);
            act.addView(b, lp);
        }
        act.addView(btnGo, new LinearLayout.LayoutParams(0, dp(48), 1));
        ed.addView(act);

        editorView = ed;
        root.addView(ed, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private void rebuildStrip() {
        strip.removeAllViews();
        for (final Item it : Session.items) {
            ThumbView t = new ThumbView(this, it);
            t.setOnClickListener(v -> select(Session.items.indexOf(it)));
            t.setOnLongClickListener(v -> { askRemove(it); return true; });
            strip.addView(t, new LinearLayout.LayoutParams(dp(66), dp(66)));
        }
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
        bg.setCornerRadius(dp(24));
        bg.setColor(primary ? 0xFFFFFFFF : BTN);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33000000 : 0x33FFFFFF), bg, null));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    private void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.35f);
    }

    private int dp(float v) {
        return Math.round(v * dp);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
