package app.danielthemaniel.patches.googlemaps.extension;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Swaps Maps' 3D navigation vehicle ("navatar") for animated Pokémon: Ditto, or up to {@link #MAX} Pokémon
 * the user picked in {@link DittoSetup}, all listed in Maps' vehicle picker at once.
 *
 * Maps 26.4x draws vehicles as glTF (.glb) through the current map engine, which shows the raw mesh and
 * plays no animations. Each Pokémon is built on the device by {@link DittoBuilder} from its Pokémon X/Y
 * archive (downloaded once through {@link DittoSetup}) into filesDir/dtm_pokemon/&lt;slug&gt;:
 * model.glb, texture.png, texture_dark.png, icons, name.txt and frames/ (the flipbook, see {@link Flipbook}).
 * The archives are kept in filesDir/dtm_pokemon_src so a newer builder can rebuild without asking again.
 *
 * Every Pokémon is its own entry in Maps' vehicle list ({@link #manifest}), named "dtm_pkmn_&lt;slug&gt;"; Maps
 * "downloads" its files through {@link #serve}, shows its picker icon through {@link #icon}, and the flipbook
 * only runs when the loaded vehicle is one of ours ({@link #loading}, {@link #loadingDir}). Until a Pokémon
 * is built every hook passes Maps' values through.
 */
@SuppressWarnings("unused")
public final class CustomNavatar {
    private CustomNavatar() {}

    static final String TAG = "CustomNavatar";
    /** How many Pokémon can be kept at once. */
    static final int MAX = 5;
    private static final String BASE = "dtm_pokemon", SRC = "dtm_pokemon_src";
    /** Before several Pokémon: one Ditto in this folder, built from this archive. Migrated on first rebuild. */
    private static final String LEGACY_DIR = "dtm_navatar", LEGACY_SOURCE = "dtm_ditto_source.zip";
    /** Bump when DittoBuilder's output changes, so existing installs rebuild (DittoSetup asks again). */
    static final String VERSION = "3";
    /** Vehicle names in the manifest start with this; the rest is the Pokémon's slug (a-z, 0-9). Also the folder in the fake download URLs. */
    static final String PREFIX = "dtm_pkmn_";
    /** Google's gltf/car.glb has scale 1900 and Ditto matches its size; he is shown 1.8x that. Every Pokémon is built to the same height. */
    private static final String MANIFEST_SCALE = "3420.0";

    private static volatile long lastCheck;
    private static volatile List<String> cachedSlugs = new ArrayList<>();
    /** The Pokémon installed last (for the setup's "ready" message). */
    static volatile String lastInstalled;

    static Context context() {
        try {
            return (Context) Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static File base(Context ctx) {
        return new File(ctx.getFilesDir(), BASE);
    }

    private static File folder(Context ctx, String slug) {
        return new File(base(ctx), slug);
    }

    private static boolean validSlug(String slug) {
        return slug != null && slug.matches("[a-z0-9]{1,40}");
    }

    /** a-z/0-9 only, so it is safe in a path and in a vehicle name. */
    static String slugOf(String displayName) {
        String s = displayName == null ? "" : displayName.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (s.length() > 40) s = s.substring(0, 40);
        return s.isEmpty() ? "pokemon" : s;
    }

    /** The built Pokémon's folder, or null. */
    static File dirOf(String slug) {
        Context ctx = context();
        if (ctx == null || !validSlug(slug)) return null;
        File f = folder(ctx, slug);
        return built(f) ? f : null;
    }

    /** The slugs of every built Pokémon, alphabetical (checked on disk at most every 2 s). */
    static List<String> slugs() {
        long now = SystemClock.uptimeMillis();
        if (now - lastCheck < 2000 && lastCheck != 0) return cachedSlugs;
        return rescan();
    }

    private static synchronized List<String> rescan() {
        lastCheck = SystemClock.uptimeMillis();
        List<String> found = new ArrayList<>();
        Context ctx = context();
        if (ctx != null) {
            File[] kids = base(ctx).listFiles();
            if (kids != null) {
                Arrays.sort(kids);
                for (File k : kids) if (k.isDirectory() && validSlug(k.getName()) && built(k)) found.add(k.getName());
            }
        }
        cachedSlugs = found;
        return found;
    }

    /** Whether at least one Pokémon has been built. */
    static boolean ready() {
        return !slugs().isEmpty();
    }

    static boolean ready(boolean ignored) {
        return ready();
    }

    /** Kept for old callers: the first built Pokémon's folder. */
    static File dir() {
        List<String> s = slugs();
        return s.isEmpty() ? null : dirOf(s.get(0));
    }

    static boolean built(File out) {
        try (InputStream in = new FileInputStream(new File(out, "ditto.version"))) {
            byte[] b = new byte[16];
            int n = in.read(b);
            return n > 0 && new String(b, 0, n, "UTF-8").trim().equals(VERSION)
                && new File(out, "model.glb").isFile() && new File(out, "frames/frames.properties").isFile();
        } catch (Throwable t) {
            return false;
        }
    }

    /** A built Pokémon's name and picker swatch colour (name.txt: two lines). */
    static String[] identity(String slug) {
        String[] id = {"Ditto", "#B48CDC"};
        try {
            File d = dirOf(slug);
            if (d == null) return id;
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new FileInputStream(new File(d, "name.txt")), "UTF-8"));
            try {
                String name = r.readLine(), color = r.readLine();
                if (name != null && !name.trim().isEmpty()) id[0] = name.trim();
                if (color != null && color.trim().matches("#[0-9A-Fa-f]{6}")) id[1] = color.trim();
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        return id;
    }

    /** The Pokémon installed last (or the first built one). */
    static String[] identity() {
        String slug = lastInstalled;
        if (slug == null) {
            List<String> s = slugs();
            slug = s.isEmpty() ? null : s.get(0);
        }
        return identity(slug);
    }

    /**
     * Builds a Pokémon from its X/Y archive into filesDir/dtm_pokemon/&lt;slug&gt; (replacing the same Pokémon if it
     * is already there). Call off the main thread. Throws if {@link #MAX} others are already installed.
     */
    static String install(Context ctx, byte[] archive) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        File tmp = new File(base(ctx), ".building");
        deleteTree(tmp);
        if (!tmp.mkdirs() && !tmp.isDirectory()) throw new IllegalStateException("mkdirs " + tmp);
        String summary;
        try {
            summary = DittoBuilder.build(new ByteArrayInputStream(archive), tmp, new AndroidImages());
            try (OutputStream o = new FileOutputStream(new File(tmp, "ditto.version"))) {
                o.write(VERSION.getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            deleteTree(tmp);
            throw t;
        }
        String name = "Pokémon";
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
            new FileInputStream(new File(tmp, "name.txt")), "UTF-8"))) {
            String line = r.readLine();
            if (line != null && !line.trim().isEmpty()) name = line.trim();
        } catch (Throwable ignored) {
        }
        String slug = slugOf(name);
        File out = folder(ctx, slug);
        if (!out.isDirectory() && rescan().size() >= MAX) {
            deleteTree(tmp);
            throw new IllegalStateException("you already have " + MAX + " Pokémon; remove one first");
        }
        File srcDir = new File(ctx.getFilesDir(), SRC);
        //noinspection ResultOfMethodCallIgnored
        srcDir.mkdirs();
        try (OutputStream o = new FileOutputStream(new File(srcDir, slug + ".zip"))) {
            o.write(archive); // kept so a newer builder can rebuild without asking again
        }
        deleteTree(out);
        if (!tmp.renameTo(out)) throw new IllegalStateException("rename " + tmp + " -> " + out);
        // The single-Ditto layout from before is replaced by this.
        deleteTree(new File(ctx.getFilesDir(), LEGACY_DIR));
        //noinspection ResultOfMethodCallIgnored
        new File(ctx.getFilesDir(), LEGACY_SOURCE).delete();
        lastInstalled = slug;
        rescan();
        String result = summary + " in " + (SystemClock.uptimeMillis() - t0) + " ms";
        Log.i(TAG, "built " + slug + ": " + result);
        return result;
    }

    /** Deletes a built Pokémon and its kept archive. */
    static void remove(Context ctx, String slug) {
        if (!validSlug(slug)) return;
        deleteTree(folder(ctx, slug));
        //noinspection ResultOfMethodCallIgnored
        new File(new File(ctx.getFilesDir(), SRC), slug + ".zip").delete();
        rescan();
    }

    /** Bitmap-backed image codec for DittoBuilder. */
    private static final class AndroidImages implements DittoBuilder.Images {
        @Override
        public int[] decode(byte[] png, int[] sizeOut) throws java.io.IOException {
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length);
            if (b == null) throw new java.io.IOException("undecodable image");
            sizeOut[0] = b.getWidth();
            sizeOut[1] = b.getHeight();
            int[] px = new int[sizeOut[0] * sizeOut[1]];
            b.getPixels(px, 0, sizeOut[0], 0, 0, sizeOut[0], sizeOut[1]);
            b.recycle();
            return px;
        }

        @Override
        public byte[] encodePng(int[] argb, int width, int height) {
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(argb, width, height,
                android.graphics.Bitmap.Config.ARGB_8888);
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o);
            b.recycle();
            return o.toByteArray();
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static volatile boolean rebuilding;

    /**
     * Rebuilds from the archives kept by earlier installs (after a builder update, or from the single-Ditto
     * layout): every kept archive whose Pokémon isn't built at the current version. Off the main thread.
     * Returns whether anything is being rebuilt.
     */
    static boolean rebuildFromCache(Context ctx) {
        if (rebuilding) return true;
        List<File> todo = new ArrayList<>();
        File[] kept = new File(ctx.getFilesDir(), SRC).listFiles();
        if (kept != null) {
            Arrays.sort(kept);
            for (File z : kept) {
                String n = z.getName();
                if (!n.endsWith(".zip")) continue;
                String slug = n.substring(0, n.length() - 4);
                if (validSlug(slug) && !built(folder(ctx, slug))) todo.add(z);
            }
        }
        File legacy = new File(ctx.getFilesDir(), LEGACY_SOURCE);
        if (legacy.isFile() && todo.isEmpty() && rescan().isEmpty()) todo.add(legacy);
        if (todo.isEmpty()) return false;
        rebuilding = true;
        new Thread(() -> {
            try {
                for (File src : todo) {
                    try (InputStream in = new FileInputStream(src)) {
                        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream((int) src.length());
                        byte[] buf = new byte[64 * 1024];
                        int n;
                        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                        install(ctx.getApplicationContext(), o.toByteArray());
                    } catch (Throwable t) {
                        Log.w(TAG, "rebuild of " + src.getName() + " failed", t);
                    }
                }
            } finally {
                rebuilding = false;
            }
        }, "PokemonRebuild").start();
        return true;
    }

    // ---- Hooks ----

    /** The slug in a Ditto-style URL ".../dtm_pkmn_&lt;slug&gt;/file", or null. */
    private static String slugIn(String url) {
        if (url == null) return null;
        int at = url.indexOf("/" + PREFIX);
        if (at < 0) return null;
        int start = at + 1 + PREFIX.length(), end = url.indexOf('/', start);
        if (end < 0) return null;
        String slug = url.substring(start, end);
        return validSlug(slug) ? slug : null;
    }

    /**
     * Vehicle manifest JSON, before Maps parses it: adds every built Pokémon as one more vehicle. Their files
     * and icons point at a made-up folder under Maps' download base URL, which {@link #serve} and
     * {@link #icon} answer from filesDir/dtm_pokemon.
     */
    public static String manifest(String json) {
        Log.i(TAG, "vehicle list read (" + (json == null ? "null" : json.length() + " chars") + ")");
        if (json == null) return json;
        // Unthrottled: Maps reads its vehicle list once, often right after another check.
        lastCheck = 0;
        List<String> built = slugs();
        if (built.isEmpty()) {
            Log.i(TAG, "vehicle list read before any Pokémon was built");
            return json;
        }
        try {
            org.json.JSONObject root = new org.json.JSONObject(json);
            org.json.JSONArray models = root.optJSONArray("models");
            if (models == null || models.length() == 0) {
                Log.i(TAG, "vehicle list has no models: " + json.substring(0, Math.min(200, json.length())));
                return json;
            }
            java.util.Set<String> have = new java.util.HashSet<>();
            for (int i = 0; i < models.length(); i++) have.add(models.optJSONObject(i).optString("name"));
            // First in the list, so the picker shows them right after the default blue arrow.
            org.json.JSONArray reordered = new org.json.JSONArray();
            for (String slug : built) {
                String name = PREFIX + slug;
                if (have.contains(name)) continue;
                String[] id = identity(slug);
                org.json.JSONObject entry = new org.json.JSONObject()
                    .put("name", name)
                    .put("displayName", id[0])
                    .put("filename", name + "/model.glb")
                    .put("scale", MANIFEST_SCALE)
                    .put("unlitBlendFactor", 0.5)
                    .put("chevronVeType", 234882)
                    .put("buttonVeType", 234930)
                    .put("iconSuffixMap", new org.json.JSONObject().put("mdpi", ".png").put("xhdpi", "@2x.png").put("xxhdpi", "@3x.png"))
                    .put("textureDir", name)
                    .put("iconDir", name)
                    .put("colors", new org.json.JSONArray().put(new org.json.JSONObject()
                        .put("name", id[0])
                        .put("colorID", 1)
                        .put("l10nID", 0)
                        .put("light", new org.json.JSONObject().put("color", id[1]).put("texture", "texture.png").put("icon", "icon"))
                        .put("dark", new org.json.JSONObject().put("texture", "texture_dark.png"))));
                // The picker only lists vehicles of the route's travel mode. The list mixes modes (DRIVE,
                // TWO_WHEELER, BICYCLE), so every Pokémon is a DRIVE vehicle, like the cars.
                entry.put("travel_mode", "DRIVE");
                reordered.put(entry);
            }
            if (reordered.length() == 0) return json;
            for (int i = 0; i < models.length(); i++) reordered.put(models.get(i));
            root.put("models", reordered);
            Log.i(TAG, "added " + built + " to a vehicle list of " + models.length());
            return root.toString();
        } catch (Throwable t) {
            Log.w(TAG, "manifest injection failed", t);
            return json;
        }
    }

    /**
     * Start of Maps' downloader for vehicle files (url, file name, folder): a Pokémon's files are copied from
     * filesDir/dtm_pokemon instead. Returns true when served.
     */
    public static boolean serve(String url, String name, File folder) {
        String slug = slugIn(url);
        if (slug == null || name == null || folder == null) return false;
        File dir = dirOf(slug);
        if (dir == null) return false;
        String file = url.substring(url.lastIndexOf('/') + 1);
        File from = new File(dir, file);
        if (!from.isFile()) return false;
        try {
            try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(new File(folder, name))) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Log.i(TAG, "served " + slug + "/" + file + " as " + name);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "serve " + file + " failed", t);
            return false;
        }
    }

    /** Picker icon URL of a vehicle: a Pokémon's points at the icon DittoBuilder rendered. */
    private static final java.util.Set<String> loggedIcons = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    public static String icon(String url) {
        if (url != null && loggedIcons.size() < 40 && loggedIcons.add(url)) Log.i(TAG, "icon lookup " + url);
        String slug = slugIn(url);
        if (slug == null) return url;
        File dir = dirOf(slug);
        if (dir == null) return url;
        String file = url.substring(url.lastIndexOf('/') + 1); // icon.png, icon@2x.png, icon@3x.png
        File f = new File(dir, file);
        String out = f.isFile() ? android.net.Uri.fromFile(f).toString() : url;
        Log.i(TAG, "icon " + url + " -> " + out + " (" + f.length() + " bytes)");
        return out;
    }

    /** The slug of the vehicle being loaded on this thread, or null when it is one of Maps' own. */
    private static final ThreadLocal<String> loadingSlug = new ThreadLocal<>();

    /** Start of the vehicle loader: remembers whether the vehicle being loaded is one of ours, and which. */
    public static void loading(Object descriptor) {
        String slug = null;
        if (descriptor != null) {
            for (Class<?> c = descriptor.getClass(); c != null && c != Object.class && slug == null; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                    try {
                        f.setAccessible(true);
                        Object v = f.get(descriptor);
                        if (v instanceof String && ((String) v).startsWith(PREFIX)) {
                            String s = ((String) v).substring(PREFIX.length());
                            if (validSlug(s)) {
                                slug = s;
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        loadingSlug.set(slug);
    }

    static boolean isDittoLoading() {
        return loadingSlug.get() != null;
    }

    /** The folder of the Pokémon being loaded on this thread, or null. */
    static File loadingDir() {
        String slug = loadingSlug.get();
        return slug == null ? null : dirOf(slug);
    }
}
