package com.noisefit.offline;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Small weather feed for the watch: current conditions + today's min/max from Open-Meteo,
 * located from the phone's last known fix and falling back to IP geolocation so it still works
 * when the app is in the background and location reads are throttled.
 *
 * <p>This is the only part of the app that uses the network. No account, no key, no telemetry;
 * Open-Meteo gets a coordinate and returns JSON, ipwho.is is only asked for a coarse city fix.
 */
public final class WeatherProvider {

    /** One hour of the forecast list; the watch draws these in order. */
    public static final class Hour {
        public final int now, humidity, weatherId;
        public final String name;

        Hour(int now, int humidity, int weatherId, String name) {
            this.now = now;
            this.humidity = humidity;
            this.weatherId = weatherId;
            this.name = name;
        }
    }

    /** Values ready for FORECAST_WEATHER (id 129). Temp in Celsius. */
    public static final class Forecast {
        public final String city;
        public final int now, low, high, humidity, weatherId;
        public final String name;
        public final List<Hour> hourly;

        Forecast(String city, int now, int low, int high, int humidity, int weatherId, String name,
                 List<Hour> hourly) {
            this.city = city;
            this.now = now;
            this.low = low;
            this.high = high;
            this.humidity = humidity;
            this.weatherId = weatherId;
            this.name = name;
            this.hourly = hourly;
        }

        @Override
        public String toString() {
            return city + " " + now + "°C (" + low + ".." + high + ") " + name;
        }
    }

    private final Context context;

