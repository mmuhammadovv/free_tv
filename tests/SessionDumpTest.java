package io.freemytv;

/** Runs SessionDump on dumps like a Z6 box's (Android 10, low RAM) `dumpsys media_session`. */
public class SessionDumpTest {
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static final String Z6 = String.join("\n",
            "    package=com.android.server.telecom",
            "    state=null",
            "    metadata: null",
            "      package=ru.kinopoisk.tv",
            "      state=PlaybackState {state=3, position=216605, buffered position=0, speed=1.0, updated=30392570, actions=283643, custom actions=[Action:mName='Не нравится Не выбрано, mIcon=2131231982], active item id=0, error=null}",
            "      metadata: size=18, description=Меня не будет, ANIKV, SALUKI, null",
            "      package=com.google.android.youtube.tv",
            "      state=PlaybackState {state=0, position=-1, buffered position=0, speed=0.0, updated=29914339, actions=0, custom actions=[], active item id=-1, error=null}",
            "      metadata: size=0, description=null, null, null");

    public static void main(String[] args) {
        SessionDump.Track t = SessionDump.parse(Z6, "io.freemytv");
        check(t != null, "the playing song is found");
        check(t.pkg.equals("ru.kinopoisk.tv"), "its app");
        check(t.title.equals("Меня не будет"), "its title");
        check(t.artist.equals("ANIKV, SALUKI"), "both artists, with their comma");
        check(t.playing, "it plays");

        SessionDump.Track paused = SessionDump.parse(Z6.replace("{state=3,", "{state=2,"), "io.freemytv");
        check(paused != null && !paused.playing && paused.title.equals("Меня не будет"), "a paused song is the last one");

        check(SessionDump.parse(Z6.replace("{state=3,", "{state=1,"), "io.freemytv") == null, "a stopped one is nothing");
        check(SessionDump.parse(Z6, "ru.kinopoisk.tv") == null, "our own session is skipped");
        check(SessionDump.parse("", "io.freemytv") == null, "an empty dump");
        check(SessionDump.parse(null, "io.freemytv") == null, "no dump");

        String film = "package=ru.kinopoisk.tv\nstate=PlaybackState {state=3, position=1}\nmetadata: size=4, description=Брат, null, null";
        check(SessionDump.parse(film, "io.freemytv") == null, "a film without an artist isn't music");

        String two = "package=a.b\nstate=PlaybackState {state=2, x}\nmetadata: size=3, description=Old, Singer, null\n"
                + "package=c.d\nstate=PlaybackState {state=6, x}\nmetadata: size=3, description=New, Band, Live at Home";
        SessionDump.Track playing = SessionDump.parse(two, "io.freemytv");
        check(playing != null && playing.playing && playing.title.equals("New") && playing.artist.equals("Band"),
                "one that plays wins over an earlier paused one; the description isn't the artist");

        check(SessionDump.describe("A, B") == null, "too few parts");
        System.out.println("SessionDumpTest: " + checks + " checks passed.");
    }
}
