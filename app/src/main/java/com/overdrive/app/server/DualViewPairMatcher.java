package com.overdrive.app.server;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-place 360° + dashcam front (OEM dvr_ / dvr_p_) dual-view pairing (#1656).
 *
 * <p>Uses the same wall-clock half-overlap rule as upstream PairRules without
 * altering the H2 schema: each factory-dashcam follower belongs to the 360°
 * leader with the largest overlap (ties broken by earlier leader start, then
 * lexicographical id) when at least half of the follower overlaps that leader.
 */
public final class DualViewPairMatcher {

    public enum Role { LEADER, FOLLOWER, NONE }

    static final long MAX_DURATION_MS = 6L * 3_600_000L;
    private static final int MAX_BOX_STEPS = 64;
    private static final int DURATION_CACHE_MAX = 512;

    private static final Map<String, Long> DURATION_CACHE = Collections.synchronizedMap(
            new LinkedHashMap<String, Long>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > DURATION_CACHE_MAX;
                }
            });

    private DualViewPairMatcher() {}

    public static final class Span {
        public final long start;
        public final Long end;

        public Span(long start, Long end) {
            this.start = start;
            this.end = end;
        }
    }

    public static final class Clip {
        public final String id;
        public final Role role;
        public final long start;
        public final Long end;
        public final long durationMs;
        public final JSONObject row;

        public Clip(String id, Role role, long start, Long end) {
            this(id, role, start, end, null);
        }

        public Clip(String id, Role role, long start, Long end, JSONObject row) {
            this.id = id;
            this.role = role;
            this.start = start;
            this.end = end;
            this.durationMs = (end != null && end > start) ? (end - start) : 0L;
            this.row = row;
        }

        public boolean usable() {
            return id != null && !id.isEmpty() && start > 0L && end != null && end > start;
        }
    }

    public static final class PartnerMatch {
        public final Clip leader;
        public final Clip follower;
        public final long overlapMs;
        public final long offsetMs;
        public final double offsetSeconds;
        public final boolean overlapsNext;

        PartnerMatch(Clip leader, Clip follower, long overlapMs, boolean overlapsNext) {
            this.leader = leader;
            this.follower = follower;
            this.overlapMs = overlapMs;
            this.offsetMs = follower.start - leader.start;
            this.offsetSeconds = this.offsetMs / 1000.0;
            this.overlapsNext = overlapsNext;
        }
    }

    public static final class MatchResult {
        public final Map<String, List<PartnerMatch>> partnersByLeaderId;
        public final Set<String> claimedFollowerIds;

        MatchResult(Map<String, List<PartnerMatch>> partnersByLeaderId, Set<String> claimedFollowerIds) {
            this.partnersByLeaderId = partnersByLeaderId;
            this.claimedFollowerIds = claimedFollowerIds;
        }
    }

    public static Role roleOf(String fileName) {
        if (fileName == null) return Role.NONE;
        if (fileName.startsWith("dvr_p_") || fileName.startsWith("dvr_")) return Role.FOLLOWER;
        if (fileName.startsWith("cam") || fileName.startsWith("event_")
                || fileName.startsWith("proximity_")) {
            return Role.LEADER;
        }
        return Role.NONE;
    }

    public static long overlapMs(long s1, long e1, long s2, long e2) {
        return Math.max(0L, Math.min(e1, e2) - Math.max(s1, s2));
    }

    public static Span spanOf(long tsMs, long mp4MtimeMs, long mp4DurationMs) {
        if (tsMs <= 0L) return new Span(tsMs, null);
        long dur = -1L;
        if (mp4DurationMs > 0L && mp4DurationMs <= MAX_DURATION_MS) {
            dur = mp4DurationMs;
        } else if (mp4MtimeMs > tsMs && (mp4MtimeMs - tsMs) <= MAX_DURATION_MS) {
            dur = mp4MtimeMs - tsMs;
        }
        return new Span(tsMs, dur > 0L ? Long.valueOf(tsMs + dur) : null);
    }

    public static MatchResult match(Collection<Clip> clips) {
        if (clips == null || clips.isEmpty()) {
            return new MatchResult(Collections.<String, List<PartnerMatch>>emptyMap(),
                    Collections.<String>emptySet());
        }
        List<Clip> leaders = new ArrayList<>();
        List<Clip> followers = new ArrayList<>();
        for (Clip c : clips) {
            if (c == null || !c.usable()) continue;
            if (c.role == Role.LEADER) leaders.add(c);
            else if (c.role == Role.FOLLOWER) followers.add(c);
        }
        if (leaders.isEmpty() || followers.isEmpty()) {
            return new MatchResult(Collections.<String, List<PartnerMatch>>emptyMap(),
                    Collections.<String>emptySet());
        }

        Map<String, List<PartnerMatch>> byLeader = new HashMap<>();
        Set<String> claimed = new HashSet<>();

        for (Clip follower : followers) {
            Clip best = null;
            long bestOverlap = 0L;
            for (Clip leader : leaders) {
                long ov = overlapMs(follower.start, follower.end, leader.start, leader.end);
                if (ov <= 0L) continue;
                if (best == null || ov > bestOverlap
                        || (ov == bestOverlap && compareLeaders(leader, best) < 0)) {
                    best = leader;
                    bestOverlap = ov;
                }
            }
            if (best == null || 2L * bestOverlap < (follower.end - follower.start)) {
                continue;
            }
            boolean overlapsNext = false;
            for (Clip other : leaders) {
                if (compareLeaders(other, best) > 0
                        && overlapMs(follower.start, follower.end, other.start, other.end) > 0L) {
                    overlapsNext = true;
                    break;
                }
            }
            PartnerMatch pm = new PartnerMatch(best, follower, bestOverlap, overlapsNext);
            byLeader.computeIfAbsent(best.id, k -> new ArrayList<>()).add(pm);
            claimed.add(follower.id);
        }

        Comparator<PartnerMatch> partnerOrder = (a, b) -> {
            int cmp = Long.compare(a.follower.start, b.follower.start);
            return cmp != 0 ? cmp : a.follower.id.compareTo(b.follower.id);
        };
        for (List<PartnerMatch> list : byLeader.values()) {
            list.sort(partnerOrder);
        }
        return new MatchResult(byLeader, claimed);
    }

    private static int compareLeaders(Clip a, Clip b) {
        int cmp = Long.compare(a.start, b.start);
        return cmp != 0 ? cmp : a.id.compareTo(b.id);
    }

    /**
     * Enrich {@code pageRows} in place with {@code partners} and {@code overlapsNext} using
     * {@code windowRows} as context. When {@code hideClaimedFollowers} is true ({@code group=event}),
     * dashcam clips already claimed by a 360° event are removed from {@code pageRows}.
     */
    public static void enrichPage(
            List<JSONObject> pageRows,
            List<JSONObject> windowRows,
            boolean hideClaimedFollowers) {
        if (pageRows == null || pageRows.isEmpty()) return;
        Map<String, Clip> byId = new LinkedHashMap<>();
        if (windowRows != null) {
            for (JSONObject r : windowRows) {
                Clip c = clipFromJson(r);
                if (c != null) byId.put(c.id, c);
            }
        }
        for (JSONObject r : pageRows) {
            Clip c = clipFromJson(r);
            if (c != null && !byId.containsKey(c.id)) byId.put(c.id, c);
        }
        MatchResult result = match(byId.values());
        for (int i = pageRows.size() - 1; i >= 0; i--) {
            JSONObject row = pageRows.get(i);
            String id = rowKey(row);
            if (id == null) continue;
            if (hideClaimedFollowers && result.claimedFollowerIds.contains(id)) {
                pageRows.remove(i);
                continue;
            }
            List<PartnerMatch> partners = result.partnersByLeaderId.get(id);
            if (partners == null || partners.isEmpty()) continue;
            JSONArray arr = new JSONArray();
            boolean anyOverlap = false;
            for (PartnerMatch pm : partners) {
                if (pm.overlapsNext) anyOverlap = true;
                arr.put(partnerToJson(pm));
            }
            try {
                row.put("partners", arr);
                if (anyOverlap) row.put("overlapsNext", true);
            } catch (Exception ignored) {}
        }
    }

    private static String rowKey(JSONObject row) {
        if (row == null) return null;
        String id = row.optString("id", "");
        if (!id.isEmpty()) return id;
        String path = row.optString("path", "");
        if (!path.isEmpty()) return path;
        String fname = row.optString("filename", "");
        return fname.isEmpty() ? null : fname;
    }

    private static Clip clipFromJson(JSONObject row) {
        String id = rowKey(row);
        if (id == null) return null;
        String fname = row.optString("filename", "");
        Role role = roleOf(fname);
        if (role == Role.NONE) return new Clip(id, role, row.optLong("timestamp", -1L), null, row);

        long tsMs = row.optLong("timestamp", -1L);
        long mp4Mtime = row.optLong("mp4Mtime", -1L);
        long durMs = row.optLong("durationMs", -1L);
        if (durMs <= 0L) {
            String path = row.optString("path", "");
            if (!path.isEmpty()) {
                durMs = readMp4DurationMsCached(
                        new File(path), row.optLong("size", -1L), mp4Mtime);
            }
        }
        Span span = spanOf(tsMs, mp4Mtime, durMs);
        return new Clip(id, role, span.start, span.end, row);
    }

    private static JSONObject partnerToJson(PartnerMatch pm) {
        JSONObject p = new JSONObject();
        JSONObject src = pm.follower.row != null ? pm.follower.row : new JSONObject();
        try {
            p.put("id", src.optString("id", pm.follower.id));
            p.put("filename", src.optString("filename", ""));
            p.put("path", src.optString("path", ""));
            p.put("videoUrl", src.optString("videoUrl", ""));
            p.put("thumbnailUrl", src.optString("thumbnailUrl", ""));
            p.put("deleteUrl", src.optString("deleteUrl", ""));
            p.put("eventUrl", src.optString("eventUrl", ""));
            p.put("timestamp", pm.follower.start);
            p.put("durationMs", pm.follower.durationMs);
            p.put("size", src.optLong("size", 0L));
            p.put("available", src.optBoolean("available", true));
            p.put("offsetMs", pm.offsetMs);
            p.put("offsetSeconds", pm.offsetSeconds);
            p.put("overlapsNext", pm.overlapsNext);
        } catch (Exception ignored) {}
        return p;
    }

    public static long readMp4DurationMsCached(File file, long sizeBytes, long mtimeMs) {
        if (file == null || !file.isFile()) return -1L;
        long sz = sizeBytes > 0L ? sizeBytes : file.length();
        long mt = mtimeMs > 0L ? mtimeMs : file.lastModified();
        String key = file.getAbsolutePath() + ":" + sz + ":" + mt;
        Long cached = DURATION_CACHE.get(key);
        if (cached != null) return cached;
        long dur = readMp4DurationMs(file);
        DURATION_CACHE.put(key, dur);
        return dur;
    }

    /** Bounded pure-Java MP4 moov/mvhd duration reader. Returns -1 when unreadable or invalid. */
    public static long readMp4DurationMs(File file) {
        if (file == null || !file.isFile()) return -1L;
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long fileLen = raf.length();
            if (fileLen < 16L) return -1L;
            long[] moov = findBox(raf, 0L, fileLen, "moov");
            if (moov == null) return -1L;
            long[] mvhd = findBox(raf, moov[0], moov[1], "mvhd");
            if (mvhd == null) return -1L;
            long headerLen = mvhd[1] - mvhd[0];
            if (headerLen < 20L) return -1L;
            raf.seek(mvhd[0]);
            int version = raf.readUnsignedByte();
            raf.skipBytes(3); // flags
            long timescale;
            long duration;
            if (version == 0) {
                if (headerLen < 20L) return -1L;
                raf.skipBytes(8); // creation_time + modification_time
                timescale = readUInt32(raf);
                duration = readUInt32(raf);
            } else if (version == 1) {
                if (headerLen < 32L) return -1L;
                raf.skipBytes(16); // creation_time + modification_time
                timescale = readUInt32(raf);
                duration = raf.readLong();
            } else {
                return -1L;
            }
            if (timescale <= 0L || duration <= 0L) return -1L;
            long ms = (duration * 1000L) / timescale;
            return (ms > 0L && ms <= MAX_DURATION_MS) ? ms : -1L;
        } catch (Exception ignored) {
            return -1L;
        }
    }

    private static long[] findBox(RandomAccessFile raf, long start, long end, String targetType)
            throws Exception {
        long pos = start;
        byte[] typeBuf = new byte[4];
        for (int i = 0; i < MAX_BOX_STEPS && pos + 8L <= end; i++) {
            raf.seek(pos);
            long size = readUInt32(raf);
            raf.readFully(typeBuf);
            String type = new String(typeBuf, StandardCharsets.US_ASCII);
            long headerSize = 8L;
            if (size == 1L) {
                if (pos + 16L > end) break;
                size = raf.readLong();
                headerSize = 16L;
            } else if (size == 0L) {
                size = end - pos;
            }
            if (size < headerSize || pos + size > end) break;
            if (targetType.equals(type)) {
                return new long[] { pos + headerSize, pos + size };
            }
            pos += size;
        }
        return null;
    }

    private static long readUInt32(RandomAccessFile raf) throws Exception {
        return raf.readInt() & 0xFFFF_FFFFL;
    }
}
