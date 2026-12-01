package io.github.andrewdarmawan.jmaradar;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.RemoteViews;

import java.util.Date;
import java.util.List;

/**
 * Home screen widget. Refreshes every 5 minutes with its own non-wakeup alarm, so it never wakes
 * the phone: while the screen is off (Doze) the alarm waits, and fires as soon as the phone wakes.
 * Tapping the map refreshes immediately; the corner button opens the full radar PWA.
 */
public class RadarWidget extends AppWidgetProvider {
    static final String ACTION_REFRESH = "io.github.andrewdarmawan.jmaradar.REFRESH";
    static final String EXTRA_FORCE = "force";
    private static final long INTERVAL_MS = 5 * 60 * 1000;
    /** Whole refresh must finish well inside the 60 s background broadcast limit. */
    private static final long BUDGET_MS = 25_000;
    /** The next-hours strip needs about 56 dp; below this widget height the map gets all the space. */
    static final int STRIP_MIN_HEIGHT_DP = 140, STRIP_DP = 56;
    private static final int[] COL = { R.id.h0, R.id.h1, R.id.h2, R.id.h3, R.id.h4, R.id.h5 };
    private static final int[][] CELL = {
        { R.id.h0_t, R.id.h0_i, R.id.h0_c, R.id.h0_r }, { R.id.h1_t, R.id.h1_i, R.id.h1_c, R.id.h1_r },
        { R.id.h2_t, R.id.h2_i, R.id.h2_c, R.id.h2_r }, { R.id.h3_t, R.id.h3_i, R.id.h3_c, R.id.h3_r },
        { R.id.h4_t, R.id.h4_i, R.id.h4_c, R.id.h4_r }, { R.id.h5_t, R.id.h5_i, R.id.h5_c, R.id.h5_r } };

    // Refresh state, guarded by RadarWidget.class. Requests that arrive while a refresh runs are
    // queued (pending) and the running thread does one more pass, instead of being dropped.
    private static boolean running, pending, pendingForce;

    @Override
    public void onReceive(Context context, Intent intent) {
        String a = intent.getAction();
        if (ACTION_REFRESH.equals(a)) {
            refresh(context, intent.getBooleanExtra(EXTRA_FORCE, false), goAsync());
            return;
        }
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            if (ids(context).length > 0) {
                schedule(context);
                refresh(context, true, goAsync()); // the widget's picture didn't survive this
            }
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        schedule(context);
        // Forced: with updatePeriodMillis=0 this only fires on add, boot, app update and restore,
        // when the widget may have no picture even though the radar frame hasn't changed.
        refresh(context, true, goAsync());
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager mgr, int id, Bundle opts) {
        refresh(context, false, goAsync()); // size is part of the key, so a resize re-renders
    }

    @Override
    public void onEnabled(Context context) { schedule(context); }

    @Override
    public void onDisabled(Context context) {
        ((AlarmManager) context.getSystemService(Context.ALARM_SERVICE)).cancel(refreshIntent(context, false));
    }

