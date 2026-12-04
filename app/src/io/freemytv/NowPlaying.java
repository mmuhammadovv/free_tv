package io.freemytv;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.text.TextUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What any app is playing (title, artist or channel, the app), from the media session each app publishes for the remote's
 * play/pause and the Assistant: one way for music, videos, radio and live streams alike. Reading the sessions needs this
 * notification listener allowed (HomeMode does it while Home Settings' Now Playing widget is on); it never reads a
 * notification and asks the system to unbind it at once, so no process stays up for it.
 */
public class NowPlaying extends NotificationListenerService {

    @Override public void onListenerConnected() {
        requestUnbind();
    }

    private static final float[] STILL = {0.55f, 1, 0.75f}, PERIOD_MS = {170, 230, 200};

    /** The bars' width for text of this cap height (drawBars). */
    static float barsWidth(float cap) {
        return cap * 1.12f;
    }

    /** Three level bars before the title, standing on its baseline, `cap` tall: still, or bouncing like a level meter. */
    static void drawBars(Canvas c, float x, float base, float cap, Paint p, boolean moving, RectF r) {
        long t = SystemClock.uptimeMillis();
        for (int i = 0; i < 3; i++) {
            float level = moving ? 0.3f + 0.7f * Math.abs((float) Math.sin(t / PERIOD_MS[i] + i * 1.3f)) : STILL[i];
            float bx = x + i * cap * 0.42f;
            r.set(bx, base - cap * level, bx + cap * 0.28f, base);
            c.drawRoundRect(r, cap * 0.14f, cap * 0.14f, p);
        }
    }

    static ComponentName component(Context c) {
        return new ComponentName(c, NowPlaying.class);
    }

    /** Whether Android lets us read the sessions: our listener is allowed. */
    static boolean allowed(Context c) {
        try {
            c.getSystemService(MediaSessionManager.class).getActiveSessions(component(c));
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    private static boolean asked;

    /**
     * The last music any app played (a session whose metadata names an artist: films and channels don't), kept in
     * last-music.txt as "title\nline\nartist\npackage" so the line still shows it once the player stopped or closed its
     * session, and OK on it can go back to that app.
     */
    private static final String LAST_FILE = "last-music.txt", LAST_ART = "last-music.png";
    private static final int COVER = 128;
    /** The TV's ADB, for TVs that don't let apps see the players (Watch.pollDump): one question at a time. */
    private static final ExecutorService ADB = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "now-playing-adb");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService DISK = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "last-music");
        t.setDaemon(true);
        return t;
    });

    /** A screen's watch: start() when it shows, stop() when it's hidden. text is null while nothing plays. */
    static final class Watch implements MediaSessionManager.OnActiveSessionsChangedListener {
        private final Context context;
        private final Runnable changed;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final List<MediaController> controllers = new ArrayList<>();
        private final Map<String, String> labels = new HashMap<>();   // some players report every second
        private final MediaController.Callback callback = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState state) { update(); }
            @Override public void onMetadataChanged(MediaMetadata metadata) { update(); }
            @Override public void onSessionDestroyed() { update(); }
        };
        private boolean on;
        volatile String text;
        /** The title alone (the app's package when it gives none): the line's other parts can change every second. */
        volatile String title;
        /** True while an app plays it; false when the line shows the last music played (text then holds that). */
        volatile boolean live;
        /** The artist alone (null when the app names none) and the cover, at most COVER px (null without one). */
        volatile String artist;
        volatile Bitmap art;
        /** The app of what the line shows (playing, or the last music): OK on the line goes back to it. */
        volatile String pkg;
        private volatile String lastText, lastTitle, lastArtist, lastPkg;
        private volatile Bitmap lastArt;
        private String saved;   // what last-music.txt holds, so the same track isn't written again
        private boolean savedArt;
        private Bitmap artSource, artScaled;   // the last cover made small, so the same one isn't scaled again
        /** Not allowed to see the players, but the TV's ADB answers: `dumpsys media_session`, every 10 s on screen. */
        private boolean dumping;
        private SessionDump.Track dumped;
        private Bitmap dumpedArt;   // its cover, from CoverArt
        private int dumpRound;
        private boolean dumpFailedLogged;
        private final Runnable poll = this::pollDump;

        Watch(Context c, Runnable changed) {
            context = c;
            this.changed = changed;
        }

        void start() {
            if (on || dumping || !Prefs.nowPlaying()) return;   // off in Home Settings: nothing watched at all
            MediaSessionManager m = context.getSystemService(MediaSessionManager.class);
            try {
                m.addOnActiveSessionsChangedListener(this, component(context), handler);
                on = true;
                loadLast();
                onActiveSessionsChanged(m.getActiveSessions(component(context)));
            } catch (SecurityException e) {
                // On, but not allowed (it was on when Original or the watchdog took it back): asked once, as Free My TV
                // mode's switch itself never allows it. A TV that refused it shows the row unavailable instead.
                if (!asked && Capabilities.adb(context) && !Capabilities.refused(context, Capabilities.LISTENER)) {
                    asked = true;
                    HomeMode.nowPlayingAccess(context);
                }
                // Meanwhile, or for good where Android refuses it (low-RAM TVs), the TV's ADB tells what plays.
                if (Capabilities.adb(context)) {
                    dumping = true;
                    loadLast();
                    pollDump();
                }
            }
        }

        /** Reads `dumpsys media_session` off the UI thread; again in 10 s while the screen shows (a minute after a failure). */
        private void pollDump() {
            if (!dumping) return;
            final int round = dumpRound;
            final String own = context.getPackageName();
            ADB.execute(() -> {
                SessionDump.Track t = null;
                boolean ok;
                try (Adb adb = Adb.connect(context, 3_000, null)) {
                    t = SessionDump.parse(adb.shell("dumpsys media_session"), own);
                    ok = true;
                } catch (java.io.IOException | RuntimeException e) {
                    ok = false;
                }
                // The dump has no cover: Apple's catalogue, by title and artist (kept, so asked once per song).
                final Bitmap cover = t == null ? null : CoverArt.find(context, t.title, t.artist);
                final SessionDump.Track found = t;
                final boolean worked = ok;
                handler.post(() -> {
                    if (!dumping || round != dumpRound) return;   // stopped, or started again since
                    if (!worked && !dumpFailedLogged) {
                        dumpFailedLogged = true;
                        AppLog.w("now playing: ADB didn't answer");   // never the titles
                    }
                    if (worked) {
                        dumped = found;
                        dumpedArt = cover;
                    }
                    update();
                    handler.postDelayed(poll, worked ? 10_000 : 60_000);
                });
            });
        }

        /**
         * OK on the line while it shows music that isn't playing: plays it again where the app still holds it (its
         * session, paused), and the home screen stays. Else `open` runs (the app opens, on its last screen).
         */
        void resume(Runnable open) {
            final String target = pkg;
            if (target == null) return;
            for (MediaController mc : controllers) {
                if (!mc.getPackageName().equals(target)) continue;
                PlaybackState st = mc.getPlaybackState();
                int state = st == null ? PlaybackState.STATE_NONE : st.getState();
                if (state == PlaybackState.STATE_PAUSED || state == PlaybackState.STATE_STOPPED) {
                    mc.getTransportControls().play();
                    return;
                }
            }
            if (!dumping) {
                open.run();
                return;
            }
            // Through the TV's ADB: Play goes to the session that last played, so only when that's this app's.
            final String own = context.getPackageName();
            ADB.execute(() -> {
                boolean played = false;
                try (Adb adb = Adb.connect(context, 3_000, null)) {
                    SessionDump.Track before = SessionDump.parse(adb.shell("dumpsys media_session"), own);
                    if (before != null && !before.playing && target.equals(before.pkg)) {
                        adb.shell("cmd media_session dispatch play");
                        SystemClock.sleep(1500);
                        SessionDump.Track after = SessionDump.parse(adb.shell("dumpsys media_session"), own);
                        played = after != null && after.playing && target.equals(after.pkg);
                    }
                } catch (java.io.IOException | RuntimeException e) {
                    played = false;
                }
                final boolean ok = played;
                handler.post(() -> {
                    if (!ok) {
                        open.run();
                    } else if (dumping) {   // the line shows it playing at once
                        handler.removeCallbacks(poll);
                        pollDump();
                    }
                });
            });
        }

        void stop() {
            if (dumping) {
                dumping = false;
                dumpRound++;
                handler.removeCallbacks(poll);
            }
            if (!on) return;
            on = false;
            context.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(this);
            onActiveSessionsChanged(null);
        }

        @Override public void onActiveSessionsChanged(List<MediaController> sessions) {
            for (MediaController mc : controllers) mc.unregisterCallback(callback);
            controllers.clear();
            if (sessions != null && on) {
                for (MediaController mc : sessions) {
                    mc.registerCallback(callback, handler);
                    controllers.add(mc);
                }
            }
            update();
        }

        private void update() {
            String now = null, nowTitle = null, nowArtist = null, nowPkg = null;
            Bitmap nowArt = null;
            boolean remembered = false;
            for (MediaController mc : controllers) {   // most recent first
                PlaybackState s = mc.getPlaybackState();
                int state = s == null ? PlaybackState.STATE_NONE : s.getState();
                // A paused or stopped player still names its track: the most recent one that's music is remembered.
                if (!remembered && state != PlaybackState.STATE_NONE && state != PlaybackState.STATE_ERROR) {
                    remembered = remember(mc);
                }
                // A stream that buffers is still playing: the line doesn't blink back to the prices.
                if (state == PlaybackState.STATE_PLAYING || state == PlaybackState.STATE_BUFFERING
                        || state == PlaybackState.STATE_CONNECTING) {
                    now = describe(mc);
                    MediaMetadata m = mc.getMetadata();
                    CharSequence t = m == null ? null : m.getDescription().getTitle();
                    nowTitle = now == null ? null : TextUtils.isEmpty(t) ? mc.getPackageName() : t.toString().trim();
                    nowArtist = artistOf(m);
                    nowArt = cover(m);
                    nowPkg = mc.getPackageName();
                    break;
                }
            }
            SessionDump.Track d = dumping && now == null ? dumped : null;
            if (d != null) {   // from the dump: no cover
                String line = d.title + " · " + d.artist;
                String app = label(d.pkg);
                if (!app.isEmpty()) line += " · " + app;
                if (!remembered) keep(d.title, line, d.artist, dumpedArt, d.pkg);
                if (d.playing) {
                    now = line;
                    nowTitle = d.title;
                    nowArtist = d.artist;
                    nowArt = dumpedArt;
                    nowPkg = d.pkg;
                }
            }
            boolean isLive = now != null;
            if (!isLive && (on || dumping)) {   // nothing plays: the last music, if any was ever seen
                now = lastText;
                nowTitle = lastTitle;
                nowArtist = lastArtist;
                nowArt = lastArt;
                nowPkg = lastPkg;
            }
            if (Objects.equals(now, text) && isLive == live && nowArt == art) return;
            title = nowTitle;
            artist = nowArtist;
            pkg = nowPkg;
            art = nowArt;
            text = now;
            live = isLive;
            changed.run();
        }

        /** Keeps mc's track as the last music when its metadata names an artist; true when it did. */
        private boolean remember(MediaController mc) {
            MediaMetadata m = mc.getMetadata();
            if (m == null) return false;
            String artist = artistOf(m);
            CharSequence t = m.getDescription().getTitle();
            if (TextUtils.isEmpty(artist) || TextUtils.isEmpty(t)) return false;
            String line = describe(mc);
            if (line == null) return false;
            keep(t.toString().trim(), line, artist, cover(m), mc.getPackageName());
            return true;
        }

        /** Keeps a track as the last music, in memory and in last-music.txt (its cover beside it, when there's one). */
        private void keep(String title, String line, String artist, Bitmap cover, String app) {
            lastText = line;
            lastTitle = title;
            lastArtist = artist;
            lastPkg = app;
            final String body = lastTitle + "\n" + line + "\n" + artist + "\n" + (app == null ? "" : app);
            if (cover != null || !body.equals(saved)) lastArt = cover;
            if (!body.equals(saved) || (cover != null && !savedArt)) {   // the cover often comes a moment after the title
                saved = body;
                savedArt = cover != null;
                final File f = new File(context.getFilesDir(), LAST_FILE);
                final File png = new File(context.getFilesDir(), LAST_ART);
                final Bitmap keep = cover;
                DISK.execute(() -> {
                    if (keep == null) {
                        png.delete();
                    } else {
                        File tmpArt = new File(png.getPath() + ".tmp");
                        try (FileOutputStream out = new FileOutputStream(tmpArt)) {
                            keep.compress(Bitmap.CompressFormat.PNG, 100, out);
                        } catch (Exception e) {
                            tmpArt.delete();
                        }
                        if (tmpArt.exists() && !tmpArt.renameTo(png)) tmpArt.delete();
                    }
                    File tmp = new File(f.getPath() + ".tmp");
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        out.write(body.getBytes(StandardCharsets.UTF_8));
                    } catch (Exception e) {
                        return;
                    }
                    if (!tmp.renameTo(f)) tmp.delete();
                });
            }
        }

        /** Reads last-music.txt off the UI thread, then shows it if nothing plays meanwhile. */
        private void loadLast() {
            if (lastText != null) return;
            final File f = new File(context.getFilesDir(), LAST_FILE);
            DISK.execute(() -> {
                String body;
                try {
                    body = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return;   // nothing played music yet
                }
                String[] lines = body.split("\n");
                if (lines.length < 2 || lines[0].isEmpty() || lines[1].isEmpty()) return;
                final String t = lines[0], line = lines[1], who = lines.length > 2 ? lines[2] : null;
                final String app = lines.length > 3 && !lines[3].isEmpty() ? lines[3] : null;   // older files: none
                final Bitmap cover = BitmapFactory.decodeFile(new File(context.getFilesDir(), LAST_ART).getPath());
                handler.post(() -> {
                    if (lastText != null) return;   // a player named one first
                    saved = body;
                    lastTitle = t;
                    lastText = line;
                    lastArtist = who;
                    lastArt = cover;
                    lastPkg = app;
                    update();
                });
            });
        }

        private static String artistOf(MediaMetadata m) {
            if (m == null) return null;
            String a = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(a)) a = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            return TextUtils.isEmpty(a) ? null : a.trim();
        }

        /** The track's cover, made small (COVER px on its long side): the line shows it as a 52 px circle. */
        private Bitmap cover(MediaMetadata m) {
            if (m == null) return null;
            Bitmap b = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (b == null) b = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (b == null && m.getDescription() != null) b = m.getDescription().getIconBitmap();
            if (b == null || b.getWidth() <= 0 || b.getHeight() <= 0) return null;
            if (b == artSource) return artScaled;
            float s = Math.min(1f, COVER / (float) Math.max(b.getWidth(), b.getHeight()));
            Bitmap small;
            try {
                small = s >= 1f ? b.copy(Bitmap.Config.ARGB_8888, false)
                        : Bitmap.createScaledBitmap(b, Math.max(1, Math.round(b.getWidth() * s)), Math.max(1, Math.round(b.getHeight() * s)), true);
            } catch (RuntimeException | OutOfMemoryError e) {
                return null;
            }
            artSource = b;
            artScaled = small;
            return small;
        }

        /** "Title · Artist · App": the parts the app gives, then its name; null when there's none of them. */
        private String describe(MediaController mc) {
            List<String> parts = new ArrayList<>();
            MediaMetadata m = mc.getMetadata();
            MediaDescription d = m == null ? null : m.getDescription();
            if (d != null && !TextUtils.isEmpty(d.getTitle())) parts.add(d.getTitle().toString().trim());
            if (d != null && !TextUtils.isEmpty(d.getSubtitle())) parts.add(d.getSubtitle().toString().trim());
            String app = label(mc.getPackageName());
            if (!app.isEmpty() && !parts.contains(app)) parts.add(app);
            return parts.isEmpty() ? null : TextUtils.join(" · ", parts);
        }

        /** The app's name, or "" (an app without a launcher icon is hidden from us on Android 11+). */
        private String label(String pkg) {
            String app = labels.get(pkg);
            if (app == null) {
                try {
                    PackageManager pm = context.getPackageManager();
                    app = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (PackageManager.NameNotFoundException e) {
                    app = "";
                }
                labels.put(pkg, app);
            }
            return app;
        }
    }
}
