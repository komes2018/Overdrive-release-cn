package com.overdrive.app.geo;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Domestic China map coordinate conversion (WGS-84 → GCJ-02) and deep-link builder.
 *
 * <p>BYD vehicle GPS reports WGS-84 coordinates. Coordinates inside Mainland China
 * are converted to GCJ-02 and routed to AMap ({@code uri.amap.com}) so links open
 * reliably without a proxy and land accurately on road networks. Coordinates outside
 * Mainland China (including Taiwan, Southeast Asia, Europe, Australia, etc.) keep
 * raw WGS-84 and Google Maps URLs untouched.
 */
public final class ChinaMapLinks {

    private static final double PI = Math.PI;
    private static final double A = 6378245.0;
    private static final double EE = 0.00669342162296594323;

    private ChinaMapLinks() {}

    /**
     * Returns {@code true} when {@code (lat, lng)} falls inside Mainland China
     * (including Hainan) where GCJ-02 and domestic map links apply, excluding
     * neighboring countries and Taiwan.
     */
    public static boolean isInChina(double lat, double lng) {
        if (Double.isNaN(lat) || Double.isNaN(lng)
                || Double.isInfinite(lat) || Double.isInfinite(lng)) {
            return false;
        }
        if (lat < 18.15 || lat > 53.6 || lng < 73.5 || lng > 135.1) {
            return false;
        }
        // Exclude Taiwan
        if (lat >= 21.8 && lat <= 25.4 && lng >= 119.3 && lng <= 122.1) {
            return false;
        }
        // Exclude Korea and Japan
        if (lng > 124.4 && lat < 40.5) {
            return false;
        }
        // Exclude Southeast Asia outside Hainan / Leizhou
        if (lat < 21.1 && (lng < 108.5 || lng > 111.5)) {
            return false;
        }
        // Exclude India / Nepal / Bangladesh / Myanmar south-west corner
        if (lat < 27.3 && lng < 97.4) {
            return false;
        }
        // Exclude northern India / Pakistan / Kashmir west of Xinjiang/Tibet
        if (lat < 35.2 && lng < 78.8) {
            return false;
        }
        return true;
    }

    /**
     * Convert WGS-84 {@code (lat, lng)} to GCJ-02 {@code [lat, lng]}.
     * Returns {@code [lat, lng]} unchanged outside Mainland China.
     */
    public static double[] wgs84ToGcj02(double lat, double lng) {
        if (!isInChina(lat, lng)) {
            return new double[] { lat, lng };
        }
        double dLat = transformLat(lng - 105.0, lat - 35.0);
        double dLng = transformLng(lng - 105.0, lat - 35.0);
        double radLat = lat / 180.0 * PI;
        double magic = Math.sin(radLat);
        magic = 1.0 - EE * magic * magic;
        double sqrtMagic = Math.sqrt(magic);
        dLat = (dLat * 180.0) / ((A * (1.0 - EE)) / (magic * sqrtMagic) * PI);
        dLng = (dLng * 180.0) / (A / sqrtMagic * Math.cos(radLat) * PI);
        return new double[] { lat + dLat, lng + dLng };
    }

    /**
     * Build a driving navigation URL: AMap (GCJ-02) inside Mainland China,
     * Google Maps (WGS-84) outside.
     */
    public static String navigationUrl(double lat, double lng, String label) {
        if (isInChina(lat, lng)) {
            double[] gcj = wgs84ToGcj02(lat, lng);
            String name = encodeLabel(label, "车辆位置");
            return String.format(Locale.US,
                    "https://uri.amap.com/navigation?to=%.6f,%.6f,%s&mode=car&policy=1&coordinate=gaode&callnative=1&src=overdrive",
                    gcj[1], gcj[0], name);
        }
        return String.format(Locale.US,
                "https://www.google.com/maps/dir/?api=1&destination=%.6f,%.6f&travelmode=driving",
                lat, lng);
    }

    /**
     * Build a location marker URL: AMap (GCJ-02) inside Mainland China,
     * Google Maps (WGS-84) outside.
     */
    public static String locationUrl(double lat, double lng, String label) {
        if (isInChina(lat, lng)) {
            double[] gcj = wgs84ToGcj02(lat, lng);
            String name = encodeLabel(label, "车辆位置");
            return String.format(Locale.US,
                    "https://uri.amap.com/marker?position=%.6f,%.6f&name=%s&coordinate=gaode&callnative=1&src=overdrive",
                    gcj[1], gcj[0], name);
        }
        return String.format(Locale.US, "https://maps.google.com/?q=%.6f,%.6f", lat, lng);
    }

    private static String encodeLabel(String label, String fallback) {
        String text = (label == null || label.trim().isEmpty()) ? fallback : label.trim();
        try {
            return URLEncoder.encode(text, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static double transformLat(double x, double y) {
        double ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y
                + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(y * PI) + 40.0 * Math.sin(y / 3.0 * PI)) * 2.0 / 3.0;
        ret += (160.0 * Math.sin(y / 12.0 * PI) + 320.0 * Math.sin(y * PI / 30.0)) * 2.0 / 3.0;
        return ret;
    }

    private static double transformLng(double x, double y) {
        double ret = 300.0 + x + 2.0 * y + 0.1 * x * x
                + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x));
        ret += (20.0 * Math.sin(6.0 * x * PI) + 20.0 * Math.sin(2.0 * x * PI)) * 2.0 / 3.0;
        ret += (20.0 * Math.sin(x * PI) + 40.0 * Math.sin(x / 3.0 * PI)) * 2.0 / 3.0;
        ret += (150.0 * Math.sin(x / 12.0 * PI) + 300.0 * Math.sin(x / 30.0 * PI)) * 2.0 / 3.0;
        return ret;
    }
}
