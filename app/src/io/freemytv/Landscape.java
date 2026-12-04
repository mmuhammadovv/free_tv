package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The home screen's landscapes (Home Settings > Landscape): a sky gradient, a sun or moon, and soft layered hills,
 * mountains, water and their few details, from app/assets/landscapes.json (made with the design canvas). Each one is
 * drawn once into a bitmap, off the UI thread (render), and the home screen only draws that bitmap.
 * The shapes are in a 1920×1080 screen; paths hold only M, L, C and Z.
 */
final class Landscape {
    private Landscape() {}

    static final int COUNT = 30;
    /** Misty hills: the misty forest's colors, which the person liked first. */
    static final int DEFAULT = 14;

    static final class Theme {
        int[] sky = new int[3];
        float orbX, orbY, orbSize;
        int orbColor;
        boolean light;
        final List<Path> paths = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
    }

    private static List<Theme> themes;

    /** All of them, read once (about 400 KB of JSON; a few tens of ms). Not on the UI thread the first time. */
    static synchronized List<Theme> all(Context c) {
        if (themes != null) return themes;
        List<Theme> list = new ArrayList<>();
        try (InputStream in = c.getAssets().open("landscapes.json")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
            JSONArray a = new JSONArray(new String(b.toByteArray(), StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Theme t = new Theme();
                JSONArray sky = o.getJSONArray("sky");
                for (int j = 0; j < 3; j++) t.sky[j] = Color.parseColor(sky.getString(j));
                JSONArray orb = o.getJSONArray("orb");
                t.orbX = (float) orb.getDouble(0);
                t.orbY = (float) orb.getDouble(1);
                t.orbSize = (float) orb.getDouble(2);
                t.orbColor = color("rgba(" + orb.getString(3) + ",1)");
                t.light = o.getBoolean("light");
                JSONArray parts = o.getJSONArray("parts");
                for (int j = 0; j < parts.length(); j++) {
                    JSONArray p = parts.getJSONArray(j);
                    t.paths.add(path(p.getString(0)));
                    t.colors.add(color(p.getString(1)));
                }
                list.add(t);
            }
        } catch (Exception e) {
            AppLog.w("landscapes: " + e.getClass().getSimpleName());
        }
        themes = list;
        return list;
    }

    /** Which ones are light (dark text on them) and which dark, in the asset's order: known without reading it. */
    private static final String LIGHT = "LDLLLLDLDLLLLLLLLLLLLLLDLLDDDL";

    static boolean light(int index) {
        return index >= 0 && index < LIGHT.length() && LIGHT.charAt(index) == 'L';
    }

    /** The landscape at `index`, `width`×`height` (16:9). Off the UI thread: a few hundred paths. Null if unknown. */
    static Bitmap render(Context c, int index, int width, int height) {
        List<Theme> list = all(c);
        if (index < 0 || index >= list.size() || width <= 0 || height <= 0) return null;
        Theme t = list.get(index);
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return null;
        }
        Canvas cv = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, height, t.sky, new float[] {0, 0.38f, 0.62f}, Shader.TileMode.CLAMP));
        cv.drawRect(0, 0, width, height, p);
        float sx = width / 1920f, sy = height / 1080f;
        if (t.orbSize > 0) {
            int o = t.orbColor & 0xFFFFFF;
            p.setShader(new RadialGradient(t.orbX * sx, t.orbY * sy, t.orbSize / 2 * sx,
                    new int[] {0xFF000000 | o, 0x80000000 | o, o}, new float[] {0, 0.4f, 0.7f}, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, width, height, p);
        }
        p.setShader(null);
        cv.save();
        cv.scale(sx, sy);
        cv.translate(0, 460);   // the shapes' y is the canvas's SVG y (viewBox 0 -460 1920 1080)
        for (int i = 0; i < t.paths.size(); i++) {
            p.setColor(t.colors.get(i));
            cv.drawPath(t.paths.get(i), p);
        }
        cv.restore();
        // A soft shade under the app banners.
        float shade = 300 * sy;
        p.setShader(new LinearGradient(0, height - shade, 0, height, 0x000A080C, 0x660A080C, Shader.TileMode.CLAMP));
        cv.drawRect(0, height - shade, width, height, p);
        return bmp;
    }

    /**
     * The landscape as render draws it, kept as a PNG in the cache folder: the home screen starts in a moment, where
     * drawing takes a second or more on a slow TV. Only the one in use is kept. Off the UI thread.
     */
    static Bitmap cached(Context c, int index, int width, int height) {
        java.io.File dir = c.getCacheDir();
        String name = "landscape-" + VERSION + "-" + index + "-" + width + "x" + height + ".png";
        java.io.File file = new java.io.File(dir, name);
        if (file.isFile()) {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = android.graphics.BitmapFactory.decodeFile(file.getPath(), o);
            if (b != null && b.getWidth() == width && b.getHeight() == height) return b;
            if (b != null) b.recycle();
        }
        Bitmap b = render(c, index, width, height);
        if (b == null) return null;
        java.io.File[] old = dir.listFiles((d, n) -> n.startsWith("landscape-") && n.endsWith(".png"));
        if (old != null) for (java.io.File f : old) if (!f.delete()) AppLog.w("landscape: old cache stays");
        java.io.File part = new java.io.File(dir, name + ".part");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(part)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (java.io.IOException e) {
            AppLog.w("landscape: " + e.getClass().getSimpleName());
        }
        if (!part.renameTo(file) && !part.delete()) AppLog.w("landscape: cache not written");
        return b;
    }

    /** Raised when the asset or render changes, so an older cached picture isn't used. */
    private static final int VERSION = 1;

    /** "#RRGGBB" or "rgba(r,g,b,a)". */
    static int color(String s) {
        s = s.trim();
        if (s.startsWith("#")) return Color.parseColor(s);
        String[] v = s.substring(s.indexOf('(') + 1, s.indexOf(')')).split(",");
        int a = Math.round(255 * Float.parseFloat(v[3].trim()));
        return Color.argb(Math.max(0, Math.min(255, a)), Integer.parseInt(v[0].trim()), Integer.parseInt(v[1].trim()),
                Integer.parseInt(v[2].trim()));
    }

    /** An SVG path of M, L, C and Z with absolute coordinates. */
    static Path path(String d) {
        Path path = new Path();
        int n = d.length(), i = 0;
        char cmd = 'M';
        float[] v = new float[6];
        while (i < n) {
            char ch = d.charAt(i);
            if (ch == 'M' || ch == 'L' || ch == 'C' || ch == 'Z') {
                cmd = ch;
                i++;
                if (ch == 'Z') path.close();
                continue;
            }
            if (ch == ' ' || ch == ',') {
                i++;
                continue;
            }
            int need = cmd == 'C' ? 6 : 2;
            for (int k = 0; k < need; k++) {
                while (i < n && (d.charAt(i) == ' ' || d.charAt(i) == ',')) i++;
                int start = i;
                while (i < n && (Character.isDigit(d.charAt(i)) || d.charAt(i) == '-' || d.charAt(i) == '.')) i++;
                v[k] = start < i ? Float.parseFloat(d.substring(start, i)) : 0;
            }
            if (cmd == 'M') {
                path.moveTo(v[0], v[1]);
                cmd = 'L';   // numbers after M are lines (SVG)
            } else if (cmd == 'L') {
                path.lineTo(v[0], v[1]);
            } else if (cmd == 'C') {
                path.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5]);
            } else {
                i++;   // a number after Z: skip it
            }
        }
        return path;
    }
}
