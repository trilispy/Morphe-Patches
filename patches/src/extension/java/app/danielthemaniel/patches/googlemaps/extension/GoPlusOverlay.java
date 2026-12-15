package app.danielthemaniel.patches.googlemaps.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The auto-catcher boxes: small cards like Maps' speedometer with a connection dot and three counts
 * (catches, spins, runaways), each with a drawn icon. There is one box per Pokémon GO build (Google Play
 * "G", Samsung Galaxy Store "S"), and both can show at once. On the phone they sit over the map in the
 * bottom left (drag to move; tap to open that game, or to hide a disconnected session; long-press for a
 * menu); on Android Auto they are added side by side to Maps' own car screen by the native navigation renderer.
 */
@SuppressWarnings("unused")
public final class GoPlusOverlay {
    private GoPlusOverlay() {}

    private static final String TAG = "GoPlus";
    private static final String PREFS = "dtm_goplus_ui";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Map<String, WeakReference<Box>> phoneBoxes = new HashMap<>();
    private static final Map<String, WeakReference<Box>> carBoxes = new HashMap<>();
    /** Where Maps' car screen is unobscured, the last time the car renderer told us. */
    private static Rect carViewport;
    private static boolean askedThisProcess;

    private static Box box(Map<String, WeakReference<Box>> boxes, String tag) {
        WeakReference<Box> ref = boxes.get(tag);
        return ref == null ? null : ref.get();
    }

    private static void detach(Box box) {
        if (box != null && box.getParent() instanceof ViewGroup) ((ViewGroup) box.getParent()).removeView(box);
    }

    private static boolean anyVisible() {
        for (GoPlusStats.Session s : GoPlusStats.ALL) if (s.visible()) return true;
        return false;
    }

    // ---- phone -------------------------------------------------------------------------------

    /** From MapsActivity.onResume(). */
    public static void onResume(Activity activity) {
        try {
            if (!(activity.getWindow().getDecorView() instanceof FrameLayout)) return;
            FrameLayout decor = (FrameLayout) activity.getWindow().getDecorView();
            int h = activity.getResources().getDisplayMetrics().heightPixels;
            for (int i = 0; i < GoPlusStats.ALL.length; i++) {
                GoPlusStats.Session s = GoPlusStats.ALL[i];
                Box box = box(phoneBoxes, s.tag);
                if (box == null || box.getParent() != decor) {
                    detach(box);
                    box = new Box(activity, false, s);
                    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
                    lp.leftMargin = box.dp(12);
                    lp.bottomMargin = (int) (h * 0.30f); // above the speedometer and the bottom bar
                    decor.addView(box, lp);
                    box.restorePosition();
                    phoneBoxes.put(s.tag, new WeakReference<>(box));
                }
                box.refresh();
            }
            boolean granted = granted(activity);
            if (granted && !GoPlusListener.bound) NotificationListenerService.requestRebind(component(activity));
            Log.i(TAG, "Maps resumed: game installed=" + gameInstalled(activity) + ", notification access=" + granted
                + ", listening=" + GoPlusListener.bound + ", google shown=" + GoPlusStats.GOOGLE.visible()
                + ", samsung shown=" + GoPlusStats.SAMSUNG.visible());
            if (!askedThisProcess && !granted) {
                askedThisProcess = true;
                main.postDelayed(() -> askForAccess(activity, 0), 4000);
            }
        } catch (Throwable t) {
            Log.w(TAG, "phone box", t);
        }
    }

    static ComponentName component(Context c) {
        return new ComponentName(c.getPackageName(), GoPlusListener.class.getName());
    }