    public WeatherProvider(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Blocking; call from a worker thread. Returns null when offline or nothing usable arrives. */
    public Forecast fetch() {
        try {
            double lat, lon;
            String city;
            Location loc = lastLocation();
            if (loc != null) {
                lat = loc.getLatitude();
                lon = loc.getLongitude();
                city = reverseGeocode(lat, lon);
            } else {
                double[] ip = ipLocation();
                if (ip == null) return null;
                lat = ip[0];
                lon = ip[1];
                city = ip.length > 2 ? ipCity : null;
            }
            return forecast(lat, lon, city);
        } catch (Exception e) {
            Log.i("NoiseOffline", "[!] Weather: " + e);
            return null;
        }
    }

    // ---------------------------------------------------------------- location

    private Location lastLocation() {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
                && context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return null;
            Location best = null;
            for (String provider : new String[]{
                    LocationManager.GPS_PROVIDER,
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                if (!lm.isProviderEnabled(provider)) continue;
                Location l = lm.getLastKnownLocation(provider);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            // A fix older than a day is more misleading than no fix at all (we may have moved).
            if (best == null || System.currentTimeMillis() - best.getTime() > 24L * 60 * 60 * 1000) {
                return null;
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    private String reverseGeocode(double lat, double lon) {
        try {
            if (!Geocoder.isPresent()) return null;
            List<Address> hits = new Geocoder(context, Locale.getDefault())
                    .getFromLocation(lat, lon, 1);
            if (hits == null || hits.isEmpty()) return null;
            Address a = hits.get(0);
            if (a.getLocality() != null) return a.getLocality();
            if (a.getSubAdminArea() != null) return a.getSubAdminArea();
            return a.getAdminArea();
        } catch (Exception e) {
            return null;
        }
    }

    private static String ipCity;

    /** Coarse fallback: city-level coordinates from the public IP. No permission needed. */
    private double[] ipLocation() {
        try {
            JSONObject j = new JSONObject(get("https://ipwho.is/"));
            if (!j.optBoolean("success", true)) return null;
            double lat = j.getDouble("latitude");
            double lon = j.getDouble("longitude");
            ipCity = j.optString("city", null);
            return new double[]{lat, lon};
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- forecast

    private Forecast forecast(double lat, double lon, String city) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,relative_humidity_2m,weather_code"
                        + "&hourly=temperature_2m,relative_humidity_2m,weather_code,"
                        + "precipitation_probability"
                        + "&daily=temperature_2m_max,temperature_2m_min&forecast_days=2"
                        + "&timezone=auto&temperature_unit=celsius",
                lat, lon);
        JSONObject j = new JSONObject(get(url));
        JSONObject now = j.getJSONObject("current");
        JSONObject daily = j.getJSONObject("daily");
        JSONArray lows = daily.getJSONArray("temperature_2m_min");
        JSONArray highs = daily.getJSONArray("temperature_2m_max");

        int code = now.optInt("weather_code", -1);
        int nowTemp = (int) Math.round(now.optDouble("temperature_2m", 0));
        int low = (int) Math.round(lows.optDouble(0, nowTemp));
        int high = (int) Math.round(highs.optDouble(0, nowTemp));
        int humidity = (int) Math.round(now.optDouble("relative_humidity_2m", 50));
        String[] condition = conditionFor(code);

        // The watch shows the hourly list starting at the current hour. Open-Meteo's
        // timezone=auto matches the phone's zone, so the device hour is the right index.
        List<Hour> hours = new ArrayList<>();
        try {
            JSONObject h = j.getJSONObject("hourly");
            JSONArray temps = h.getJSONArray("temperature_2m");
            JSONArray hums = h.getJSONArray("relative_humidity_2m");
            JSONArray codes = h.getJSONArray("weather_code");
            int start = Math.min(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
                    Math.max(0, temps.length() - 1));
            for (int i = start; i < temps.length() && hours.size() < 24; i++) {
                String[] c = conditionFor(codes.optInt(i, code));
                hours.add(new Hour(
                        (int) Math.round(temps.optDouble(i, nowTemp)),
                        (int) Math.round(hums.optDouble(i, humidity)),
                        Integer.parseInt(c[0]), c[1]));
            }
        } catch (Exception ignored) {
            // No hourly block: the daily push still stands on its own.
        }
        if (hours.isEmpty()) hours.add(new Hour(nowTemp, humidity,
                Integer.parseInt(condition[0]), condition[1]));

        return new Forecast(
                city == null || city.trim().isEmpty() ? "Local" : city,
                nowTemp, Math.min(low, nowTemp), Math.max(high, nowTemp),
                Math.max(0, Math.min(100, humidity)),
                Integer.parseInt(condition[0]), condition[1], hours);
    }

    /**
     * WMO weather code -&gt; watch icon id + label. The watch's icon table is indexed by
     * <b>OpenWeatherMap</b> condition codes (200-804), not by small sequential ids: sending 0-6
     * leaves it with no matching icon and the weather tile renders "{@code --}" for the
     * temperature. This mapping mirrors the one the ZH SDK / Gadgetbridge NoiseFit driver uses.
     */
    public static String[] conditionFor(int code) {
        if (code == 0) return new String[]{"800", "Clear"};
        if (code == 1) return new String[]{"801", "Few clouds"};
        if (code == 2) return new String[]{"802", "Partly cloudy"};
        if (code == 3) return new String[]{"804", "Overcast"};
        if (code == 45 || code == 48) return new String[]{"741", "Fog"};
        if (code == 51 || code == 53 || code == 55) return new String[]{"300", "Drizzle"};
        if (code == 56 || code == 57) return new String[]{"511", "Freezing drizzle"};
        if (code == 61 || code == 63) return new String[]{"500", "Rain"};
        if (code == 65) return new String[]{"502", "Heavy rain"};
        if (code == 66 || code == 67) return new String[]{"511", "Freezing rain"};
        if (code == 71 || code == 73 || code == 75 || code == 77) return new String[]{"600", "Snow"};
        if (code == 80 || code == 81) return new String[]{"520", "Showers"};
        if (code == 82) return new String[]{"522", "Heavy showers"};
        if (code == 85 || code == 86) return new String[]{"600", "Snow showers"};
        if (code == 95) return new String[]{"200", "Thunderstorm"};
        if (code == 96 || code == 99) return new String[]{"202", "Thunderstorm with hail"};
        return new String[]{"800", "Clear"};
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "NoiseFitOffline/1.3");
            c.setRequestProperty("Accept", "application/json");
            int status = c.getResponseCode();
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    status >= 400 ? c.getErrorStream() : c.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            r.close();
            if (status >= 400) throw new IllegalStateException("HTTP " + status + " " + url);
            return sb.toString();
        } finally {
            c.disconnect();
        }
    }
}
