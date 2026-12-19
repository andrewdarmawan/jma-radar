package io.github.andrewdarmawan.jmaradar;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Next few hours for the widget's strip, from Open-Meteo (same sources as the PWA). In Japan: temperature,
 * rain amount and weather from JMA's MSM via models=jma_seamless, rain chance from Open-Meteo's
 * default blend (JMA's models have none). Elsewhere (e.g. Australia) everything comes from the default
 * blend. Cached in prefs and refetched every 30 minutes or after moving, so the 5-minute radar refresh costs nothing extra.
 */
final class Forecast {
    private static final String OM = "https://api.open-meteo.com/v1/forecast";
    private static final long MAX_AGE_MS = 30 * 60 * 1000;
    private static final long STALE_MS = 6 * 3600 * 1000;
    /** After a failed fetch for the same place, wait this long before trying again. */
    private static final long RETRY_MS = 30 * 60 * 1000, RETRY_EMPTY_MS = 4 * 60 * 1000;
    private static final AtomicBoolean inflight = new AtomicBoolean();

    /** One hour: t is the START of the hour in Unix seconds; temp/day are at t, rain/chance/code cover t..t+1h. */
    static final class Hour {
        final long t;
        final int offset; // place's UTC offset, seconds
        final double temp, mm;
        final int code, prob; // prob = -1 when unknown
        final boolean day;
        Hour(long t, int offset, double temp, double mm, int code, int prob, boolean day) {
            this.t = t; this.offset = offset; this.temp = temp; this.mm = mm; this.code = code; this.prob = prob; this.day = day;
        }
        int localHour() { return (int) (((t + offset) % 86400 + 86400) % 86400 / 3600); }
        /** "19時", or the date ("12/2") for the column starting at midnight, as in the PWA. */
        String label() {
            int h = localHour();
            if (h != 0) return h + "時";
            java.util.Calendar cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
            cal.setTimeInMillis((t + offset) * 1000);
            return (cal.get(java.util.Calendar.MONTH) + 1) + "/" + cal.get(java.util.Calendar.DAY_OF_MONTH);
        }
    }

    private static boolean samePlace(SharedPreferences p, String prefix, double lat, double lon) {
        // fcJp: which models the cached forecast came from (older caches have none and were JMA).
        if (prefix.equals("fc") && p.getBoolean("fcJp", true) != Radar.inJapan(lat, lon)) return false;
        return Math.abs(p.getFloat(prefix + "Lat", 999) - lat) < 0.02 && Math.abs(p.getFloat(prefix + "Lon", 999) - lon) < 0.02;
    }

    /**
     * Starts a background fetch if the cache is old or for another place, unless one is already running or the
     * last attempt for this place failed less than 30 minutes ago. Returns the thread, or null if nothing started.
     */
    static Thread startIfNeeded(Context c, double lat, double lon) {
        SharedPreferences p = Radar.prefs(c);
        long now = System.currentTimeMillis();
        if (samePlace(p, "fc", lat, lon) && now - p.getLong("fcHAt", 0) < MAX_AGE_MS) return null;
        // With nothing to show yet (e.g. right after airplane mode), retry on the next 5-minute refresh.
        long retry = next(c, lat, lon, 3).size() < 3 ? RETRY_EMPTY_MS : RETRY_MS;
        if (samePlace(p, "fcTry", lat, lon) && now - p.getLong("fcTry", 0) < retry) return null;
        if (!inflight.compareAndSet(false, true)) return null;
        p.edit().putLong("fcTry", now).putFloat("fcTryLat", (float) lat).putFloat("fcTryLon", (float) lon).apply();
        Thread t = new Thread(() -> {
            try {
                fetch(c, lat, lon);
            } finally {
                inflight.set(false);
            }
        }, "forecast");
        t.start();
        return t;
    }

    /** Never throws; on failure the old forecast stays (the strip hides once it is too old). */
    private static void fetch(Context c, double lat, double lon) {
        SharedPreferences p = Radar.prefs(c);
        try {
            String q = String.format(Locale.ROOT, "latitude=%.2f&longitude=%.2f&timezone=auto&timeformat=unixtime&forecast_hours=11",
                lat, lon);
            // Both requests run at once; the rain chance one is optional.
            FutureTask<JSONObject> chance = new FutureTask<>(() -> json(OM + "?" + q + "&hourly=precipitation_probability"));
            new Thread(chance, "forecast-chance").start();
            boolean jp = Radar.inJapan(lat, lon);
            JSONObject m = json(OM + "?" + q + (jp ? "&models=jma_seamless" : "") + "&current=temperature_2m,is_day&hourly=temperature_2m,precipitation,weather_code,is_day");
            JSONObject pr = null;
            try {
                pr = chance.get(); // bounded by the HTTP timeouts in Radar.get
            } catch (Exception ignored) {
            }
            JSONObject h = m.getJSONObject("hourly");
            JSONArray time = h.getJSONArray("time"), temp = h.getJSONArray("temperature_2m"),
                mm = h.getJSONArray("precipitation"), code = h.getJSONArray("weather_code"), day = h.getJSONArray("is_day");
            JSONArray pt = pr == null ? null : pr.getJSONObject("hourly").getJSONArray("time");
            JSONArray pp = pr == null ? null : pr.getJSONObject("hourly").getJSONArray("precipitation_probability");
            JSONArray out = new JSONArray();
            // Rows start at the current hour. Temperature and is_day are instants at t; precipitation, its chance and
            // the weather code are for the preceding hour, so the values for t..t+1h are on the next row.
            for (int i = 0; i + 1 < time.length(); i++) {
                long t = time.getLong(i);
                int prob = -1;
                if (pt != null) for (int k = 0; k < pt.length(); k++) if (pt.getLong(k) == t + 3600 && !pp.isNull(k)) prob = pp.getInt(k);
                if (temp.isNull(i)) continue;
                out.put(new JSONArray().put(t).put(temp.getDouble(i)).put(mm.optDouble(i + 1, 0)).put(code.optInt(i + 1, -1))
                    .put(prob).put(day.optInt(i, 1)));
            }
            // Latest 15-minute temperature for the "Now" column, used while it is for the hour in progress.
            JSONObject cur = m.optJSONObject("current");
            SharedPreferences.Editor ed = p.edit();
            if (cur != null && !cur.isNull("temperature_2m")) {
                ed.putLong("fcCurT", cur.optLong("time")).putFloat("fcCurTemp", (float) cur.getDouble("temperature_2m"))
                    .putInt("fcCurDay", cur.optInt("is_day", -1));
            } else {
                ed.remove("fcCurT");
            }
            ed.putString("fcH", out.toString()).putInt("fcOff", m.optInt("utc_offset_seconds", 9 * 3600))
                .putLong("fcHAt", System.currentTimeMillis()).putFloat("fcLat", (float) lat).putFloat("fcLon", (float) lon).putBoolean("fcJp", jp).apply();
        } catch (Exception ignored) {
        }
    }

    /** Up to n hours starting with the hour in progress, or an empty list if there is no usable forecast. */
    static List<Hour> next(Context c, double lat, double lon, int n) {
        SharedPreferences p = Radar.prefs(c);
        List<Hour> out = new ArrayList<>();
        if (!samePlace(p, "fc", lat, lon) || System.currentTimeMillis() - p.getLong("fcHAt", 0) > STALE_MS) return out;
        try {
            JSONArray a = new JSONArray(p.getString("fcH", "[]"));
            int off = p.getInt("fcOff", 9 * 3600);
            long now = System.currentTimeMillis() / 1000;
            for (int i = 0; i < a.length() && out.size() < n; i++) {
                JSONArray r = a.getJSONArray(i);
                long t = r.getLong(0);
                if (t + 3600 <= now) continue; // keep the hour in progress
                double temp = r.getDouble(1);
                boolean day = r.getInt(5) != 0;
                long ct = p.getLong("fcCurT", 0);
                if (out.isEmpty() && ct >= t && ct < t + 3600) { // "Now": current value instead of the top of the hour
                    temp = p.getFloat("fcCurTemp", (float) temp);
                    int cd = p.getInt("fcCurDay", -1);
                    if (cd >= 0) day = cd != 0;
                }
                out.add(new Hour(t, off, temp, r.getDouble(2), r.getInt(3), r.getInt(4), day));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Fetch time of the cached forecast, for the widget's re-render key. */
    static long stamp(Context c) { return Radar.prefs(c).getLong("fcHAt", 0); }

    /** WMO weather code to emoji, same mapping as the PWA. */
    static String icon(int c, boolean day) {
        if (c < 0) return "";
        if (c <= 1) return day ? "☀️" : "🌙";
        if (c == 2) return day ? "⛅" : "☁️";
        if (c == 3) return "☁️";
        if (c <= 48) return "🌫️";
        if (c <= 55) return day ? "🌦️" : "🌧️";
        if (c <= 67) return "🌧️";
        if (c <= 77) return "🌨️";
        if (c <= 82) return day ? "🌦️" : "🌧️";
        if (c <= 86) return "🌨️";
        return "⛈️";
    }

    private static JSONObject json(String url) throws Exception {
        byte[] b = Radar.get(url);
        if (b == null) throw new java.io.IOException("404");
        return new JSONObject(new String(b, "UTF-8"));
    }

    private Forecast() { }
}
