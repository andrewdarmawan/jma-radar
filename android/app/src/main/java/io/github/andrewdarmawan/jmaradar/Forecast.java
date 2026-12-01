package io.github.andrewdarmawan.jmaradar;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Next few hours for the widget's strip, from Open-Meteo (same sources as the PWA): temperature,
 * rain amount and weather from JMA's MSM via models=jma_seamless, rain chance from Open-Meteo's
 * default blend (JMA's models have none). Cached in prefs and refetched every 30 minutes or after
 * moving, so the 5-minute radar refresh costs nothing extra.
 */
final class Forecast {
    private static final String OM = "https://api.open-meteo.com/v1/forecast";
    private static final long MAX_AGE_MS = 30 * 60 * 1000;
    private static final long STALE_MS = 6 * 3600 * 1000;

    /** One hour: t is the END of the hour in Unix seconds (Open-Meteo's precipitation is for the hour before t). */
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
    }

    /** Fetch if the cache is old or for another place; never throws. Call from a background thread. */
    static void updateIfNeeded(Context c, double lat, double lon) {
        SharedPreferences p = Radar.prefs(c);
        long at = p.getLong("fcAt", 0);
        boolean same = Math.abs(p.getFloat("fcLat", 999) - lat) < 0.02 && Math.abs(p.getFloat("fcLon", 999) - lon) < 0.02;
        if (same && System.currentTimeMillis() - at < MAX_AGE_MS) return;
        try {
            String q = String.format(Locale.ROOT, "latitude=%.2f&longitude=%.2f&timezone=auto&timeformat=unixtime&forecast_hours=10",
                lat, lon);
            JSONObject m = json(OM + "?" + q + "&models=jma_seamless&hourly=temperature_2m,precipitation,weather_code,is_day");
            JSONObject pr = null;
            try {
                pr = json(OM + "?" + q + "&hourly=precipitation_probability");
            } catch (Exception ignored) { // rain chance is optional
            }
            JSONObject h = m.getJSONObject("hourly");
            JSONArray time = h.getJSONArray("time"), temp = h.getJSONArray("temperature_2m"),
                mm = h.getJSONArray("precipitation"), code = h.getJSONArray("weather_code"), day = h.getJSONArray("is_day");
            JSONArray pt = pr == null ? null : pr.getJSONObject("hourly").getJSONArray("time");
            JSONArray pp = pr == null ? null : pr.getJSONObject("hourly").getJSONArray("precipitation_probability");
            JSONArray out = new JSONArray();
            for (int i = 0; i < time.length(); i++) {
                long t = time.getLong(i);
                int prob = -1;
                if (pt != null) for (int k = 0; k < pt.length(); k++) if (pt.getLong(k) == t && !pp.isNull(k)) prob = pp.getInt(k);
                if (temp.isNull(i)) continue;
                out.put(new JSONArray().put(t).put(temp.getDouble(i)).put(mm.optDouble(i, 0)).put(code.optInt(i, -1))
                    .put(prob).put(day.optInt(i, 1)));
            }
            p.edit().putString("fc", out.toString()).putInt("fcOff", m.optInt("utc_offset_seconds", 9 * 3600))
                .putLong("fcAt", System.currentTimeMillis()).putFloat("fcLat", (float) lat).putFloat("fcLon", (float) lon).apply();
        } catch (Exception ignored) { // keep the old forecast; the strip hides once it is too old
        }
    }

    /** Up to n hours starting with the hour in progress, or an empty list if there is no usable forecast. */
    static List<Hour> next(Context c, double lat, double lon, int n) {
        SharedPreferences p = Radar.prefs(c);
        List<Hour> out = new ArrayList<>();
        boolean same = Math.abs(p.getFloat("fcLat", 999) - lat) < 0.02 && Math.abs(p.getFloat("fcLon", 999) - lon) < 0.02;
        if (!same || System.currentTimeMillis() - p.getLong("fcAt", 0) > STALE_MS) return out;
        try {
            JSONArray a = new JSONArray(p.getString("fc", "[]"));
            int off = p.getInt("fcOff", 9 * 3600);
            long now = System.currentTimeMillis() / 1000;
            for (int i = 0; i < a.length() && out.size() < n; i++) {
                JSONArray r = a.getJSONArray(i);
                if (r.getLong(0) <= now) continue;
                out.add(new Hour(r.getLong(0), off, r.getDouble(1), r.getDouble(2), r.getInt(3), r.getInt(4), r.getInt(5) != 0));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Fetch time of the cached forecast, for the widget's re-render key. */
    static long stamp(Context c) { return Radar.prefs(c).getLong("fcAt", 0); }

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
