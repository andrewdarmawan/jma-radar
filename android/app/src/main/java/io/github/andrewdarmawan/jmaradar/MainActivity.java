package io.github.andrewdarmawan.jmaradar;

import android.Manifest;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Date;
import java.util.Locale;

/** Small settings screen: location, zoom, add widget, open the full radar map. */
public class MainActivity extends Activity {
    private static final int REQ_LOC = 1;
    private static final int[] ZOOMS = { 8, 9, 10, 11 };
    private static final String[] ZOOM_LABELS = {
        "Region (about 250 km across)", "Area (about 130 km)", "Local (about 65 km)", "Close (about 30 km)"
    };
    private TextView status;
    private boolean asked;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        col.setPadding(pad, pad, pad, pad);

        TextView title = text("雨雲 Radar", 24);
        title.setTextColor(Color.BLACK);
        col.addView(title);
        status = text("", 15);
        status.setPadding(0, dp(10), 0, dp(14));
        col.addView(status);

        col.addView(button("Add widget to home screen", v -> pinWidget()));
        col.addView(button("Use my current location", v -> askOrLocate(true)));
        col.addView(button("Refresh widget now", v -> RadarWidget.refreshNow(this)));
        col.addView(button("Open full radar map", v ->
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Radar.PWA_URL)))));

        TextView zt = text("Widget map size", 17);
        zt.setPadding(0, dp(18), 0, dp(4));
        col.addView(zt);
        RadioGroup rg = new RadioGroup(this);
        int cur = Radar.zoom(this);
        for (int i = 0; i < ZOOMS.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + ZOOMS[i]);
            rb.setText(ZOOM_LABELS[i]);
            rb.setTextSize(15);
            rg.addView(rb);
            if (ZOOMS[i] == cur) rb.setChecked(true);
        }
        rg.setOnCheckedChangeListener((g, id) -> {
            Radar.prefs(this).edit().putInt("zoom", id - 1000).apply();
            RadarWidget.refreshNow(this);
        });
        col.addView(rg);

        TextView help = text("Tap the widget map to refresh it. The ↗ button opens the full map with "
            + "animation and forecast. The widget updates itself about every 5 minutes while the screen "
            + "is on, and catches up when you unlock. Your location is updated whenever you open this app.", 13);
        help.setPadding(0, dp(18), 0, 0);
        col.addView(help);

        ScrollView sv = new ScrollView(this);
        sv.setFitsSystemWindows(true);
        sv.setBackgroundColor(Color.WHITE);
        sv.addView(col);
        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        showStatus();
        askOrLocate(false);
    }

    private void askOrLocate(boolean userAsked) {
        if (Radar.hasLocationPermission(this)) {
            locate();
        } else if (userAsked || !asked) {
            asked = true;
            requestPermissions(new String[] { Manifest.permission.ACCESS_COARSE_LOCATION }, REQ_LOC);
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        if (req == REQ_LOC && Radar.hasLocationPermission(this)) locate();
        else showStatus();
    }

    @SuppressWarnings("deprecation")
    private void locate() {
        LocationManager lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        double[] before = Radar.location(this);
        boolean hadLocation = Radar.hasLocation(this);
        Radar.updateFromLastKnown(this);
        if ((!hadLocation && Radar.hasLocation(this)) || moved(before, Radar.location(this))) RadarWidget.refreshNow(this);
        showStatus();
        String prov = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER
            : lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? LocationManager.GPS_PROVIDER : null;
        if (prov == null) {
            status.append("\nLocation is turned off on this phone.");
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(prov, null, getMainExecutor(), this::gotLocation);
            } else {
                lm.requestSingleUpdate(prov, new LocationListener() {
                    @Override public void onLocationChanged(Location l) { gotLocation(l); }
                    @Override public void onStatusChanged(String p, int s, Bundle e) { }
                    @Override public void onProviderEnabled(String p) { }
                    @Override public void onProviderDisabled(String p) { }
                }, Looper.getMainLooper());
            }
        } catch (SecurityException ignored) {
        }
    }

    private void gotLocation(Location l) {
        if (l == null) return;
        boolean moved = !Radar.hasLocation(this)
            || moved(Radar.location(this), new double[] { l.getLatitude(), l.getLongitude() });
        Radar.saveLocation(this, l.getLatitude(), l.getLongitude(), System.currentTimeMillis());
        showStatus();
        if (moved) RadarWidget.refreshNow(this);
    }

    private static boolean moved(double[] a, double[] b) {
        return Math.abs(a[0] - b[0]) > 0.005 || Math.abs(a[1] - b[1]) > 0.005;
    }

    private void showStatus() {
        StringBuilder s = new StringBuilder();
        if (Radar.hasLocation(this)) {
            double[] loc = Radar.location(this);
            s.append(String.format(Locale.ROOT, "Location: %.3f, %.3f", loc[0], loc[1]));
            s.append(Radar.inJapan(loc[0], loc[1]) ? "\nData: Japan (JMA radar and forecast)"
                : (Radar.inAustralia(loc[0], loc[1]) ? "\nData: Australia" : "\nData: outside Japan")
                    + " (RainViewer radar, Open-Meteo forecast)");
        } else {
            s.append("Location: not set yet (showing Tokyo).");
        }
        if (!Radar.hasLocationPermission(this)) s.append("\nLocation permission is off. Tap \"Use my current location\".");
        long frame = Radar.prefs(this).getLong("lastFrame", 0);
        if (frame > 0) {
            s.append("\nWidget shows radar from ").append(DateFormat.getTimeFormat(this).format(new Date(frame)))
                .append(" (").append(Radar.prefs(this).getString("lastSource", "JMA")).append(")");
        }
        if (RadarWidget.ids(this).length == 0) s.append("\nNo widget on the home screen yet.");
        status.setText(s);
    }

    private void pinWidget() {
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m != null && m.isRequestPinAppWidgetSupported()) {
            m.requestPinAppWidget(new ComponentName(this, RadarWidget.class), null, null);
        } else {
            status.append("\nLong-press your home screen, choose Widgets, and find 雨雲 Radar.");
        }
    }

    private TextView text(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(Color.DKGRAY);
        return t;
    }

    private Button button(String s, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
