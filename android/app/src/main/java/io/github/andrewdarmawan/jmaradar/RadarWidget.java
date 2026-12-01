package io.github.andrewdarmawan.jmaradar;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.format.DateFormat;
import android.view.View;
import android.widget.RemoteViews;

import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Home screen widget. Refreshes every 5 minutes with its own non-wakeup alarm, so it never wakes
 * the phone: while the screen is off (Doze) the alarm waits, and fires as soon as the phone wakes.
 * Tapping the map refreshes immediately; the corner button opens the full radar PWA.
 */
public class RadarWidget extends AppWidgetProvider {
    static final String ACTION_REFRESH = "io.github.andrewdarmawan.jmaradar.REFRESH";
    static final String EXTRA_FORCE = "force";
    private static final long INTERVAL_MS = 5 * 60 * 1000;
    private static final AtomicBoolean running = new AtomicBoolean(false);

    @Override
    public void onReceive(Context context, Intent intent) {
        if (ACTION_REFRESH.equals(intent.getAction())) {
            refresh(context, intent.getBooleanExtra(EXTRA_FORCE, false), goAsync());
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager mgr, int[] ids) {
        schedule(context);
        refresh(context, true, goAsync());
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager mgr, int id, Bundle opts) {
        refresh(context, true, goAsync()); // size changed: re-render to the new shape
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
        if (ids.length == 0 || !running.compareAndSet(false, true)) {
            result.finish();
            return;
        }
        AppWidgetManager mgr = AppWidgetManager.getInstance(c);
        if (force) {
            RemoteViews busy = baseViews(c);
            busy.setViewVisibility(R.id.busy, View.VISIBLE);
            mgr.partiallyUpdateAppWidget(ids, busy);
        }
        new Thread(() -> {
            try {
                work(c, mgr, ids, force);
            } finally {
                running.set(false);
                result.finish();
            }
        }, "radar-refresh").start();
    }

    private static void work(Context c, AppWidgetManager mgr, int[] ids, boolean force) {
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
        String key = frame.template + "|" + loc[0] + "|" + loc[1] + "|" + zoom;
        if (!force && key.equals(Radar.prefs(c).getString("lastKey", null))) {
            return; // nothing new since last render
        }
        Radar.Renderer r = new Radar.Renderer(c, frame, loc[0], loc[1], zoom);
        try {
            String label = DateFormat.getTimeFormat(c).format(new Date(frame.time))
                + ("JMA".equals(frame.source) ? "" : " · " + frame.source);
            for (int id : ids) {
                int[] wh = size(mgr, id);
                Bitmap bm = r.render(wh[0], wh[1]);
                if (bm == null) {
                    showError(c, mgr, new int[] { id }, "no data");
                    continue;
                }
                RemoteViews v = baseViews(c);
                v.setImageViewBitmap(R.id.map, bm);
                v.setTextViewText(R.id.time, label);
                v.setViewVisibility(R.id.busy, View.GONE);
                mgr.updateAppWidget(id, v);
            }
            Radar.prefs(c).edit().putString("lastKey", key).putLong("lastFrame", frame.time)
                .putString("lastSource", frame.source).putLong("lastRender", System.currentTimeMillis()).apply();
        } catch (Exception e) {
            showError(c, mgr, ids, "error");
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
