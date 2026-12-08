package ha.chi.mia.ui.shell;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅 dev 包自检快照 I/O 与视图测量辅助：
 * - 优先直写 /sdcard/hachimia/parity/；无所有文件权限时自动改用零权限 MediaStore.Downloads
 *   输出到 /sdcard/Download/hachimia-parity/（Android 10+ 零权限、宿主 shell 可直接读取）。
 */
final class NativeParityIo {
    private static final String SUBDIR = "hachimia-parity";
    private static final String REL_PATH = Environment.DIRECTORY_DOWNLOADS + "/" + SUBDIR;

    private final Context ctx;
    private final File directDir;
    private final boolean useMediaStore;

    private NativeParityIo(Context ctx, File directDir, boolean useMediaStore) {
        this.ctx = ctx.getApplicationContext();
        this.directDir = directDir;
        this.useMediaStore = useMediaStore;
    }

    static NativeParityIo open(Context ctx) {
        File preferred = new File("/sdcard/hachimia/parity");
        try {
            if (preferred.exists() || preferred.mkdirs()) {
                File probe = new File(preferred, ".write_probe");
                try (FileOutputStream fos = new FileOutputStream(probe)) { fos.write('1'); }
                probe.delete();
                return new NativeParityIo(ctx, preferred, false);
            }
        } catch (Exception ignored) { /* 无直写权限时改走零权限 MediaStore.Downloads */ }
        if (Build.VERSION.SDK_INT >= 29) {
            return new NativeParityIo(ctx, null, true);
        }
        File ext = ctx.getExternalFilesDir("parity");
        File dir = ext != null ? ext : new File(ctx.getFilesDir(), "parity");
        dir.mkdirs();
        return new NativeParityIo(ctx, dir, false);
    }

    String displayLocation() {
        if (useMediaStore) return "/sdcard/" + REL_PATH;
        return directDir != null ? directDir.getAbsolutePath() : "";
    }

    void writeBytes(String fileName, String mime, byte[] data) throws Exception {
        if (!useMediaStore) {
            if (directDir != null && !directDir.exists()) directDir.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(new File(directDir, fileName))) {
                fos.write(data);
            }
            return;
        }
        if (Build.VERSION.SDK_INT < 29) throw new IllegalStateException("MediaStore.Downloads requires API 29+");
        ContentResolver cr = ctx.getContentResolver();
        Uri col = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND ("
            + MediaStore.MediaColumns.RELATIVE_PATH + "=? OR "
            + MediaStore.MediaColumns.RELATIVE_PATH + "=?)";
        try {
            cr.delete(col, sel, new String[] { fileName, REL_PATH + "/", REL_PATH });
        } catch (Exception ignored) { /* 忽略非本应用历史记录删除限制 */ }

        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        cv.put(MediaStore.MediaColumns.RELATIVE_PATH, REL_PATH);
        cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = cr.insert(col, cv);
        if (uri == null) throw new IllegalStateException("MediaStore.insert failed for " + fileName);
        try (OutputStream os = cr.openOutputStream(uri, "w")) {
            if (os == null) throw new IllegalStateException("openOutputStream null for " + fileName);
            os.write(data);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, done, null, null);
    }

    void savePng(View v, int bgColor, String fileName) throws Exception {
        int w = Math.max(1, v.getWidth());
        int h = Math.max(1, Math.min(v.getHeight(), 4096));
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas c = new Canvas(bmp);
            c.drawColor(bgColor);
            v.draw(c);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            writeBytes(fileName, "image/png", bos.toByteArray());
        } finally {
            bmp.recycle();
        }
    }

    static void layoutFixedWidth(View v, int wPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        v.layout(0, 0, v.getMeasuredWidth(), v.getMeasuredHeight());
    }

    static void layoutFixedSize(View v, int wPx, int hPx) {
        v.measure(View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY));
        v.layout(0, 0, wPx, hPx);
    }

    static Map<String, Object> box(View v, View parent, float d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cls", v.getClass().getSimpleName());
        m.put("visible", v.getVisibility() == View.VISIBLE && v.getWidth() > 0 && v.getHeight() > 0);
        m.put("w", round2(v.getWidth() / d));
        m.put("h", round2(v.getHeight() / d));
        m.put("x", round2(v.getLeft() / d));
        m.put("y", round2(v.getTop() / d));
        if (Math.abs(v.getRotation()) > 0.01f) m.put("rotation", round2(v.getRotation()));
        if (parent != null) {
            float cy = v.getTop() + v.getHeight() * 0.5f;
            float pcy = parent.getHeight() * 0.5f;
            m.put("cyDeltaFromParent", round2((cy - pcy) / d));
        }
        m.put("pad", List.of(
            round2(v.getPaddingTop() / d), round2(v.getPaddingRight() / d),
            round2(v.getPaddingBottom() / d), round2(v.getPaddingLeft() / d)));
        if (v instanceof TextView tv) {
            m.put("textSizeDp", round2(tv.getTextSize() / d));
            m.put("color", String.format("#%06x", tv.getCurrentTextColor() & 0xFFFFFF));
            CharSequence cs = tv.getText();
            if (cs != null && cs.length() > 0) {
                String t = cs.toString().replaceAll("\\s+", " ").trim();
                m.put("text", t.length() > 80 ? t.substring(0, 80) : t);
            }
            if (tv instanceof EditText et && et.getHint() != null) {
                m.put("hint", et.getHint().toString());
            }
        }
        if (v instanceof ImageView) {
            m.put("iconW", round2((v.getWidth() - v.getPaddingLeft() - v.getPaddingRight()) / d));
            m.put("iconH", round2((v.getHeight() - v.getPaddingTop() - v.getPaddingBottom()) / d));
        }
        return m;
    }

    static View findBySimpleName(View root, String name) {
        if (root == null) return null;
        if (name.equals(root.getClass().getSimpleName())) return root;
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View hit = findBySimpleName(vg.getChildAt(i), name);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static TextView findTextViewByText(View root, String exactText) {
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        if (root instanceof TextView tv && tv.getText() != null
            && exactText.equals(tv.getText().toString().trim())) {
            return tv;
        }
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                TextView hit = findTextViewByText(vg.getChildAt(i), exactText);
                if (hit != null) return hit;
            }
        }
        return null;
    }

    static View findRowParent(View leaf, View stopAt) {
        View cur = leaf;
        while (cur != null && cur != stopAt) {
            if (cur.isClickable() || cur.getParent() instanceof androidx.recyclerview.widget.RecyclerView) {
                return cur;
            }
            cur = cur.getParent() instanceof View pv ? pv : null;
        }
        return leaf;
    }

    static void collectVisibleTexts(View v, List<String> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v instanceof TextView tv && tv.getText() != null) {
            String s = tv.getText().toString().trim();
            if (!s.isEmpty()) out.add(s);
        }
        if (v instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) collectVisibleTexts(vg.getChildAt(i), out);
        }
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
