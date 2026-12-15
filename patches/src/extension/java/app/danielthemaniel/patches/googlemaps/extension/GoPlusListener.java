package app.danielthemaniel.patches.googlemaps.extension;

import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads Pokémon GO's auto-catcher notification, the way PoGo+LE does (Mygod/pogoplusle, Apache-2.0,
 * GameNotificationService): the game rewrites one notification, on the channel named after its package,
 * after every event. Its text is matched against the game's own strings, loaded by name from the game
 * in every language it ships, so any game or phone language works.
 *
 * Both the Google Play and the Samsung Galaxy Store builds are watched at the same time; each feeds its own
 * {@link GoPlusStats.Session}.
 */
@SuppressWarnings("unused")
public final class GoPlusListener extends NotificationListenerService {
    private static final String TAG = "GoPlus";
    static final String[] PACKAGES = {"com.nianticlabs.pokemongo", "com.nianticlabs.pokemongo.ares"};

    private static final class Strings {
        final Set<String> disconnecting = new HashSet<>(), captured = new HashSet<>(), escaped = new HashSet<>(),
            retrievedAnItem = new HashSet<>(), retrievedItems = new HashSet<>(),
            // Problems, by the row they stop: catches (box full, no balls) and spins (bag full, stop not spinnable).
            catchProblems = new HashSet<>(), spinProblems = new HashSet<>();
    }

    /** Per game package: its strings, and the key they were loaded for. */
    private final Map<String, Strings> strings = new HashMap<>();
    private final Map<String, String> stringsKeys = new HashMap<>();
    /** The buttons on each game's latest auto-catcher notification, for the overlay's menu. */
    static final Map<String, Notification.Action[]> actions = new ConcurrentHashMap<>();
    static volatile boolean bound;

    static boolean isGame(String pkg) {
        for (String p : PACKAGES) if (p.equals(pkg)) return true;
        return false;
    }

    private static boolean interested(StatusBarNotification sbn) {
        return sbn != null && isGame(sbn.getPackageName())
            && sbn.getPackageName().equals(sbn.getNotification().getChannelId());
    }

    @Override
    public void onListenerConnected() {
        bound = true;
        Log.i(TAG, "listening for Pokémon GO's auto-catcher notification");
        try {
            Set<String> present = new HashSet<>();
            StatusBarNotification[] active = getActiveNotifications();
            if (active != null) for (StatusBarNotification sbn : active) {
                if (interested(sbn)) {
                    present.add(sbn.getPackageName());
                    remember(sbn);
                }
            }
            for (GoPlusStats.Session s : GoPlusStats.ALL) {
                if (present.contains(s.pkg)) s.connect(); // already running when Maps started listening
                else s.disconnect();
            }
        } catch (Throwable t) {
            Log.w(TAG, "active notifications", t);
        }
    }

