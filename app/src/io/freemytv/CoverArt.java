package io.freemytv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A song's cover, looked up by its title and artist in Apple's public music catalogue (the iTunes Search API, no key),
 * for TVs whose players can't be seen (SessionDump: the dump names the song, never its cover). Only the title and the
 * artist are sent, only to itunes.apple.com; the picture comes through NetPicture. Covers are kept in the cache
 * folder (at most KEEP), and a song with none isn't asked about again for 6 hours. Off the UI thread. Never logs the
 * song.
 */
final class CoverArt {
    private CoverArt() {}

    private static final int SIZE = 128, KEEP = 40, MAX_JSON = 256 * 1024;
    private static final long MISS_MS = 6 * 3600_000L;
    private static final Map<String, Long> MISSES = new HashMap<>();

    static Bitmap find(Context c, String title, String artist) {
        if (title == null || artist == null) return null;
        String key = key(title + "\n" + artist);
        File dir = new File(c.getCacheDir(), "covers");
        File file = new File(dir, key + ".png");
        if (file.isFile()) {
            Bitmap b = BitmapFactory.decodeFile(file.getPath());
            if (b != null) {
                //noinspection ResultOfMethodCallIgnored
                file.setLastModified(System.currentTimeMillis());   // the most recent stay
                return b;
            }
        }
        long now = System.currentTimeMillis();
        synchronized (MISSES) {
            Long at = MISSES.get(key);
            if (at != null && now - at < MISS_MS && now >= at) return null;
        }
        Bitmap b = null;
        try {
            String art = artwork(title, artist);
            if (art != null) b = small(NetPicture.get(art));
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            AppLog.w("cover: " + e.getClass().getSimpleName());
        }
        if (b == null) {
            synchronized (MISSES) {
                MISSES.put(key, now);
            }
            return null;
        }
        save(dir, file, b);
        return b;
    }

    /** The best result's artwork address at 256 px: one by this artist if there is one, else the first. */
    private static String artwork(String title, String artist) throws IOException {
        String first = artist.split(",")[0].trim();
        String term = URLEncoder.encode(first + " " + title, "UTF-8");
        URL url = new URL("https://itunes.apple.com/search?media=music&entity=song&limit=5&term=" + term);
        HttpURLConnection con = (HttpURLConnection) url.openConnection();
        JSONArray results;
        try {
            con.setConnectTimeout(6000);
            con.setReadTimeout(6000);
            con.setInstanceFollowRedirects(false);
            con.setUseCaches(false);
            con.setRequestProperty("User-Agent", "FreeMyTV");
            if (con.getResponseCode() != 200) throw new IOException("answer " + con.getResponseCode());
            try (InputStream in = con.getInputStream()) {
                byte[] json = NetPicture.readAll(in, MAX_JSON, System.currentTimeMillis() + 10_000);
                results = new JSONObject(new String(json, StandardCharsets.UTF_8)).getJSONArray("results");
            } catch (org.json.JSONException e) {
                throw new IOException("not the catalogue's answer");   // its text isn't logged
            }
        } finally {
            con.disconnect();
        }
        String want = first.toLowerCase(Locale.ROOT), pick = null;
        for (int i = 0; i < results.length(); i++) {
            JSONObject o = results.optJSONObject(i);
            if (o == null) continue;
            String art = o.optString("artworkUrl100", "");
            if (!art.startsWith("https://")) continue;
            art = art.replace("100x100bb", "256x256bb");
            if (pick == null) pick = art;
            if (o.optString("artistName", "").toLowerCase(Locale.ROOT).contains(want)) return art;
        }
        return pick;
    }

    private static Bitmap small(byte[] bytes) {
        Bitmap b = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (b == null) return null;
        float s = Math.min(1f, SIZE / (float) Math.max(b.getWidth(), b.getHeight()));
        if (s >= 1f) return b;
        Bitmap out = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)),
                Math.max(1, Math.round(b.getHeight() * s)), true);
        if (out != b) b.recycle();
        return out;
    }

    private static void save(File dir, File file, Bitmap b) {
        if (!dir.isDirectory() && !dir.mkdirs()) return;
        File[] all = dir.listFiles();
        if (all != null && all.length >= KEEP) {   // the one used longest ago makes room
            File oldest = null;
            for (File f : all) if (oldest == null || f.lastModified() < oldest.lastModified()) oldest = f;
            if (oldest != null && !oldest.delete()) AppLog.w("cover: cache full");
        }
        File part = new File(file.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            return;
        }
        if (!part.renameTo(file) && !part.delete()) AppLog.w("cover: not kept");
    }

    private static String key(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) sb.append(String.format(Locale.ROOT, "%02x", d[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
