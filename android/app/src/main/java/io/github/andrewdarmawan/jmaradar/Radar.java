package io.github.andrewdarmawan.jmaradar;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.location.Location;
import android.location.LocationManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Radar frame lookup, tile download and map rendering. Same data sources as the PWA: in Japan JMA's radar on GSI's
 * map; anywhere else (Australia in particular) RainViewer's radar on a CARTO/OpenStreetMap map, as the BoM has no
 * public radar tiles any more.
 */
final class Radar {
    static final String PWA_URL = "https://andrewdarmawan.github.io/jma-radar/";
    static final String JMA = "https://www.jma.go.jp/bosai/jmatile/data/nowc/";
    static final String BASE = "https://cyberjapandata.gsi.go.jp/xyz/pale/%d/%d/%d.png";
    static final String BASE_OSM = "https://a.basemaps.cartocdn.com/light_all/%d/%d/%d.png";
    static final String RAINVIEWER = "https://api.rainviewer.com/public/weather-maps.json";
    static final double DEFAULT_LAT = 35.681, DEFAULT_LON = 139.767; // Tokyo station
    static final int DEFAULT_ZOOM = 9;
    private static final String UA = "JMARadarWidget/1.0 (Android)";
    private static final long BASE_CACHE_MS = 30L * 24 * 3600 * 1000;

    /** A radar frame: tile URL template with {z}/{x}/{y}, observation time and max native zoom. */
    static final class Frame {
        final String template, source;
        final long time;
        final int maxNative;
        final boolean evenZoomOnly;
        Frame(String template, long time, int maxNative, boolean evenZoomOnly, String source) {
            this.template = template; this.time = time; this.maxNative = maxNative;
            this.evenZoomOnly = evenZoomOnly; this.source = source;
        }
        int nativeZoom(int z) {
            int n = Math.min(z, maxNative);
            if (evenZoomOnly && (n & 1) == 1) n--;
            return n;
        }
        String url(int z, int x, int y) {
            return template.replace("{z}", "" + z).replace("{x}", "" + x).replace("{y}", "" + y);
        }
    }