    @Override
    public void onListenerDisconnected() {
        bound = false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (!interested(sbn)) return;
        GoPlusStats.Session session = GoPlusStats.of(sbn.getPackageName());
        if (session == null) return;
        try {
            remember(sbn);
            CharSequence raw = sbn.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT);
            String text = raw == null ? "" : raw.toString();
            Log.i(TAG, session.label + " auto-catcher: \"" + text + "\"");
            if (text.isEmpty()) {
                session.connect();
                return;
            }
            Strings s = strings(sbn.getPackageName());
            if (s == null) return;
            if (s.disconnecting.contains(text)) {
                session.disconnect();
                return;
            }
            session.connect();
            // Before Android 12, the game reposts old events outside its foreground notification.
            if (Build.VERSION.SDK_INT < 31
                && (sbn.getNotification().flags & Notification.FLAG_FOREGROUND_SERVICE) == 0) return;
            if (s.captured.contains(text)) session.caught();
            else if (s.escaped.contains(text)) session.fled();
            else if (s.catchProblems.contains(text)) session.warn(GoPlusStats.CATCHES);
            else if (s.spinProblems.contains(text)) session.warn(GoPlusStats.SPINS);
            else if (s.retrievedAnItem.contains(text)) session.spun();
            else {
                for (String template : s.retrievedItems) {
                    int at = template.indexOf("%s");
                    if (at < 0) continue;
                    String head = template.substring(0, at), tail = template.substring(at + 2);
                    if (text.length() <= head.length() + tail.length() || !text.startsWith(head) || !text.endsWith(tail)) continue;
                    try {
                        long items = Long.parseLong(text.substring(head.length(), text.length() - tail.length()).trim());
                        if (items > 0) session.spun();
                        else session.warn(GoPlusStats.SPINS); // 0 items: the spin failed
                    } catch (NumberFormatException ignored) {
                    }
                    return;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "notification", t);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (!interested(sbn)) return;
        actions.remove(sbn.getPackageName());
        GoPlusStats.Session session = GoPlusStats.of(sbn.getPackageName());
        if (session != null) session.disconnect();
    }

    /** Keeps the notification's buttons (if the game gives it any) and logs their names once. */
    private static void remember(StatusBarNotification sbn) {
        Notification.Action[] a = sbn.getNotification().actions;
        String pkg = sbn.getPackageName();
        if (a == null || a.length == 0) {
            actions.remove(pkg);
            return;
        }
        if (actions.put(pkg, a) == null) {
            StringBuilder names = new StringBuilder();
            for (Notification.Action x : a) names.append('"').append(x.title).append("\" ");
            Log.i(TAG, pkg + " notification buttons: " + names);
        }
    }

    /** The game's strings, cached until the game updates. */
    private Strings strings(String pkg) {
        try {
            @SuppressWarnings("deprecation")
            PackageInfo info = getPackageManager().getPackageInfo(pkg, 0);
            String key = pkg + "/" + info.lastUpdateTime + "/" + getResources().getConfiguration().getLocales();
            Strings cached = strings.get(pkg);
            if (cached != null && key.equals(stringsKeys.get(pkg))) return cached;
            Strings s = load(createPackageContext(pkg, 0), pkg);
            strings.put(pkg, s);
            stringsKeys.put(pkg, key);
            return s;
        } catch (Throwable t) {
            Log.w(TAG, "game strings", t);
            return null;
        }
    }

    @SuppressWarnings("DiscouragedApi")
    private static Strings load(Context game, String pkg) {
        Resources base = game.getResources();
        int disconnectingCompanion = base.getIdentifier("Disconnecting_Companion_Device", "string", pkg);
        int disconnectingGoPlus = base.getIdentifier("Disconnecting_GO_Plus", "string", pkg);
        int captured = base.getIdentifier("Captured_Pokemon", "string", pkg);
        int escaped = base.getIdentifier("Pokemon_Escaped", "string", pkg);
        int retrievedAnItem = base.getIdentifier("Retrieved_an_Item", "string", pkg);
        int retrievedItems = base.getIdentifier("Retrieved_Items", "string", pkg);
        int pokemonFull = base.getIdentifier("Pokemon_Inventory_Full", "string", pkg);
        int noBalls = base.getIdentifier("Out_Of_Pokeballs", "string", pkg);
        int itemFull = base.getIdentifier("Item_Inventory_Full", "string", pkg);
        int cooldown = base.getIdentifier("Pokestop_Cooldown", "string", pkg);
        int outOfRange = base.getIdentifier("Pokestop_Out_Of_Range", "string", pkg);
        Strings s = new Strings();
        java.util.List<Resources> all = new java.util.ArrayList<>();
        all.add(base);
        String[] locales = base.getAssets().getLocales();
        if (locales != null) for (String tag : new java.util.LinkedHashSet<>(java.util.Arrays.asList(locales))) {
            if (tag.isEmpty()) continue;
            Configuration config = new Configuration(base.getConfiguration());
            config.setLocales(LocaleList.forLanguageTags(tag));
            all.add(game.createConfigurationContext(config).getResources());
        }
        for (Resources r : all) {
            add(s.disconnecting, r, disconnectingCompanion);
            add(s.disconnecting, r, disconnectingGoPlus);
            add(s.captured, r, captured);
            add(s.escaped, r, escaped);
            if (retrievedAnItem != 0) try {
                s.retrievedAnItem.add(r.getString(retrievedAnItem, ""));
            } catch (Throwable ignored) {
            }
            add(s.retrievedItems, r, retrievedItems);
            add(s.catchProblems, r, pokemonFull);
            add(s.catchProblems, r, noBalls);
            add(s.spinProblems, r, itemFull);
            add(s.spinProblems, r, cooldown);
            add(s.spinProblems, r, outOfRange);
        }
        Log.i(TAG, "loaded " + pkg + " strings in " + all.size() + " languages");
        return s;
    }

    private static void add(Set<String> into, Resources r, int id) {
        if (id == 0) return;
        try {
            into.add(r.getString(id));
        } catch (Throwable ignored) {
        }
    }
}
