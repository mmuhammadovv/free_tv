package io.freemytv;

/**
 * What's playing, read from `dumpsys media_session` through the TV's own ADB: for TVs whose Android never lets an app
 * see the players (a notification listener isn't allowed on low-RAM devices, ro.config.low_ram). The dump names each
 * session's package, its PlaybackState and its MediaDescription ("title, subtitle, description"), but no cover.
 * Plain Java (no Android classes), so tests/SessionDumpTest.java runs it on a computer.
 */
final class SessionDump {
    private SessionDump() {}

    static final class Track {
        final String pkg, title, artist;
        final boolean playing;

        Track(String pkg, String title, String artist, boolean playing) {
            this.pkg = pkg;
            this.title = title;
            this.artist = artist;
            this.playing = playing;
        }
    }

    // PlaybackState's numbers.
    private static final int PAUSED = 2, PLAYING = 3, BUFFERING = 6, CONNECTING = 8;

    /**
     * The music playing (the first session that plays, in the dump's order, which puts the most recent first), else the
     * first paused one, else null. Music is a session whose description names a title and an artist (films and
     * channels mostly don't); `own` (our package) is skipped.
     */
    static Track parse(String dump, String own) {
        if (dump == null) return null;
        String pkg = null;
        int state = 0;
        Track paused = null;
        for (String raw : dump.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("package=")) {
                pkg = line.substring(8).trim();
                state = 0;
            } else if (line.startsWith("state=")) {
                state = stateOf(line);
            } else if (line.startsWith("metadata:")) {
                int at = line.indexOf("description=");
                if (pkg == null || pkg.equals(own) || at < 0) continue;
                String[] ta = describe(line.substring(at + 12));
                if (ta == null) continue;
                if (state == PLAYING || state == BUFFERING || state == CONNECTING) return new Track(pkg, ta[0], ta[1], true);
                if (state == PAUSED && paused == null) paused = new Track(pkg, ta[0], ta[1], false);
            }
        }
        return paused;
    }

    /** "PlaybackState {state=3, ..." → 3; "state=null" or anything else → 0. */
    private static int stateOf(String line) {
        int at = line.indexOf("{state=");
        if (at < 0) return 0;
        int from = at + 7, to = from;
        while (to < line.length() && Character.isDigit(line.charAt(to))) to++;
        try {
            return Integer.parseInt(line.substring(from, to));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * MediaDescription.toString() is "title, subtitle, description" (each "null" when missing): the title is the first
     * part, the artist the middle ones (an artist list has commas of its own: "ANIKV, SALUKI"), the description the
     * last. {title, artist}, or null without both.
     */
    static String[] describe(String d) {
        String[] parts = d.split(", ", -1);
        if (parts.length < 3) return null;
        String title = clean(parts[0]);
        StringBuilder artist = new StringBuilder();
        for (int i = 1; i < parts.length - 1; i++) {
            String p = clean(parts[i]);
            if (p == null) continue;
            if (artist.length() > 0) artist.append(", ");
            artist.append(p);
        }
        if (title == null || artist.length() == 0) return null;
        return new String[] {title, artist.toString()};
    }

    private static String clean(String s) {
        s = s.trim();
        return s.isEmpty() || s.equals("null") ? null : s;
    }
}
