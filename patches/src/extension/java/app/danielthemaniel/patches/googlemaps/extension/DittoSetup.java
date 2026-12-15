package app.danielthemaniel.patches.googlemaps.extension;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * First-run setup for the navigation vehicle: Ditto, or any Pokémon from X/Y.
 *
 * No model is shipped with the patch. When Maps' main activity resumes and nothing is built yet, this shows
 * a full-screen in-app browser on the Pokémon X/Y models at The Models Resource. The user opens their
 * favourite Pokémon (or taps "Ditto") and taps the page's download button (passing the site's bot check
 * themselves if it shows one); the download is caught with the browser's own cookies and user agent, then
 * handed to DittoBuilder, and the result is saved in Maps' private storage. "Not now" skips setup until Maps
 * is started again. {@link #change} reopens the picker later to swap the Pokémon.
 */
@SuppressWarnings("unused")
public final class DittoSetup {
    private DittoSetup() {}

    /** Maps reads its vehicle list once per process, so it restarts to pick Ditto up. */
    private static void restart(android.content.Context c) {
        try {
            android.content.Context app = c.getApplicationContext();
            android.content.Intent launch = app.getPackageManager().getLaunchIntentForPackage(app.getPackageName());
            if (launch != null) {
                launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
                android.app.PendingIntent pending = android.app.PendingIntent.getActivity(app, 0x0d170, launch,
                    0x04000000 /* FLAG_IMMUTABLE */ | android.app.PendingIntent.FLAG_CANCEL_CURRENT);
                android.app.AlarmManager alarms = (android.app.AlarmManager) app.getSystemService(android.content.Context.ALARM_SERVICE);
                alarms.set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 500, pending);
            }
        } catch (Throwable t) {
            Log.w(TAG, "restart", t);
        }
        android.os.Process.killProcess(android.os.Process.myPid());
        System.exit(0);
    }

    private static final String TAG = CustomNavatar.TAG;
    /** The X/Y model list (pick any Pokémon) and Ditto's own page. */
    static final String PAGE = "https://models.spriters-resource.com/3ds/pokemonxy/";
    static final String DITTO_PAGE = "https://models.spriters-resource.com/3ds/pokemonxy/asset/296368/";

    private static boolean shownThisProcess;
    private static Dialog dialog;

    /** Whether the setup dialog is on screen (other first-launch prompts wait for it). */
    static boolean showing() {
        return dialog != null;
    }

    /** Start of the main activity's onResume(). */
    public static void onResume(Activity activity) {
        try {
            if (shownThisProcess || dialog != null) return;
            if (CustomNavatar.rebuildFromCache(activity)) return; // builder updated: rebuild quietly
            if (CustomNavatar.ready()) return;
            shownThisProcess = true;
            new Handler(Looper.getMainLooper()).postDelayed(() -> show(activity), 1500);
        } catch (Throwable t) {
            Log.w(TAG, "Ditto setup failed", t);
        }
    }

    /** A dialog theme that matches the phone's light/dark setting, so text is always readable on its background. */
    static int dialogTheme(Context c) {
        boolean dark = (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        return dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    /** Manage the navigation Pokémon: add one (up to {@link CustomNavatar#MAX}) or remove one. */
    public static void change(Activity activity) {
        try {
            if (dialog != null || activity.isFinishing()) return;
            java.util.List<String> slugs = CustomNavatar.slugs();
            java.util.List<String> labels = new java.util.ArrayList<>();
            java.util.List<Runnable> runs = new java.util.ArrayList<>();
            if (slugs.size() < CustomNavatar.MAX) {
                labels.add("Add a Pokémon (" + slugs.size() + " of " + CustomNavatar.MAX + ")");
                runs.add(() -> show(activity));
            }
            for (String slug : slugs) {
                String name = CustomNavatar.identity(slug)[0];
                labels.add("Remove " + name);
                runs.add(() -> remove(activity, slug, name));
            }
            new android.app.AlertDialog.Builder(activity, dialogTheme(activity))
                .setTitle("Navigation Pokémon")
                .setItems(labels.toArray(new String[0]), (d, i) -> runs.get(i).run())
                .setNegativeButton("Cancel", null)
                .show();
        } catch (Throwable t) {
            Log.w(TAG, "Pokémon manager failed", t);
        }
    }

    private static void remove(Activity activity, String slug, String name) {
        try {
            CustomNavatar.remove(activity.getApplicationContext(), slug);
            new android.app.AlertDialog.Builder(activity, dialogTheme(activity))
                .setTitle(name + " removed")
                .setMessage("Maps reads its vehicle list when it starts, so restart Maps to update it.")
                .setPositiveButton("Restart Maps", (d, w) -> restart(activity))
                .setNegativeButton("Later", null)
                .show();
        } catch (Throwable t) {
            Log.w(TAG, "remove failed", t);
        }
    }

    private static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    private static void show(Activity activity) {
        if (activity.isFinishing() || dialog != null) return;
        Context c = activity;
        boolean dark = (c.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int bg = dark ? 0xff1f1f1f : 0xffffffff, fg = dark ? 0xffe8eaed : 0xff202124, sub = dark ? 0xffbdc1c6 : 0xff5f6368;

        Dialog d = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);
        root.setFitsSystemWindows(true);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(c, 20), dp(c, 16), dp(c, 20), dp(c, 12));
        TextView title = new TextView(c);
        title.setText("Pick your navigation Pokémon");
        title.setTextColor(fg);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView body = new TextView(c);
        int have = CustomNavatar.slugs().size();
        body.setText("Open a Pokémon from Pokémon X/Y below (or tap Ditto), then tap the page's download "
            + "button (pass the site's check if one appears). It's downloaded once, turned into an animated "
            + "vehicle, and kept in Maps. You can keep " + CustomNavatar.MAX + " at once"
            + (have > 0 ? " (you have " + have + ")." : "."));
        body.setTextColor(sub);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setPadding(0, dp(c, 6), 0, 0);
        header.addView(title);
        header.addView(body);

        FrameLayout content = new FrameLayout(c);
        WebView web = new WebView(c);
        content.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout status = new LinearLayout(c);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setGravity(Gravity.CENTER);
        status.setBackgroundColor(bg);
        status.setVisibility(View.GONE);
        ProgressBar spinner = new ProgressBar(c);
        TextView statusText = new TextView(c);
        statusText.setTextColor(fg);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(dp(c, 24), dp(c, 16), dp(c, 24), 0);
        status.addView(spinner);
        status.addView(statusText);
        content.addView(status, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.END);
        bar.setPadding(dp(c, 12), dp(c, 6), dp(c, 12), dp(c, 6));
        Button close = new Button(c, null, android.R.attr.borderlessButtonStyle);
        close.setText("Not now");
        Button ditto = new Button(c, null, android.R.attr.borderlessButtonStyle);
        ditto.setText("Ditto");
        int accent = dark ? 0xff8ab4f8 : 0xff1a73e8; // the theme's own button colour can be near-invisible on this background
        close.setTextColor(accent);
        ditto.setTextColor(accent);
        bar.addView(ditto);
        bar.addView(close);

        root.addView(header);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bar);
        d.setContentView(root);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new ColorDrawable(bg));
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        web.setWebViewClient(new WebViewClient());
        String userAgent = s.getUserAgentString();

        Handler main = new Handler(Looper.getMainLooper());
        boolean[] busy = {false};
        web.setDownloadListener((url, ua, disposition, mime, length) -> {
            if (busy[0]) return;
            busy[0] = true;
            web.setVisibility(View.INVISIBLE);
            status.setVisibility(View.VISIBLE);
            spinner.setVisibility(View.VISIBLE);
            statusText.setText("Downloading…");
            close.setEnabled(false);
            ditto.setEnabled(false);
            String referer = web.getUrl();
            new Thread(() -> {
                try {
                    byte[] zip = download(url, ua != null ? ua : userAgent, referer);
                    main.post(() -> statusText.setText("Building the animations…"));
                    String summary = CustomNavatar.install(c.getApplicationContext(), zip);
                    main.post(() -> {
                        spinner.setVisibility(View.GONE);
                        String name = CustomNavatar.identity()[0];
                        statusText.setText(name + " is ready! (" + CustomNavatar.slugs().size() + " of "
                            + CustomNavatar.MAX + ")\n\nMaps will restart to add it to the vehicles. "
                            + "Then, while navigating, tap the arrow and pick " + name + ".");
                        ditto.setVisibility(View.GONE);
                        close.setText("Restart Maps");
                        close.setEnabled(true);
                        close.setOnClickListener(v -> restart(c));
                    });
                } catch (Throwable t) {
                    Log.w(TAG, "Ditto download/build failed", t);
                    main.post(() -> {
                        busy[0] = false;
                        spinner.setVisibility(View.GONE);
                        statusText.setText("That didn't work: " + t.getMessage() + "\n\nTap the download button again.");
                        web.setVisibility(View.VISIBLE);
                        ditto.setEnabled(true);
                        main.postDelayed(() -> {
                            if (!busy[0]) status.setVisibility(View.GONE);
                        }, 4000);
                        close.setEnabled(true);
                    });
                }
            }, "DittoSetup").start();
        });

        close.setOnClickListener(v -> d.dismiss());
        ditto.setOnClickListener(v -> web.loadUrl(DITTO_PAGE));
        d.setOnDismissListener(x -> {
            dialog = null;
            try {
                web.stopLoading();
                web.destroy();
            } catch (Throwable ignored) {
            }
        });
        dialog = d;
        d.show();
        web.loadUrl(PAGE);
    }

    /** Fetches the file the user asked for, with the in-app browser's cookies and user agent. */
    private static byte[] download(String url, String userAgent, String referer) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", userAgent);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) c.setRequestProperty("Cookie", cookies);
            if (referer != null) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                c.disconnect();
                continue;
            }
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                ByteArrayOutputStream o = new ByteArrayOutputStream(4 << 20);
                byte[] buf = new byte[64 * 1024];
                int n;
                while (in != null && (n = in.read(buf)) > 0) o.write(buf, 0, n);
                byte[] data = o.toByteArray();
                if (code != 200 || data.length < 4 || data[0] != 'P' || data[1] != 'K') {
                    throw new IllegalStateException("the site sent HTTP " + code + " (" + c.getContentType() + ") instead of the zip");
                }
                return data;
            } finally {
                c.disconnect();
            }
        }
        throw new IllegalStateException("too many redirects");
    }
}
