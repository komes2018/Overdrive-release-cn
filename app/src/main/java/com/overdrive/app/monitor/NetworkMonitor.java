package com.overdrive.app.monitor;

import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.LinkProperties;
import android.net.LinkAddress;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;

import com.overdrive.app.daemon.CameraDaemon;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Network Monitor - provides WiFi SSID, IP address, or Mobile Data status
 * for the HTTP status API sidebar display.
 *
 * Strategy:
 * 1. Try standard Android APIs (ConnectivityManager/WifiManager) first
 * 2. Fall back to shell commands (ip addr, dumpsys wifi) if Android APIs fail
 *
 * The shell fallback uses Runtime.exec() directly (same pattern as AccSentryDaemon,
 * SentryDaemon, etc.) — NOT AdbShellExecutor which requires ADB over TCP.
 */
public class NetworkMonitor {

    private static volatile String networkType = "none";
    private static volatile String wifiSsid = "";
    private static volatile String ipAddress = "";
    private static volatile int signalPercent = -1;
    private static volatile long lastUpdateElapsed = -1L;
    private static volatile String lastObservedHint = "";
    private static final AtomicBoolean networkCallbackRegistered = new AtomicBoolean(false);
    private static final NetworkRefreshGate REFRESH_GATE = new NetworkRefreshGate();
    private static volatile Context appContext;
    private static volatile boolean shellFallbackLogged = false;

    // Monthly mobile data traffic cache & thresholds
    private static volatile long cachedMonthlyMobileBytes = -1;
    private static volatile long lastTrafficQueryTime = 0;
    private static final long TRAFFIC_QUERY_INTERVAL_MS = 30000L; // 30s cache
    public static final long DEFAULT_MOBILE_LIMIT_BYTES = 5L * 1024 * 1024 * 1024; // 5 GB
    public static final double WARNING_RATIO = 0.8; // 80% warning threshold

    public static void init(Context context) {
        appContext = context;
        CameraDaemon.log("NetworkMonitor: init with context=" +
                (context != null ? context.getClass().getSimpleName() : "null"));
        refresh();
        registerNetworkCallbackIfPossible(context);
    }

