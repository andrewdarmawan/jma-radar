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
        Radar.Frame frame;
        try {
            frame = Radar.latestFrame();
        } catch (Exception e) {
            showError(c, mgr, ids, "offline");
            return;
        }
        StringBuilder key = new StringBuilder(frame.template).append('|').append(loc[0]).append('|')
            .append(loc[1]).append('|').append(zoom);
        int[][] sizes = new int[ids.length][];
        for (int i = 0; i < ids.length; i++) {
            sizes[i] = size(mgr, ids[i]);
            key.append('|').append(ids[i]).append(':').append(sizes[i][0]).append('x').append(sizes[i][1]);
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

    /** Bitmap size matching the widget's shape, kept under the ~1 MB widget update limit. */
    private static int[] size(AppWidgetManager mgr, int id) {
        Bundle o = mgr.getAppWidgetOptions(id);
        int wdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int hdp = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
        double aspect = (wdp > 0 && hdp > 0) ? (double) wdp / hdp : 1.0;
        aspect = Math.max(0.33, Math.min(3.0, aspect));
        double pixels = 300_000; // RGB_565 => ~600 KB
        int w = (int) Math.round(Math.sqrt(pixels * aspect));
        int h = (int) Math.round(w / aspect);
        return new int[] { w, h };
    }
}
