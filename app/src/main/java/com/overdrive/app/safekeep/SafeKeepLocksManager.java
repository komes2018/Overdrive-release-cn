package com.overdrive.app.safekeep;

import com.overdrive.app.logging.DaemonLogger;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class SafeKeepLocksManager {
    private static final DaemonLogger logger = DaemonLogger.getInstance("SafeKeepLocks");
    private static final SafeKeepLocksManager INSTANCE = new SafeKeepLocksManager();

    public static final int MAX_LOCKED_FILES_PER_CATEGORY = 50;
    public static final int MAX_LOCKED_PERCENT_OF_LIMIT = 40;

    public static final class LockQuotaCheck {
        public final boolean allowed;
        public final String errorCode;
        public final long maxLockedBytes;
        public final long projectedLockedBytes;
        public final int currentLockedCount;
        public final int maxLockedCount;

        public LockQuotaCheck(
                boolean allowed,
                String errorCode,
                long maxLockedBytes,
                long projectedLockedBytes,
                int currentLockedCount,
                int maxLockedCount) {
            this.allowed = allowed;
            this.errorCode = errorCode;
            this.maxLockedBytes = maxLockedBytes;
            this.projectedLockedBytes = projectedLockedBytes;
            this.currentLockedCount = currentLockedCount;
            this.maxLockedCount = maxLockedCount;
        }
    }

    private final Object fileLock = new Object();
    private final ConcurrentHashMap<String, JSONObject> lockedFiles = new ConcurrentHashMap<>();
    private final File storageFile;
    private volatile boolean enabled = false;

    public static SafeKeepLocksManager getInstance() {
        return INSTANCE;
    }

    private SafeKeepLocksManager() {
        this(new File("/data/local/tmp/.safekeep/locks.json"));
    }

    SafeKeepLocksManager(File customStorageFile) {
        this.storageFile = customStorageFile;
        try {
            File baseDir = customStorageFile.getParentFile();
            if (baseDir != null && !baseDir.exists()) {
                baseDir.mkdirs();
            }
        } catch (Throwable ignored) {}
        load();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        save();
        logger.info("SafeKeep master state set to: " + enabled);
    }

    /**
     * Local overwrite protection works independently of cloud SafeKeep sync toggle.
     */
    public static boolean isLocallyLocked(File file) {
        if (file == null) return false;
        return getInstance().isLockedInternal(file.getName())
                || getInstance().isLockedInternal(file.getAbsolutePath());
    }

    public static boolean isLocallyLocked(String pathOrName) {
        if (pathOrName == null || pathOrName.isEmpty()) return false;
        return getInstance().isLockedInternal(pathOrName);
    }

    public static boolean isLocked(File file) {
        return isLocallyLocked(file);
    }

    public static boolean isLocked(String pathOrName) {
        return isLocallyLocked(pathOrName);
    }

    public static String inferCategory(String pathOrName) {
        if (pathOrName == null) return "recordings";
        String name = new File(pathOrName).getName();
        return name.startsWith("event_") ? "surveillance" : "recordings";
    }

    public static LockQuotaCheck evaluateLockQuota(
            long currentLockedBytes,
            long candidateFileBytes,
            long categoryLimitBytes,
            int currentLockedCount) {
        long safeCurrent = Math.max(0L, currentLockedBytes);
        long safeCandidate = Math.max(0L, candidateFileBytes);
        long projected = safeCurrent + safeCandidate;
        long maxBytes = categoryLimitBytes > 0
                ? (categoryLimitBytes * MAX_LOCKED_PERCENT_OF_LIMIT) / 100L
                : 0L;
        if (currentLockedCount >= MAX_LOCKED_FILES_PER_CATEGORY) {
            return new LockQuotaCheck(false, "lock_count_limit", maxBytes, projected,
                    currentLockedCount, MAX_LOCKED_FILES_PER_CATEGORY);
        }
        if (categoryLimitBytes > 0 && projected > maxBytes) {
            return new LockQuotaCheck(false, "lock_quota", maxBytes, projected,
                    currentLockedCount, MAX_LOCKED_FILES_PER_CATEGORY);
        }
        return new LockQuotaCheck(true, null, maxBytes, projected,
                currentLockedCount, MAX_LOCKED_FILES_PER_CATEGORY);
    }

    public boolean isLockedInternal(String pathOrName) {
        if (pathOrName == null || pathOrName.isEmpty()) return false;
        if (lockedFiles.containsKey(pathOrName)) return true;
        String name = new File(pathOrName).getName();
        return !name.isEmpty() && lockedFiles.containsKey(name);
    }

    public boolean lock(String path, String reason) {
        return lock(path, reason, -1L, inferCategory(path));
    }

    public boolean lock(String path, String reason, long sizeBytes, String category) {
        if (path == null || path.isEmpty()) return false;
        String name = new File(path).getName();
        if (name.isEmpty()) return false;
        String resolvedCategory = (category != null && !category.isEmpty())
                ? category
                : inferCategory(path);
        long resolvedSize = sizeBytes;
        if (resolvedSize < 0) {
            try {
                File f = new File(path);
                if (f.isFile()) resolvedSize = f.length();
            } catch (Throwable ignored) {}
        }
        JSONObject obj = new JSONObject();
        try {
            obj.put("path", path);
            obj.put("filename", name);
            obj.put("reason", reason != null ? reason : "user");
            obj.put("category", resolvedCategory);
            if (resolvedSize >= 0) {
                obj.put("size", resolvedSize);
            }
            obj.put("lockedAt", System.currentTimeMillis());
            lockedFiles.put(name, obj);
            lockedFiles.put(path, obj);
            save();
            logger.info("Locked recording: " + name + " (category=" + resolvedCategory
                    + ", reason=" + reason + ")");
            return true;
        } catch (Exception e) {
            logger.warn("Failed to lock recording " + path + ": " + e.getMessage());
            return false;
        }
    }

    public boolean unlock(String path) {
        if (path == null || path.isEmpty()) return false;
        String name = new File(path).getName();
        boolean removed = (lockedFiles.remove(name) != null);
        removed |= (lockedFiles.remove(path) != null);
        for (java.util.Iterator<java.util.Map.Entry<String, JSONObject>> it =
                lockedFiles.entrySet().iterator(); it.hasNext(); ) {
            java.util.Map.Entry<String, JSONObject> entry = it.next();
            JSONObject obj = entry.getValue();
            if (obj != null && name.equals(obj.optString("filename"))) {
                it.remove();
                removed = true;
            }
        }
        if (removed) {
            save();
            logger.info("Unlocked recording: " + name);
        }
        return removed;
    }

    public int getLockedCountForCategory(String category) {
        String target = (category == null || category.isEmpty()) ? "recordings" : category;
        int count = 0;
        Set<String> seen = new HashSet<>();
        for (JSONObject obj : lockedFiles.values()) {
            String fn = obj.optString("filename");
            if (fn.isEmpty() || !seen.add(fn)) continue;
            String cat = obj.optString("category", "");
            if (cat.isEmpty()) cat = inferCategory(fn);
            if (target.equals(cat)) {
                count++;
            }
        }
        return count;
    }

    public long getLockedBytesForCategory(String category) {
        String target = (category == null || category.isEmpty()) ? "recordings" : category;
        long total = 0L;
        Set<String> seen = new HashSet<>();
        for (JSONObject obj : lockedFiles.values()) {
            String fn = obj.optString("filename");
            if (fn.isEmpty() || !seen.add(fn)) continue;
            String cat = obj.optString("category", "");
            if (cat.isEmpty()) cat = inferCategory(fn);
            if (!target.equals(cat)) continue;
            long sz = obj.optLong("size", -1L);
            if (sz < 0) {
                String p = obj.optString("path", "");
                if (!p.isEmpty()) {
                    try {
                        File f = new File(p);
                        if (f.isFile()) sz = f.length();
                    } catch (Throwable ignored) {}
                }
            }
            if (sz > 0) total += sz;
        }
        return total;
    }

    public Set<String> getLockedFilenames() {
        Set<String> set = new HashSet<>();
        for (JSONObject obj : lockedFiles.values()) {
            String fn = obj.optString("filename");
            if (!fn.isEmpty()) {
                set.add(fn);
            }
        }
        return Collections.unmodifiableSet(set);
    }

    public JSONArray getLocksJson() {
        JSONArray arr = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (JSONObject obj : lockedFiles.values()) {
            String fn = obj.optString("filename");
            if (!fn.isEmpty() && seen.add(fn)) {
                arr.put(obj);
            }
        }
        return arr;
    }

    public JSONObject getStatusJson() {
        JSONObject status = new JSONObject();
        try {
            status.put("success", true);
            status.put("enabled", enabled);
            status.put("state", enabled ? "idle" : "off");
            status.put("count", getLockedFilenames().size());
            status.put("locks", getLocksJson());
        } catch (Exception ignored) {}
        return status;
    }

    private void load() {
        synchronized (fileLock) {
            if (!storageFile.exists()) return;
            try (FileInputStream fis = new FileInputStream(storageFile)) {
                byte[] data = new byte[(int) storageFile.length()];
                int read = fis.read(data);
                if (read > 0) {
                    String jsonStr = new String(data, 0, read, StandardCharsets.UTF_8);
                    JSONObject root = new JSONObject(jsonStr);
                    this.enabled = root.optBoolean("enabled", false);
                    JSONArray arr = root.optJSONArray("locks");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject item = arr.getJSONObject(i);
                            String path = item.optString("path");
                            String name = item.optString("filename", new File(path).getName());
                            if (!name.isEmpty()) {
                                lockedFiles.put(name, item);
                                if (!path.isEmpty()) {
                                    lockedFiles.put(path, item);
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                logger.warn("Failed to load locks.json: " + e.getMessage());
            }
        }
    }

    private void save() {
        synchronized (fileLock) {
            try {
                JSONObject root = new JSONObject();
                root.put("enabled", enabled);
                root.put("locks", getLocksJson());
                byte[] bytes = root.toString(2).getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream fos = new FileOutputStream(storageFile)) {
                    fos.write(bytes);
                    fos.flush();
                }
            } catch (Exception e) {
                logger.warn("Failed to save locks.json: " + e.getMessage());
            }
        }
    }
}
