package app.danielthemaniel.patches.googlemaps.extension;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The current Pokémon GO auto-catcher (Go Plus / Go Plus + / companion) sessions: catches, spins and
 * runaways, and whether the auto-catcher is connected. There is one session per installed copy of the
 * game, so the Google Play and Samsung Galaxy Store versions can run side by side. {@link GoPlusListener}
 * feeds them from each game's notification; {@link GoPlusOverlay} draws them. Kept in preferences so a
 * Maps restart keeps the counts.
 */
@SuppressWarnings("unused")
public final class GoPlusStats {
    private GoPlusStats() {}

    /** A reconnect within this long continues the session instead of starting a new one. */
    private static final long CONTINUE_MS = 5 * 60_000L;
    /** A disconnected session's box hides after this long. */
    static final long LINGER_MS = 15 * 60_000L;

    /** Rows of the box: catches, spins, runaways. */
    static final int CATCHES = 0, SPINS = 1, RUNAWAYS = 2;
    /** How long a row blinks after a problem message. */
    static final long WARN_MS = 4000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Runnable> watchers = new CopyOnWriteArrayList<>();

    /** Google Play build. Keeps the original preference file so existing counts carry over. */
    static final Session GOOGLE = new Session("com.nianticlabs.pokemongo", "google", "Google", "G", "dtm_goplus", "");
    /** Samsung Galaxy Store build. */
    static final Session SAMSUNG = new Session("com.nianticlabs.pokemongo.ares", "samsung", "Samsung", "S", "dtm_goplus_samsung", "_samsung");
    /** Display order: the first box sits lowest on the phone and leftmost on the car screen. */
    static final Session[] ALL = {GOOGLE, SAMSUNG};

    /** The session for a game package, or null if it is not one of ours. */
    static Session of(String pkg) {
        for (Session s : ALL) if (s.pkg.equals(pkg)) return s;
        return null;
    }

    static void watch(Runnable watcher) {
        if (!watchers.contains(watcher)) watchers.add(watcher);
    }

    static void unwatch(Runnable watcher) {
        watchers.remove(watcher);
    }

    private static void notifyWatchers() {
        for (Runnable w : watchers) main.post(w);
    }

    static final class Session {
        final String pkg, tag, label, letter, prefsName, posKey;

        private boolean loaded;
        boolean connected;
        long caught, spins, fled;
        /** When the session started (0 = never) and when it last disconnected (0 = still connected). */
        long startedAt, endedAt;
        /** The user hid the box for this session (tap while disconnected, or the menu). */
        boolean dismissed;
        /** Per row: when its current warning started (0 = none). Not saved: only live warnings blink. */
        final long[] warnedAt = new long[3];

        Session(String pkg, String tag, String label, String letter, String prefsName, String posKey) {
            this.pkg = pkg;
            this.tag = tag;
            this.label = label;
            this.letter = letter;
            this.prefsName = prefsName;
            this.posKey = posKey;
        }

        private SharedPreferences prefs() {
            Context c = CustomNavatar.context();
            return c == null ? null : c.getSharedPreferences(prefsName, Context.MODE_PRIVATE);
        }

        synchronized void load() {
            if (loaded) return;
            SharedPreferences p = prefs();
            if (p == null) return;
            loaded = true;
            connected = p.getBoolean("connected", false);
            caught = p.getLong("caught", 0);
            spins = p.getLong("spins", 0);
            fled = p.getLong("fled", 0);
            startedAt = p.getLong("startedAt", 0);
            endedAt = p.getLong("endedAt", 0);
            dismissed = p.getBoolean("dismissed", false);
        }

        private void save() {
            SharedPreferences p = prefs();
            if (p != null) p.edit()
                .putBoolean("connected", connected).putLong("caught", caught).putLong("spins", spins)
                .putLong("fled", fled).putLong("startedAt", startedAt).putLong("endedAt", endedAt)
                .putBoolean("dismissed", dismissed).apply();
            notifyWatchers();
        }

        /** Whether there is a session worth showing right now. */
        synchronized boolean visible() {
            load();
            if (startedAt == 0 || dismissed) return false;
            return connected || System.currentTimeMillis() - endedAt < LINGER_MS;
        }

        synchronized void connect() {
            load();
            if (connected) return;
            long now = System.currentTimeMillis();
            if (startedAt == 0 || endedAt == 0 || now - endedAt > CONTINUE_MS) {
                caught = spins = fled = 0;
                startedAt = now;
            }
            connected = true;
            endedAt = 0;
            dismissed = false;
            save();
        }

        synchronized void disconnect() {
            load();
            if (!connected) return;
            connected = false;
            endedAt = System.currentTimeMillis();
            save();
        }

        synchronized void dismiss() {
            load();
            dismissed = true;
            save();
        }

        /** A problem that stops a row's counting (bag full, out of balls, …): that row blinks. */
        void warn(int row) {
            warnedAt[row] = android.os.SystemClock.uptimeMillis();
            notifyWatchers();
        }

        /** Whether row is still blinking. */
        boolean warning(int row) {
            long at = warnedAt[row];
            return at != 0 && android.os.SystemClock.uptimeMillis() - at < WARN_MS;
        }

        synchronized void caught() { load(); caught++; warnedAt[CATCHES] = 0; save(); }
        synchronized void fled() { load(); fled++; save(); }
        synchronized void spun() { load(); spins++; warnedAt[SPINS] = 0; save(); }
    }
}