    private static boolean gameInstalled(Context c) {
        for (String p : GoPlusListener.PACKAGES) {
            try {
                c.getPackageManager().getPackageInfo(p, 0);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static boolean granted(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            return nm != null && nm.isNotificationListenerAccessGranted(component(c));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Once (until granted or declined), with Pokémon GO installed: offer the notification-access setting. */
    private static void askForAccess(Activity a, int tries) {
        try {
            if (a.isFinishing() || a.isDestroyed()) {
                Log.i(TAG, "not asking: Maps' screen closed");
                askedThisProcess = false; // ask on the next screen instead
                return;
            }
            if (granted(a)) return;
            if (!gameInstalled(a)) {
                Log.i(TAG, "Pokémon GO not found, not asking for notification access");
                return;
            }
            SharedPreferences p = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (p.getBoolean("declined", false)) {
                Log.i(TAG, "notification access was declined earlier; grant it in Settings > Notification access");
                return;
            }
            // Wait while the Ditto setup dialog is up (Maps' own screen never reports window focus).
            if (DittoSetup.showing() && tries < 40) {
                main.postDelayed(() -> askForAccess(a, tries + 1), 3000);
                return;
            }
            Log.i(TAG, "asking for notification access");
            new AlertDialog.Builder(a, DittoSetup.dialogTheme(a))
                .setTitle("Pokémon GO auto-catcher stats")
                .setMessage("Maps can show your auto-catcher's catches, spins and runaways while you navigate, "
                    + "on the phone and on Android Auto, for the Google Play and the Samsung version of the game. "
                    + "It reads Pokémon GO's auto-catcher notification, so it "
                    + "needs notification access.\n\nIf Android says the setting is restricted, open Maps' App "
                    + "info, tap ⋮ and allow restricted settings first.")
                .setPositiveButton("Open settings", (d, w) -> openSettings(a))
                .setNegativeButton("No thanks", (d, w) -> p.edit().putBoolean("declined", true).apply())
                .show();
        } catch (Throwable t) {
            Log.w(TAG, "access prompt", t);
        }
    }

    private static void openSettings(Activity a) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 30) {
                i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(a).flattenToString());
            } else {
                i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            }
            a.startActivity(i);
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            } catch (Throwable ignored) {
            }
        }
    }

    // ---- Android Auto ------------------------------------------------------------------------

    /**
     * From the native car renderer whenever Maps' car screen (root) or its unobscured area (viewport)
     * changes; root is null when the car screen goes away.
     */
    public static void carSurface(ViewGroup root, Rect viewport) {
        try {
            if (root != null && (viewport == null || viewport.isEmpty())) {
                // The host hasn't said what it covers yet: use the whole car screen.
                viewport = new Rect(0, 0, root.getWidth(), root.getHeight());
            }
            if (root == null || !(root instanceof FrameLayout) || viewport.isEmpty()) {
                for (GoPlusStats.Session s : GoPlusStats.ALL) detach(box(carBoxes, s.tag));
                carBoxes.clear();
                carViewport = null;
                return;
            }
            carViewport = new Rect(viewport);
            for (GoPlusStats.Session s : GoPlusStats.ALL) {
                Box box = box(carBoxes, s.tag);
                if (box == null || box.getParent() != root) {
                    detach(box);
                    box = new Box(root.getContext(), true, s);
                    root.addView(box, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
                    carBoxes.put(s.tag, new WeakReference<>(box));
                }
            }
            placeCar();
            for (GoPlusStats.Session s : GoPlusStats.ALL) {
                Box box = box(carBoxes, s.tag);
                if (box != null) box.refresh();
            }
        } catch (Throwable t) {
            Log.w(TAG, "car box", t);
        }
    }

    /**
     * Left edge of the visible map, a little below the middle: clear of the speedometer in the bottom
     * corner and the turn card at the top. The boxes sit side by side, in order, skipping hidden ones.
     */
    private static void placeCar() {
        try {
            Rect vp = carViewport;
            if (vp == null) return;
            int used = 0;
            for (GoPlusStats.Session s : GoPlusStats.ALL) {
                Box box = box(carBoxes, s.tag);
                if (box == null) continue;
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) box.getLayoutParams();
                int x = vp.left + box.dp(10) + used;
                int y = vp.top + (int) (vp.height() * 0.42f);
                if (lp.leftMargin != x || lp.topMargin != y) {
                    lp.leftMargin = x;
                    lp.topMargin = y;
                    box.setLayoutParams(lp);
                }
                if (box.getVisibility() == View.VISIBLE) used += box.getMeasuredWidth() + box.dp(8);
            }
        } catch (Throwable t) {
            Log.w(TAG, "car layout", t);
        }
    }

    // ---- the box ------------------------------------------------------------------------------

    static final class Box extends View {
        private final boolean car;
        private final GoPlusStats.Session session;
        private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF r = new RectF();
        private final Runnable refresher = this::refresh;
        private final int slop;
        private float downX, downY, startTx, startTy;
        private boolean dragging, longPressed;
        /** The box has never been dragged: it rides above the first box only while that one is showing. */
        private boolean autoSlot;
        private final Runnable longPress = () -> {
            if (!dragging) {
                longPressed = true;
                menu();
            }
        };

        Box(Context c, boolean car, GoPlusStats.Session session) {
            super(c);
            this.car = car;
            this.session = session;
            badge.setTextAlign(Paint.Align.CENTER);
            badge.setTypeface(Typeface.create(Typeface.DEFAULT, 800, false));
            badge.setTextSize(sp(car ? 10 : 9));
            badge.setColor(0xFF9AA0A6);
            stroke.setStyle(Paint.Style.STROKE);
            text.setTypeface(Typeface.create(Typeface.DEFAULT, 800, false)); // extra bold
            text.setTextSize(sp(car ? 20 : 17));
            setElevation(dp(4));
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            setClickable(!car);
            setVisibility(GONE);
        }

        int dp(float v) {
            return Math.round(v * getResources().getDisplayMetrics().density);
        }

        private float sp(float v) {
            return v * getResources().getDisplayMetrics().scaledDensity;
        }

        private boolean dark() {
            return car || (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            GoPlusStats.watch(refresher);
            refresh();
        }

        @Override
        protected void onDetachedFromWindow() {
            GoPlusStats.unwatch(refresher);
            removeCallbacks(refresher);
            removeCallbacks(longPress);
            super.onDetachedFromWindow();
        }

        void refresh() {
            boolean show = session.visible();
            setVisibility(show ? VISIBLE : GONE);
            if (autoSlot) setTranslationY(GoPlusStats.GOOGLE.visible() ? -dp(104) : 0);
            if (show) {
                requestLayout();
                invalidate();
                removeCallbacks(refresher);
                // Re-check when a disconnected session's box is due to hide.
                if (!session.connected) postDelayed(refresher, 60_000);
            }
            if (car) post(GoPlusOverlay::placeCar); // the boxes share the row: re-space them
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (car) post(GoPlusOverlay::placeCar);
        }

        private float icon() { return dp(car ? 21 : 18); }
        private float row() { return dp(car ? 31 : 27); }
        private float pad() { return dp(car ? 7 : 6); }

        @Override
        protected void onMeasure(int w, int h) {
            String widest = String.valueOf(Math.max(session.caught, Math.max(session.spins, session.fled)));
            if (widest.length() < 2) widest = "00";
            float width = pad() * 2 + dp(4) + icon() + dp(7) + text.measureText(widest) + dp(10); // room for the dot
            float height = pad() * 2 + row() * 3;
            setMeasuredDimension(Math.round(width), Math.round(height));
        }

        @Override
        protected void onDraw(Canvas c) {
            boolean dark = dark();
            int card = dark ? 0xF2303134 : 0xFFFFFFFF;
            int ink = dark ? 0xFFE8EAED : 0xFF202124;
            float radius = dp(car ? 14 : 12);
            r.set(0, 0, getWidth(), getHeight());
            fill.setColor(card);
            c.drawRoundRect(r, radius, radius, fill);

            // Connection dot, top right.
            fill.setColor(session.connected ? 0xFF34A853 : 0xFF9AA0A6);
            float dot = dp(car ? 3.5f : 3f);
            c.drawCircle(getWidth() - dp(7), dp(7), dot, fill);

            long[] counts = {session.caught, session.spins, session.fled};
            float s = icon();
            boolean blinking = false;
            long now = android.os.SystemClock.uptimeMillis();
            for (int i = 0; i < 3; i++) {
                float top = pad() + row() * i;
                float cy = top + row() / 2f;
                float cx = pad() + dp(4) + s / 2f;
                // A row with a problem (bag full, out of balls, …) blinks red for a few seconds.
                boolean warn = session.warning(i);
                boolean lit = warn && ((now - session.warnedAt[i]) / 250) % 2 == 0;
                blinking |= warn;
                if (lit) {
                    fill.setColor(0xFFD93025);
                    float inset = dp(2);
                    r.set(pad() - inset, top + inset, getWidth() - pad() + inset, top + row() - inset);
                    c.drawRoundRect(r, dp(7), dp(7), fill);
                }
                if (i == 0) ball(c, cx, cy, s / 2f, dark, false);
                else if (i == 1) stop(c, cx, cy, s / 2f);
                else fled(c, cx, cy, s / 2f, dark);
                text.setColor(lit ? 0xFFFFFFFF : ink);
                Paint.FontMetrics fm = text.getFontMetrics();
                c.drawText(String.valueOf(counts[i]), cx + s / 2f + dp(7), cy - (fm.ascent + fm.descent) / 2f, text);
            }
            // Which game this is: G = Google Play, S = Samsung Galaxy Store.
            c.drawText(session.letter, getWidth() - dp(7), getHeight() - dp(6), badge);
            if (blinking) postInvalidateDelayed(125);
        }

        /** A Poké Ball: red top, white bottom, dark band and button. */
        private void ball(Canvas c, float cx, float cy, float rad, boolean dark, boolean faded) {
            int outline = faded ? 0xFF9AA0A6 : (dark ? 0xFF000000 : 0xFF202124);
            r.set(cx - rad, cy - rad, cx + rad, cy + rad);
            fill.setColor(faded ? 0x00000000 : 0xFFEA4335);
            c.drawArc(r, 180, 180, true, fill);
            fill.setColor(faded ? 0x00000000 : 0xFFFFFFFF);
            c.drawArc(r, 0, 180, true, fill);
            stroke.setColor(outline);
            stroke.setStrokeWidth(rad * 0.16f);
            c.drawCircle(cx, cy, rad - stroke.getStrokeWidth() / 2f, stroke);
            c.drawLine(cx - rad, cy, cx + rad, cy, stroke);
            fill.setColor(faded ? (dark() ? 0xFF303134 : 0xFFFFFFFF) : 0xFFFFFFFF);
            c.drawCircle(cx, cy, rad * 0.32f, fill);
            c.drawCircle(cx, cy, rad * 0.32f, stroke);
        }

        /** A Pokéstop: the floating blue cube on its pole. */
        private void stop(Canvas c, float cx, float cy, float rad) {
            float hw = rad * 0.64f;              // cube "radius"
            float cy0 = cy - rad * 0.22f;        // cube centre
            float dx = hw * 0.866f;
            // Pole first, so the cube sits on top of it.
            stroke.setColor(0xFF1565C0);
            stroke.setStrokeWidth(rad * 0.2f);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            c.drawLine(cx, cy0 + hw, cx, cy + rad * 0.95f, stroke);
            stroke.setStrokeCap(Paint.Cap.BUTT);
            // Top face.
            path.reset();
            path.moveTo(cx, cy0 - hw);
            path.lineTo(cx + dx, cy0 - hw / 2f);
            path.lineTo(cx, cy0);
            path.lineTo(cx - dx, cy0 - hw / 2f);
            path.close();
            fill.setColor(0xFF8FDBFF);
            c.drawPath(path, fill);
            // Left face.
            path.reset();
            path.moveTo(cx - dx, cy0 - hw / 2f);
            path.lineTo(cx, cy0);
            path.lineTo(cx, cy0 + hw);
            path.lineTo(cx - dx, cy0 + hw / 2f);
            path.close();
            fill.setColor(0xFF2E9BF0);
            c.drawPath(path, fill);
            // Right face.
            path.reset();
            path.moveTo(cx, cy0);
            path.lineTo(cx + dx, cy0 - hw / 2f);
            path.lineTo(cx + dx, cy0 + hw / 2f);
            path.lineTo(cx, cy0 + hw);
            path.close();
            fill.setColor(0xFF1667C7);
            c.drawPath(path, fill);
        }

        /** A runaway: an empty Poké Ball with speed lines behind it. */
        private void fled(Canvas c, float cx, float cy, float rad, boolean dark) {
            float small = rad * 0.78f;
            float bx = cx + rad - small;
            ball(c, bx, cy, small, dark, true);
            stroke.setColor(0xFF9AA0A6);
            stroke.setStrokeWidth(rad * 0.14f);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            float left = cx - rad;
            c.drawLine(left, cy - small * 0.5f, bx - small - rad * 0.1f, cy - small * 0.5f, stroke);
            c.drawLine(left - rad * 0.1f, cy, bx - small - rad * 0.15f, cy, stroke);
            c.drawLine(left, cy + small * 0.5f, bx - small - rad * 0.1f, cy + small * 0.5f, stroke);
            stroke.setStrokeCap(Paint.Cap.BUTT);
        }

        // Phone only: drag to move, tap to open the game (or hide a disconnected session).

        void restorePosition() {
            SharedPreferences p = getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            // The Google box keeps the original "tx"/"ty" keys, so a position saved before this carries over.
            setTranslationX(p.getFloat("tx" + session.posKey, 0));
            setTranslationY(p.getFloat("ty" + session.posKey, 0));
            autoSlot = session != GoPlusStats.GOOGLE && !p.contains("ty" + session.posKey);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (car) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startTx = getTranslationX();
                    startTy = getTranslationY();
                    dragging = false;
                    longPressed = false;
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) dragging = true;
                    if (dragging) {
                        removeCallbacks(longPress);
                        setTranslationX(startTx + dx);
                        setTranslationY(startTy + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPress);
                    if (longPressed) {
                        // The menu is already up.
                    } else if (dragging) {
                        autoSlot = false; // placed by hand from now on
                        getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                            .putFloat("tx" + session.posKey, getTranslationX())
                            .putFloat("ty" + session.posKey, getTranslationY()).apply();
                    } else {
                        tap();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPress);
                    return true;
            }
            return super.onTouchEvent(e);
        }

        private void tap() {
            if (!session.connected) {
                session.dismiss();
                return;
            }
            openGame();
        }

        private void openGame() {
            Intent launch = getContext().getPackageManager().getLaunchIntentForPackage(session.pkg);
            if (launch == null) return;
            try {
                getContext().startActivity(launch);
            } catch (Throwable ignored) {
            }
        }

        /**
         * Long-press menu. Maps cannot connect or disconnect the Go Plus itself (the game owns that Bluetooth
         * link), so this opens the game, offers any buttons the game put on its notification, and jumps to
         * Bluetooth settings.
         */
        private void menu() {
            if (!(getContext() instanceof Activity)) return;
            Activity a = (Activity) getContext();
            if (a.isFinishing() || a.isDestroyed()) return;
            List<String> labels = new ArrayList<>();
            List<Runnable> runs = new ArrayList<>();
            labels.add("Open Pokémon GO (" + session.label + ")");
            runs.add(this::openGame);
            Notification.Action[] buttons = GoPlusListener.actions.get(session.pkg);
            if (buttons != null) for (Notification.Action button : buttons) {
                if (button.title == null || button.actionIntent == null) continue;
                labels.add(button.title.toString());
                runs.add(() -> {
                    try {
                        button.actionIntent.send();
                    } catch (Throwable t) {
                        Log.w(TAG, "notification button", t);
                    }
                });
            }
            labels.add("Bluetooth settings");
            runs.add(() -> {
                try {
                    a.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                } catch (Throwable ignored) {
                }
            });
            labels.add("Navigation Pokémon…");
            runs.add(() -> DittoSetup.change(a));
            labels.add("Hide this box");
            runs.add(session::dismiss);
            new AlertDialog.Builder(a, DittoSetup.dialogTheme(a))
                .setTitle(session.label + " auto-catcher" + (session.connected ? " (connected)" : " (disconnected)"))
                .setItems(labels.toArray(new String[0]), (d, i) -> runs.get(i).run())
                .show();
        }
    }
}