    static int[] ids(Context c) {
        return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, RadarWidget.class));
    }

    static PendingIntent refreshIntent(Context c, boolean force) {
        Intent i = new Intent(c, RadarWidget.class).setAction(ACTION_REFRESH).putExtra(EXTRA_FORCE, force);
        return PendingIntent.getBroadcast(c, force ? 1 : 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        // ELAPSED_REALTIME (no _WAKEUP): never wakes the device, delivered on next wake-up instead.
        am.setRepeating(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + INTERVAL_MS,
            INTERVAL_MS, refreshIntent(c, false));
    }

    /** Ask all widgets to refresh now (used by the app screen). */
    static void refreshNow(Context c) {
        c.sendBroadcast(new Intent(c, RadarWidget.class).setAction(ACTION_REFRESH).putExtra(EXTRA_FORCE, true));
    }

    private static RemoteViews baseViews(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        v.setOnClickPendingIntent(R.id.map, refreshIntent(c, true));
        v.setOnClickPendingIntent(R.id.time, refreshIntent(c, true));
        Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse(Radar.PWA_URL));
        v.setOnClickPendingIntent(R.id.open, PendingIntent.getActivity(c, 2, open, PendingIntent.FLAG_IMMUTABLE));
        return v;
    }

    private static void refresh(Context ctx, boolean force, PendingResult result) {
        Context c = ctx.getApplicationContext();
        int[] ids = ids(c);
        if (ids.length == 0) {
            result.finish();
            return;
        }
        AppWidgetManager mgr = AppWidgetManager.getInstance(c);
        if (force) showBusy(c, mgr, ids);
        synchronized (RadarWidget.class) {
            if (running) {
                pending = true;
                pendingForce |= force;
                result.finish(); // the running thread will do another pass
                return;
            }
            running = true;
        }
        new Thread(() -> {
            try {
                boolean f = force;
                // At most one extra pass, so the worst case (2 x 25 s) stays under the 60 s broadcast limit.
                for (int pass = 0; ; pass++) {
                    try {
                        work(c, mgr, ids(c), f);
                    } catch (RuntimeException e) {
                        showError(c, mgr, ids(c), "error");
                    }
                    synchronized (RadarWidget.class) {
                        if (!pending || pass >= 1) {
                            running = false;
                            pending = pendingForce = false;
                            break;
                        }
                        f = pendingForce;
                        pending = pendingForce = false;
                    }
                }
            } finally {
                result.finish();
            }
        }, "radar-refresh").start();
    }

    private static void showBusy(Context c, AppWidgetManager mgr, int[] ids) {
        RemoteViews busy = baseViews(c);
        busy.setViewVisibility(R.id.busy, View.VISIBLE);
        mgr.partiallyUpdateAppWidget(ids, busy);
    }

    private static void work(Context c, AppWidgetManager mgr, int[] ids, boolean force) {
        if (ids.length == 0) return;
        long deadline = SystemClock.elapsedRealtime() + BUDGET_MS;
        Radar.updateFromLastKnown(c);
        double[] loc = Radar.location(c);
        int zoom = Radar.zoom(c);
        // Forecast (cached for 30 min) is fetched alongside the radar frame list, never blocking it for long.
        Thread fc = new Thread(() -> Forecast.updateIfNeeded(c, loc[0], loc[1]), "forecast");
        fc.start();
        Radar.Frame frame;
        try {
            frame = Radar.latestFrame();
        } catch (Exception e) {
            showError(c, mgr, ids, "offline");
            return;
        }
        try {
            fc.join(Math.max(1, Math.min(8000, deadline - 12_000 - SystemClock.elapsedRealtime())));
        } catch (InterruptedException ignored) {
        }
        // The forecast stamp and the current hour are in the key, so the strip rolls forward on the hour.
        StringBuilder key = new StringBuilder(frame.template).append('|').append(Forecast.stamp(c))
            .append('|').append(System.currentTimeMillis() / 3_600_000).append('|').append(loc[0]).append('|')
            .append(loc[1]).append('|').append(zoom);
        int[][] sizes = new int[ids.length][];
        for (int i = 0; i < ids.length; i++) {
            sizes[i] = size(mgr, ids[i]);
            key.append('|').append(ids[i]).append(':').append(sizes[i][0]).append('x').append(sizes[i][1])
                .append('s').append(sizes[i][2]).append(sizes[i][3]);
        }
        if (!force && key.toString().equals(Radar.prefs(c).getString("lastKey", null))) {
            return; // nothing new since last render
        }
        if (SystemClock.elapsedRealtime() > deadline - 3000) {
            showError(c, mgr, ids, "slow network");
            return;
        }
        Radar.Renderer r = new Radar.Renderer(c, frame, loc[0], loc[1], zoom, deadline);
        boolean complete = true;
        try {
            String time = DateFormat.getTimeFormat(c).format(new Date(frame.time))
                + ("JMA".equals(frame.source) ? "" : " · " + frame.source);
            for (int i = 0; i < ids.length; i++) {
                Radar.Result res = r.render(sizes[i][0], sizes[i][1]);
                if (res == null) {
                    complete = false;
                    showError(c, mgr, new int[] { ids[i] }, "no data");
                    continue;
                }
                if (res.failedRadarTiles > 0) complete = false;
                RemoteViews v = baseViews(c);
                v.setImageViewBitmap(R.id.map, res.bitmap);
                v.setTextViewText(R.id.time, res.failedRadarTiles > 0 ? time + " · partial, tap to retry" : time);
                v.setViewVisibility(R.id.busy, View.GONE);
                setStrip(c, v, loc, sizes[i]);
                mgr.updateAppWidget(ids[i], v);
            }
            SharedPreferences.Editor e = Radar.prefs(c).edit().putLong("lastFrame", frame.time)
                .putString("lastSource", frame.source).putLong("lastRender", System.currentTimeMillis());
            // Only remember a complete render, so the next alarm retries missing radar tiles.
            if (complete) e.putString("lastKey", key.toString());
            else e.remove("lastKey");
            e.apply();
        } finally {
            r.close();
        }
    }

    private static void showError(Context c, AppWidgetManager mgr, int[] ids, String why) {
        RemoteViews v = baseViews(c);
        long last = Radar.prefs(c).getLong("lastFrame", 0);
        String t = last == 0 ? "" : DateFormat.getTimeFormat(c).format(new Date(last)) + " · ";
        v.setTextViewText(R.id.time, t + why + " · tap to retry");
        v.setViewVisibility(R.id.busy, View.GONE);
        mgr.partiallyUpdateAppWidget(ids, v);
    }

    /** Fills the next-hours strip (one column per ~46 dp of width), or hides it when there's no room or no data. */
    private static void setStrip(Context c, RemoteViews v, double[] loc, int[] size) {
        int cols = Math.max(3, Math.min(COL.length, size[2] / 46));
        List<Forecast.Hour> hs = size[3] == 1 ? Forecast.next(c, loc[0], loc[1], cols) : java.util.Collections.<Forecast.Hour>emptyList();
        if (hs.size() < 3) {
            v.setViewVisibility(R.id.hours, View.GONE);
            return;
        }
        v.setViewVisibility(R.id.hours, View.VISIBLE);
        for (int i = 0; i < COL.length; i++) {
            if (i >= hs.size()) {
                v.setViewVisibility(COL[i], View.GONE);
                continue;
            }
            Forecast.Hour h = hs.get(i);
            v.setViewVisibility(COL[i], View.VISIBLE);
            v.setTextViewText(CELL[i][0], i == 0 ? "Now" : h.localHour() + "時"); // 19時 = rain from 18:00 to 19:00
            v.setTextViewText(CELL[i][1], Forecast.icon(h.code, h.day));
            v.setTextViewText(CELL[i][2], Math.round(h.temp) + "°");
            String rain = h.mm >= 0.1 ? (h.mm < 10 ? String.format(java.util.Locale.ROOT, "%.1fmm", h.mm) : Math.round(h.mm) + "mm")
                : h.prob >= 0 ? h.prob + "%" : "";
            v.setTextViewText(CELL[i][3], rain);
        }
    }

    /**
     * Bitmap size matching the map area's shape, kept under the ~1 MB widget update limit.
     * Returns { width px, height px, widget width dp, 1 if the next-hours strip fits else 0 }.
     */
    private static int[] size(AppWidgetManager mgr, int id) {
        Bundle o = mgr.getAppWidgetOptions(id);
        int wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        boolean strip = hdp >= STRIP_MIN_HEIGHT_DP;
        if (strip) hdp -= STRIP_DP;
        double aspect = (wdp > 0 && hdp > 0) ? (double) wdp / hdp : 1.0;
        aspect = Math.max(0.33, Math.min(3.0, aspect));
        double pixels = 300_000; // RGB_565 => ~600 KB
        int w = (int) Math.round(Math.sqrt(pixels * aspect));
        int h = (int) Math.round(w / aspect);
        return new int[] { w, h, wdp > 0 ? wdp : 110, strip ? 1 : 0 };
    }
}