    // ---------------- settings ----------------

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("radar", Context.MODE_PRIVATE);
    }

    static double[] location(Context c) {
        SharedPreferences p = prefs(c);
        return new double[] {
            Double.longBitsToDouble(p.getLong("lat", Double.doubleToLongBits(DEFAULT_LAT))),
            Double.longBitsToDouble(p.getLong("lon", Double.doubleToLongBits(DEFAULT_LON)))
        };
    }

    static boolean hasLocation(Context c) { return prefs(c).contains("lat"); }

    static void saveLocation(Context c, double lat, double lon, long when) {
        prefs(c).edit()
            .putLong("lat", Double.doubleToLongBits(lat))
            .putLong("lon", Double.doubleToLongBits(lon))
            .putLong("locTime", when)
            .apply();
    }

    /** Japan gets JMA data; same box as the PWA's Japan region. */
    static boolean inJapan(double lat, double lon) {
        return lat > 20 && lat < 46.5 && lon > 122 && lon < 154;
    }

    /** Same box as the PWA's Australia region (only used for labels; everything outside Japan uses global data). */
    static boolean inAustralia(double lat, double lon) {
        return lat > -45 && lat < -9 && lon > 112 && lon < 155;
    }

    static int zoom(Context c) { return prefs(c).getInt("zoom", DEFAULT_ZOOM); }

    static boolean hasLocationPermission(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Cheap, no-power location update from whatever the phone already knows (may be null in background). */
    static void updateFromLastKnown(Context c) {
        if (!hasLocationPermission(c)) return;
        try {
            LocationManager lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
            Location best = null;
            for (String prov : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(prov);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null && best.getTime() > prefs(c).getLong("locTime", 0)) {
                saveLocation(c, best.getLatitude(), best.getLongitude(), best.getTime());
            }
        } catch (SecurityException | IllegalArgumentException ignored) {
        }
    }

    // ---------------- network ----------------

    static byte[] get(String url) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(5000);
        con.setReadTimeout(6000);
        con.setUseCaches(false);
        con.setRequestProperty("User-Agent", UA);
        try {
            int code = con.getResponseCode();
            if (code == 404) return null; // e.g. no tile for that area
            if (code != 200) throw new IOException("HTTP " + code + " " + url);
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            con.disconnect();
        }
    }

    static long jmaTime(String s) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)) - 1,
            Integer.parseInt(s.substring(6, 8)), Integer.parseInt(s.substring(8, 10)),
            Integer.parseInt(s.substring(10, 12)));
        return c.getTimeInMillis();
    }

    static Frame latestJma() throws Exception {
        byte[] b = get(JMA + "targetTimes_N1.json");
        if (b == null) throw new IOException("no targetTimes");
        JSONArray a = new JSONArray(new String(b, "UTF-8"));
        String best = null;
        for (int i = 0; i < a.length(); i++) {
            JSONObject t = a.getJSONObject(i);
            String bt = t.getString("basetime"), vt = t.getString("validtime");
            if (!bt.equals(vt)) continue;
            JSONArray el = t.optJSONArray("elements");
            if (el != null && !el.toString().contains("\"hrpns\"")) continue;
            if (best == null || vt.compareTo(best) > 0) best = vt;
        }
        if (best == null) throw new IOException("no JMA frames");
        return new Frame(JMA + best + "/none/" + best + "/surf/hrpns/{z}/{x}/{y}.png",
            jmaTime(best), 10, true, "JMA");
    }

    static Frame latestRainViewer() throws Exception {
        byte[] b = get(RAINVIEWER);
        if (b == null) throw new IOException("no RainViewer index");
        JSONObject j = new JSONObject(new String(b, "UTF-8"));
        JSONArray past = j.getJSONObject("radar").getJSONArray("past");
        JSONObject f = past.getJSONObject(past.length() - 1);
        return new Frame(j.getString("host") + f.getString("path") + "/256/{z}/{x}/{y}/2/1_1.png",
            f.getLong("time") * 1000, 7, false, "RainViewer");
    }

    /** Japan: JMA, falling back to RainViewer. Elsewhere: RainViewer (JMA's tiles only cover Japan). */
    static Frame latestFrame(boolean japan) throws Exception {
        if (!japan) return latestRainViewer();
        try {
            return latestJma();
        } catch (Exception e) {
            return latestRainViewer();
        }
    }

    // ---------------- rendering ----------------

    /** A rendered widget image, plus how many radar tiles could not be loaded. */
    static final class Result {
        final Bitmap bitmap;
        final int failedRadarTiles;
        Result(Bitmap bitmap, int failedRadarTiles) { this.bitmap = bitmap; this.failedRadarTiles = failedRadarTiles; }
    }

    /** Downloads (or reads from cache) every tile needed, then draws base map + radar + "you are here". */
    static final class Renderer {
        final Context ctx;
        final Frame frame;
        final boolean japan; // base map: GSI in Japan, CARTO/OpenStreetMap elsewhere
        final double lat, lon;
        final int zoom;
        final long deadline; // SystemClock.elapsedRealtime() by which every tile wait must end
        private final ExecutorService pool = Executors.newFixedThreadPool(6);
        private final Map<String, Future<Bitmap>> tiles = new HashMap<>();

        Renderer(Context ctx, Frame frame, double lat, double lon, int zoom, long deadline) {
            this.ctx = ctx; this.frame = frame; this.lat = lat; this.lon = lon; this.zoom = zoom;
            this.deadline = deadline;
            this.japan = inJapan(lat, lon);
        }

        void close() { pool.shutdownNow(); }

        private Future<Bitmap> tile(boolean base, int z, int x, int y) {
            String key = (base ? "b/" : "r/") + z + "/" + x + "/" + y;
            Future<Bitmap> f = tiles.get(key);
            if (f == null) {
                f = pool.submit(() -> base ? baseTile(z, x, y) : decode(get(frame.url(z, x, y))));
                tiles.put(key, f);
            }
            return f;
        }

        private Bitmap baseTile(int z, int x, int y) throws IOException {
            File dir = new File(ctx.getCacheDir(), japan ? "base" : "base-osm");
            File file = new File(dir, z + "_" + x + "_" + y + ".png");
            if (file.exists() && System.currentTimeMillis() - file.lastModified() < BASE_CACHE_MS) {
                Bitmap bm = BitmapFactory.decodeFile(file.getPath());
                if (bm != null) return bm;
            }
            byte[] b = get(String.format(java.util.Locale.ROOT, japan ? BASE : BASE_OSM, z, x, y));
            if (b == null) return null;
            dir.mkdirs();
            File tmp = new File(dir, file.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) { out.write(b); }
            tmp.renameTo(file);
            return decode(b);
        }

        private static Bitmap decode(byte[] b) {
            return b == null ? null : BitmapFactory.decodeByteArray(b, 0, b.length);
        }

        /** World pixel coordinate (256px tiles) of the location at zoom z. */
        private double[] worldPx(int z) {
            double n = Math.pow(2, z) * 256;
            double r = Math.toRadians(Math.max(-85, Math.min(85, lat)));
            return new double[] {
                (lon + 180) / 360 * n,
                (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n
            };
        }

        /** Tiles for one layer drawn at its native zoom and scaled up to the view zoom. */
        private List<Object[]> plan(boolean base, int w, int h) {
            int nz = base ? Math.min(zoom, 18) : frame.nativeZoom(zoom);
            double s = Math.pow(2, zoom - nz);
            double[] c = worldPx(nz);
            double left = c[0] - w / 2.0 / s, top = c[1] - h / 2.0 / s;
            int x0 = (int) Math.floor(left / 256), x1 = (int) Math.floor((left + w / s) / 256);
            int y0 = (int) Math.floor(top / 256), y1 = (int) Math.floor((top + h / s) / 256);
            int max = 1 << nz;
            List<Object[]> out = new ArrayList<>();
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    if (y < 0 || y >= max) continue;
                    int wx = ((x % max) + max) % max;
                    RectF dst = new RectF((float) ((x * 256 - left) * s), (float) ((y * 256 - top) * s),
                        (float) (((x + 1) * 256 - left) * s), (float) (((y + 1) * 256 - top) * s));
                    out.add(new Object[] { tile(base, nz, wx, y), dst });
                }
            }
            return out;
        }

        /**
         * Returns null if not a single radar tile could be loaded (so we don't show a misleading empty map).
         * wdp is the map's width on screen in dp (0 if unknown), used to keep the credit clear of the ↗ button.
         */
        Result render(int w, int h, int wdp) {
            List<Object[]> basePlan = plan(true, w, h);
            List<Object[]> radarPlan = plan(false, w, h);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
            Canvas cv = new Canvas(out);
            cv.drawColor(Color.rgb(0xdf, 0xe6, 0xee));
            Paint smooth = new Paint(Paint.FILTER_BITMAP_FLAG);
            for (Object[] t : basePlan) {
                try {
                    Bitmap bm = waitFor(t[0]);
                    if (bm != null) cv.drawBitmap(bm, null, (RectF) t[1], smooth);
                } catch (Exception ignored) { // base map gaps are harmless
                }
            }
            // Nearest-neighbour keeps JMA's 1 km cells crisp when scaled up. RainViewer tiles stop at zoom 7, so at
            // widget zooms they are scaled 2-16x: smooth them, as the PWA does, rather than show big blocks.
            Paint radar = "JMA".equals(frame.source) ? new Paint() : new Paint(Paint.FILTER_BITMAP_FLAG);
            radar.setAlpha(205);
            int got = 0, failed = 0;
            for (Object[] t : radarPlan) {
                try {
                    Bitmap bm = waitFor(t[0]);
                    got++;
                    if (bm != null) cv.drawBitmap(bm, null, (RectF) t[1], radar);
                } catch (Exception e) {
                    failed++;
                }
            }
            if (got == 0 && failed > 0) return null;

            // source credit, top-left (bottom has the time label, top-right the open button)
            Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
            txt.setTextSize(Math.max(10f, h / 32f));
            String credit = ("JMA".equals(frame.source) ? "気象庁" : frame.source)
                + (japan ? " / 地理院タイル" : " / © OpenStreetMap © CARTO");
            // inset so the rounded corner (clipToOutline) doesn't clip the first character
            float tx = Math.max(8, w / 28f);
            // The ↗ button takes 44 dp (36 + margin) at the top right; shrink a long credit to fit before it.
            float avail = w - tx - (wdp > 0 ? w * 48f / wdp : w * 0.2f);
            float tw = txt.measureText(credit);
            if (tw > avail && avail > 0) txt.setTextSize(txt.getTextSize() * avail / tw);
            float ty = txt.getTextSize() + Math.max(4, h / 60f);
            txt.setStyle(Paint.Style.STROKE);
            txt.setStrokeWidth(3);
            txt.setColor(0xCCFFFFFF);
            cv.drawText(credit, tx, ty, txt);
            txt.setStyle(Paint.Style.FILL);
            txt.setColor(0xFF333333);
            cv.drawText(credit, tx, ty, txt);

            // you-are-here dot
            float cx = w / 2f, cy = h / 2f, d = Math.max(w, h) / 70f + 3;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x66000000);
            cv.drawCircle(cx, cy + 1, d + 3, p);
            p.setColor(Color.WHITE);
            cv.drawCircle(cx, cy, d + 2, p);
            p.setColor(Color.rgb(0x19, 0x76, 0xd2));
            cv.drawCircle(cx, cy, d - 1, p);
            return new Result(out, failed);
        }

        /** Waits for a tile, but never past the refresh deadline. Throws if it failed or timed out. */
        @SuppressWarnings("unchecked")
        private Bitmap waitFor(Object f) throws Exception {
            long left = Math.max(1, deadline - android.os.SystemClock.elapsedRealtime());
            return ((Future<Bitmap>) f).get(left, TimeUnit.MILLISECONDS);
        }
    }

    private Radar() { }
}