    /**
     * Best-effort ConnectivityManager callback so Wi-Fi/cellular switches trigger an immediate
     * refresh instead of waiting for the 30s background poll throttle. Safe under UID 2000 where
     * ConnectivityManager may reject callback registration with SecurityException.
     */
    private static void registerNetworkCallbackIfPossible(Context context) {
        if (context == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return;
        }
        if (!networkCallbackRegistered.compareAndSet(false, true)) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                networkCallbackRegistered.set(false);
                return;
            }
            cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    dispatchAsyncRefresh(SystemClock.elapsedRealtime(), true);
                }

                @Override
                public void onLost(Network network) {
                    dispatchAsyncRefresh(SystemClock.elapsedRealtime(), true);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    String nextType = transportFromCapabilities(caps);
                    if (!nextType.equals(networkType)) {
                        dispatchAsyncRefresh(SystemClock.elapsedRealtime(), true);
                    }
                }
            });
            CameraDaemon.log("NetworkMonitor: default NetworkCallback registered");
        } catch (SecurityException e) {
            networkCallbackRegistered.set(false);
            CameraDaemon.log("NetworkMonitor: NetworkCallback unavailable (UID 2000), relying on interface-hint fast refresh");
        } catch (Throwable t) {
            networkCallbackRegistered.set(false);
            CameraDaemon.log("NetworkMonitor: NetworkCallback error: " + t.getMessage());
        }
    }

    private static String transportFromCapabilities(NetworkCapabilities caps) {
        if (caps == null) return "none";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "cellular";
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
        return "none";
    }

    /**
     * Refresh network state. Tries Android APIs first, falls back to shell.
     */
    public static void refresh() {
        REFRESH_GATE.force(NetworkMonitor::refreshNow);
    }

    private static void refreshNow() {
        String hintBefore = probeInterfaceTransportHint();
        if (!hintBefore.isEmpty()) {
            lastObservedHint = hintBefore;
        }
        // Try Android APIs first
        if (appContext != null && tryAndroidApis()) {
            return;
        }
        // Fallback: shell commands
        tryShellFallback();
    }

    // ==================== ANDROID API APPROACH ====================

    private static boolean tryAndroidApis() {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                CameraDaemon.log("NetworkMonitor: ConnectivityManager is null");
                return false;
            }

            Network activeNetwork = cm.getActiveNetwork();
            if (activeNetwork == null) {
                // Silent fallback — common when running as UID 2000 (shell daemon)
                return false;
            }

            NetworkCapabilities caps = cm.getNetworkCapabilities(activeNetwork);
            if (caps == null) {
                return false;
            }

            // Get IP from LinkProperties
            String ip = "";
            try {
                LinkProperties lp = cm.getLinkProperties(activeNetwork);
                if (lp != null) {
                    for (LinkAddress la : lp.getLinkAddresses()) {
                        InetAddress addr = la.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            ip = addr.getHostAddress();
                            break;
                        }
                    }
                }
            } catch (Exception e) {
                // LinkProperties may fail under UID 2000 — not critical, IP from shell
            }

            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                networkType = "wifi";
                ipAddress = ip;
                readWifiDetailsAndroid();
                lastUpdateElapsed = SystemClock.elapsedRealtime();
                return true;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                networkType = "cellular";
                ipAddress = ip;
                wifiSsid = "";
                signalPercent = -1;
                lastUpdateElapsed = SystemClock.elapsedRealtime();
                return true;
            } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                networkType = "ethernet";
                ipAddress = ip;
                wifiSsid = "";
                signalPercent = -1;
                lastUpdateElapsed = SystemClock.elapsedRealtime();
                return true;
            }

            return false;
        } catch (SecurityException e) {
            // UID 2000 (shell) cannot access package manager APIs on some devices.
            // "Package android does not belong to 2000" — expected on DiLink 5.
            // Silent fallback to shell commands which work fine under UID 2000.
            if (!shellFallbackLogged) {
                CameraDaemon.log("NetworkMonitor: Android APIs unavailable (UID 2000), using shell fallback");
                shellFallbackLogged = true;
            }
            return false;
        } catch (Exception e) {
            // Other unexpected errors — log once then go silent
            if (!shellFallbackLogged) {
                CameraDaemon.log("NetworkMonitor: Android API error: " + e.getMessage() + " — using shell fallback");
                shellFallbackLogged = true;
            }
            return false;
        }
    }

    private static void readWifiDetailsAndroid() {
        signalPercent = -1;
        try {
            WifiManager wm = (WifiManager) appContext.getSystemService(Context.WIFI_SERVICE);
            if (wm == null) {
                CameraDaemon.log("NetworkMonitor: WifiManager is null");
                wifiSsid = "WiFi";
                return;
            }
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) {
                wifiSsid = "WiFi";
                return;
            }
            String ssid = info.getSSID();
            if (ssid != null && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                ssid = ssid.substring(1, ssid.length() - 1);
            }
            if (ssid == null || ssid.contains("unknown") || ssid.equals("<none>")) {
                // SSID hidden by Android — try shell fallback for SSID only
                String shellSsid = shellGetWifiSsid();
                wifiSsid = (shellSsid != null && !shellSsid.isEmpty()) ? shellSsid : "WiFi";
            } else {
                wifiSsid = ssid;
            }
            int rssi = info.getRssi();
            signalPercent = signalPercentForRssi(rssi);
        } catch (Exception e) {
            CameraDaemon.log("NetworkMonitor: WifiInfo error: " + e.getMessage());
            wifiSsid = "WiFi";
        }
    }

    // ==================== SHELL FALLBACK ====================

    private static final java.util.regex.Pattern IPV4_PATTERN =
            java.util.regex.Pattern.compile("^\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}$");

    /**
     * 【上游优化 PR #626 / 1ba9fa81】：合并网络接口探测为单次 Shell 探测
     * 一次性执行 `ip addr show` 并在 Java 内存中解析各个网卡的 IPv4 地址，
     * 避免原来多达 6 次独立 fork 子进程与管道 grep/awk/cut 导致的系统抖动与 CPU 飙升。
     */
    private static java.util.Map<String, String> shellInterfaceIpv4Snapshot() {
        String output = execShell("ip addr show 2>/dev/null");
        java.util.Map<String, String> addresses = new java.util.HashMap<>();
        String currentIface = null;
        for (String line : output.split("\n")) {
            String trimmed = line.trim();
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0))) {
                // Header format: `2: wlan0: <BROADCAST,...>`
                int firstColon = line.indexOf(':');
                int secondColon = firstColon < 0 ? -1 : line.indexOf(':', firstColon + 1);
                currentIface = null;
                if (secondColon > firstColon) {
                    String iface = line.substring(firstColon + 1, secondColon).trim();
                    int peer = iface.indexOf('@');
                    currentIface = peer >= 0 ? iface.substring(0, peer) : iface;
                }
            } else if (currentIface != null && trimmed.startsWith("inet ")
                    && !addresses.containsKey(currentIface)) {
                String addressWithMask = trimmed.substring(5).split("\\s+", 2)[0];
                int slash = addressWithMask.indexOf('/');
                String address = slash >= 0
                        ? addressWithMask.substring(0, slash) : addressWithMask;
                if (IPV4_PATTERN.matcher(address).matches()) {
                    addresses.put(currentIface, address);
                }
            }
        }
        return addresses;
    }

    private static void tryShellFallback() {
        try {
            java.util.Map<String, String> addresses = shellInterfaceIpv4Snapshot();

            // Check wlan0 for WiFi
            String wlanIp = addresses.get("wlan0");
            if (wlanIp != null && !wlanIp.isEmpty()) {
                String ssid = shellGetWifiSsid();
                shellGetWifiSignal();
                wifiSsid = (ssid != null && !ssid.isEmpty()) ? ssid : "WiFi";
                ipAddress = wlanIp;
                networkType = "wifi";
                lastUpdateElapsed = SystemClock.elapsedRealtime();
                return;
            }

            // Check rmnet for mobile data
            String[] rmnetIfaces = {"rmnet_data0", "rmnet_data1", "rmnet_data2", "rmnet_data3"};
            for (String iface : rmnetIfaces) {
                String rmnetIp = addresses.get(iface);
                if (rmnetIp != null && !rmnetIp.isEmpty()) {
                    networkType = "cellular";
                    ipAddress = rmnetIp;
                    wifiSsid = "";
                    signalPercent = -1;
                    lastUpdateElapsed = SystemClock.elapsedRealtime();
                    return;
                }
            }

            // Check eth0
            String ethIp = addresses.get("eth0");
            if (ethIp != null && !ethIp.isEmpty()) {
                networkType = "ethernet";
                ipAddress = ethIp;
                wifiSsid = "";
                signalPercent = -1;
                lastUpdateElapsed = SystemClock.elapsedRealtime();
                return;
            }

            // No network
            networkType = "none";
            ipAddress = "";
            wifiSsid = "";
            signalPercent = -1;
            lastUpdateElapsed = SystemClock.elapsedRealtime();
        } catch (Exception e) {
            CameraDaemon.log("NetworkMonitor: shell fallback error: " + e.getMessage());
        }
    }

    /**
     * Get WiFi SSID via shell (dumpsys wifi or wpa_cli).
     */
    private static String shellGetWifiSsid() {
        // Try dumpsys wifi — look for SSID in mWifiInfo line
        String dump = execShell("dumpsys wifi 2>/dev/null | grep 'mWifiInfo' | head -1");
        if (!dump.isEmpty()) {
            int idx = dump.indexOf("SSID: ");
            if (idx >= 0) {
                idx += 6;
                int end = dump.indexOf(",", idx);
                if (end < 0) end = dump.length();
                String ssid = dump.substring(idx, end).trim();
                if (ssid.startsWith("\"") && ssid.endsWith("\"")) {
                    ssid = ssid.substring(1, ssid.length() - 1);
                }
                if (!ssid.isEmpty() && !ssid.contains("unknown") && !ssid.equals("<none>")) {
                    return ssid;
                }
            }
        }
        // Fallback: wpa_cli
        String wpa = execShell("wpa_cli -i wlan0 status 2>/dev/null | grep '^ssid='");
        if (wpa.startsWith("ssid=")) {
            return wpa.substring(5).trim();
        }
        return null;
    }

    private static void shellGetWifiSignal() {
        String wpa = execShell("wpa_cli -i wlan0 signal_poll 2>/dev/null | grep '^RSSI='");
        if (wpa.startsWith("RSSI=")) {
            try {
                int rssi = Integer.parseInt(wpa.substring(5).trim());
                signalPercent = signalPercentForRssi(rssi);
                return;
            } catch (NumberFormatException ignored) {}
        }
        signalPercent = -1;
    }

    private static int usableRssi(int rssi) {
        return rssi > -127 && rssi < 0 ? rssi : Integer.MIN_VALUE;
    }

    /** Keep unavailable RSSI distinct from a genuine zero-percent signal. */
    static int signalPercentForRssi(int rssi) {
        int usable = usableRssi(rssi);
        return usable == Integer.MIN_VALUE
                ? -1 : Math.max(0, Math.min(100, (usable + 90) * 100 / 60));
    }

    // ==================== STATUS API ====================

    private static final java.util.concurrent.atomic.AtomicBoolean asyncRefreshRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long ASYNC_SHELL_MIN_INTERVAL_MS = 30_000L;
    private static volatile long lastAsyncRefreshDispatchElapsed = -1L;

    /** A missing timestamp or an invalid elapsed age cannot represent a fresh cache. */
    static boolean needsNetworkRefresh(long lastElapsed, long nowElapsed) {
        long age = nowElapsed - lastElapsed;
        return lastElapsed < 0L || age < 0L || age > 10_000L;
    }

    /**
     * Zero-fork interface transport hint for fast Wi-Fi/cellular transition detection
     * (especially under UID 2000 where NetworkCallback cannot be registered).
     */
    static String inferTransportFromInterfaces(Map<String, String> ipv4ByIface) {
        if (ipv4ByIface == null || ipv4ByIface.isEmpty()) {
            return "none";
        }
        String wlanIp = ipv4ByIface.get("wlan0");
        if (wlanIp != null && !wlanIp.isEmpty()) {
            return "wifi";
        }
        for (Map.Entry<String, String> entry : ipv4ByIface.entrySet()) {
            String iface = entry.getKey();
            String ip = entry.getValue();
            if (iface == null || ip == null || ip.isEmpty()) continue;
            if (iface.startsWith("rmnet_data") || iface.startsWith("rmnet") || iface.startsWith("ccmni")) {
                return "cellular";
            }
        }
        String ethIp = ipv4ByIface.get("eth0");
        if (ethIp != null && !ethIp.isEmpty()) {
            return "ethernet";
        }
        return "none";
    }

    static boolean isTransportHintChanged(String prevHint, String currentHint) {
        if (currentHint == null || currentHint.isEmpty()) return false;
        return !currentHint.equals(prevHint);
    }

    private static String probeInterfaceTransportHint() {
        try {
            Map<String, String> addresses = new HashMap<>();
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return "";
            while (ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif == null || !nif.isUp() || nif.isLoopback()) continue;
                String name = nif.getName();
                if (name == null) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        addresses.put(name, addr.getHostAddress());
                        break;
                    }
                }
            }
            return inferTransportFromInterfaces(addresses);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * Get network info as JSON for the /status endpoint.
     * OPT-03: After the initial sample, returns the cached snapshot immediately and triggers a
     * single-flight background refresh (throttled to 30 s in steady state) so HTTP /status workers
     * never stall on dumpsys wifi / wpa_cli shell forks. When a zero-fork NetworkInterface probe
     * detects a transport switch (e.g. wlan0 coming up), the 30 s throttle is bypassed immediately.
     */
    public static JSONObject getNetworkInfo() {
        long now = SystemClock.elapsedRealtime();
        if (lastUpdateElapsed < 0L) {
            return REFRESH_GATE.read(
                    () -> needsNetworkRefresh(lastUpdateElapsed, SystemClock.elapsedRealtime()),
                    NetworkMonitor::refreshNow,
                    NetworkMonitor::buildNetworkInfoJson);
        }
        String hint = probeInterfaceTransportHint();
        boolean transportChanged = isTransportHintChanged(lastObservedHint, hint);
        if (transportChanged) {
            dispatchAsyncRefresh(now, true);
        } else if (needsNetworkRefresh(lastUpdateElapsed, now)) {
            dispatchAsyncRefresh(now, false);
        }
        return buildNetworkInfoJson();
    }

    private static void dispatchAsyncRefresh(long now, boolean bypassThrottle) {
        long sinceDispatch = lastAsyncRefreshDispatchElapsed < 0L
                ? Long.MAX_VALUE : (now - lastAsyncRefreshDispatchElapsed);
        if (!bypassThrottle && sinceDispatch < ASYNC_SHELL_MIN_INTERVAL_MS) {
            return;
        }
        if (!asyncRefreshRunning.compareAndSet(false, true)) {
            return;
        }
        lastAsyncRefreshDispatchElapsed = now;
        Thread t = new Thread(() -> {
            try {
                if (bypassThrottle) {
                    REFRESH_GATE.force(NetworkMonitor::refreshNow);
                } else {
                    REFRESH_GATE.read(
                            () -> needsNetworkRefresh(lastUpdateElapsed, SystemClock.elapsedRealtime()),
                            NetworkMonitor::refreshNow,
                            () -> Boolean.TRUE);
                }
            } catch (Throwable ignored) {
            } finally {
                asyncRefreshRunning.set(false);
            }
        }, "NetworkMonitorRefresh");
        t.setDaemon(true);
        try {
            t.start();
        } catch (Throwable e) {
            asyncRefreshRunning.set(false);
        }
    }

    private static JSONObject buildNetworkInfoJson() {
        JSONObject net = new JSONObject();
        long monthlyBytes = getMonthlyMobileDataBytes();
        MobileDataQuotaPolicy.Status quota =
                MobileDataQuotaMonitor.evaluateAndMaybeAlert(networkType, monthlyBytes);

        try {
            net.put("type", networkType);
            net.put("ssid", wifiSsid);
            net.put("ip", ipAddress);
            net.put("signal", signalPercent);
            net.put("monthlyMobileBytes", monthlyBytes);
            net.put("monthlyMobileFormatted", formatDataSize(monthlyBytes));
            net.put("limitBytes", quota.limitBytes);
            net.put("limitGb", quota.monthlyLimitGb);
            net.put("unlimited", quota.unlimited);
            net.put("alertEnabled", quota.alertEnabled);
            net.put("alertThresholdPercent", quota.alertThresholdPercent);
            net.put("usedPercent", Math.round(quota.usedPercent * 10.0) / 10.0);
            net.put("isWarning", quota.isWarning);
            net.put("isExceeded", quota.isExceeded);
        } catch (Exception ignored) {}
        return net;
    }

    /**
     * Get total mobile data consumed in current calendar month in bytes.
     */
    public static long getMonthlyMobileDataBytes() {
        long now = System.currentTimeMillis();
        if (cachedMonthlyMobileBytes >= 0 && (now - lastTrafficQueryTime < TRAFFIC_QUERY_INTERVAL_MS)) {
            return cachedMonthlyMobileBytes;
        }

        long bytes = queryCellularBytesFromSystem();
        if (bytes < 0) {
            bytes = queryCellularBytesFromProcOrFallback();
        }
        cachedMonthlyMobileBytes = Math.max(0, bytes);
        lastTrafficQueryTime = now;
        return cachedMonthlyMobileBytes;
    }

    /**
     * Checks if current month's cellular usage has reached the configured warning threshold.
     */
    public static boolean isWarningUsage() {
        long bytes = cachedMonthlyMobileBytes >= 0 ? cachedMonthlyMobileBytes : getMonthlyMobileDataBytes();
        return MobileDataQuotaMonitor.evaluateAndMaybeAlert(networkType, bytes).isWarning;
    }

    private static long queryCellularBytesFromSystem() {
        if (appContext == null) return -1;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                NetworkStatsManager nsm = (NetworkStatsManager)
                        appContext.getSystemService(Context.NETWORK_STATS_SERVICE);
                if (nsm != null) {
                    Calendar cal = Calendar.getInstance();
                    cal.set(Calendar.DAY_OF_MONTH, 1);
                    cal.set(Calendar.HOUR_OF_DAY, 0);
                    cal.set(Calendar.MINUTE, 0);
                    cal.set(Calendar.SECOND, 0);
                    cal.set(Calendar.MILLISECOND, 0);
                    long start = cal.getTimeInMillis();
                    long end = System.currentTimeMillis();

                    NetworkStats.Bucket bucket = nsm.querySummaryForDevice(
                            NetworkCapabilities.TRANSPORT_CELLULAR,
                            null,
                            start,
                            end
                    );
                    if (bucket != null) {
                        return bucket.getRxBytes() + bucket.getTxBytes();
                    }
                }
            }
        } catch (Throwable ignored) {
            // UID 2000 or missing permission - fallback
        }
        return -1;
    }

    private static long queryCellularBytesFromProcOrFallback() {
        long bytes = 0;
        try {
            File f = new File("/proc/net/dev");
            if (f.exists() && f.canRead()) {
                try (BufferedReader br = new BufferedReader(new FileReader(f))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        line = line.trim();
                        if (line.startsWith("rmnet_data") || line.startsWith("rmnet") || line.startsWith("ccmni")) {
                            int colon = line.indexOf(':');
                            if (colon > 0) {
                                String data = line.substring(colon + 1).trim();
                                String[] tokens = data.split("\\s+");
                                if (tokens.length >= 9) {
                                    long rx = Long.parseLong(tokens[0]);
                                    long tx = Long.parseLong(tokens[8]);
                                    bytes += (rx + tx);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (bytes > 0) return bytes;

        // Fallback: Check DataUsageMonitor if available
        try {
            DataUsageMonitor dum = DataUsageMonitor.getInstance();
            if (dum != null) {
                Calendar cal = Calendar.getInstance();
                int dayOfMonth = cal.get(Calendar.DAY_OF_MONTH);
                JSONObject usage = dum.getUsage(dayOfMonth);
                if (usage != null) {
                    long totalMobile = usage.optLong("totalMobile", -1);
                    if (totalMobile >= 0) {
                        return totalMobile;
                    }
                }
            }
        } catch (Throwable ignored) {}

        return 0;
    }

    public static String formatDataSize(long bytes) {
        if (bytes <= 0) return "0 MB";
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        } else if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        } else {
            return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
    }

    /**
     * Current network type ("wifi", "cellular", "ethernet", "none"). Reads the last
     * cached value without forcing a refresh — callers that need freshness (e.g. the
     * automation WiFi poll) call {@link #refresh()} themselves on their own cadence.
     */
    public static String getNetworkType() { return networkType; }

    /** True when the last known network type is WiFi. */
    public static boolean isWifiConnected() { return "wifi".equals(networkType); }

    /** Current WiFi SSID, or "" when not on WiFi / unknown. */
    public static String getWifiSsid() { return wifiSsid; }

    // ==================== SHELL UTIL ====================

    private static String execShell(String cmd) {
        try {
            Process process = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(line);
            }
            process.waitFor();
            return sb.toString().trim();
        } catch (Exception e) {
            return "";
        }
    }
}
