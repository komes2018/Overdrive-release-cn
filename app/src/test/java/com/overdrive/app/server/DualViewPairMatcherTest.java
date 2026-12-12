package com.overdrive.app.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Half-overlap pairing, negative offsets, overlap-next warnings, and MP4 mvhd reader tests. */
public class DualViewPairMatcherTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static DualViewPairMatcher.Clip leader(String id, long start, long end) {
        return new DualViewPairMatcher.Clip(id, DualViewPairMatcher.Role.LEADER, start, end);
    }

    private static DualViewPairMatcher.Clip follower(String id, long start, long end) {
        return new DualViewPairMatcher.Clip(id, DualViewPairMatcher.Role.FOLLOWER, start, end);
    }

    @Test
    public void roleOfRecognizesLeadersAndFollowers() {
        assertEquals(DualViewPairMatcher.Role.LEADER, DualViewPairMatcher.roleOf("event_20261210_120000.mp4"));
        assertEquals(DualViewPairMatcher.Role.LEADER, DualViewPairMatcher.roleOf("proximity_20261210_120000.mp4"));
        assertEquals(DualViewPairMatcher.Role.LEADER, DualViewPairMatcher.roleOf("cam_front_20261210.mp4"));
        assertEquals(DualViewPairMatcher.Role.FOLLOWER, DualViewPairMatcher.roleOf("dvr_20261210_120000.mp4"));
        assertEquals(DualViewPairMatcher.Role.FOLLOWER, DualViewPairMatcher.roleOf("dvr_p_20261210_120000.mp4"));
        assertEquals(DualViewPairMatcher.Role.NONE, DualViewPairMatcher.roleOf("replay_20261210.mp4"));
    }

    @Test
    public void exactHalfOverlapClaimsFollowerAnd49PercentDoesNot() {
        DualViewPairMatcher.Clip l = leader("l1", 10_000L, 60_000L);
        DualViewPairMatcher.Clip half = follower("f1", 50_000L, 70_000L); // 10s of 20s = 50%
        DualViewPairMatcher.Clip shortOv = follower("f2", 50_200L, 70_200L); // 9.8s of 20s = 49%

        DualViewPairMatcher.MatchResult res = DualViewPairMatcher.match(Arrays.asList(l, half, shortOv));
        List<DualViewPairMatcher.PartnerMatch> partners = res.partnersByLeaderId.get("l1");
        assertNotNull(partners);
        assertEquals(1, partners.size());
        assertEquals("f1", partners.get(0).follower.id);
        assertEquals(40.0, partners.get(0).offsetSeconds, 1e-6);
        assertTrue(res.claimedFollowerIds.contains("f1"));
        assertFalse(res.claimedFollowerIds.contains("f2"));
    }

    @Test
    public void negativeOffsetWhenFrontClipStartsFirstAndSortsChronologically() {
        DualViewPairMatcher.Clip l = leader("l1", 20_000L, 80_000L);
        DualViewPairMatcher.Clip fLate = follower("f2", 35_000L, 50_000L);
        DualViewPairMatcher.Clip fEarly = follower("f1", 10_000L, 34_000L); // 14s of 24s in l1

        DualViewPairMatcher.MatchResult res = DualViewPairMatcher.match(Arrays.asList(l, fLate, fEarly));
        List<DualViewPairMatcher.PartnerMatch> partners = res.partnersByLeaderId.get("l1");
        assertEquals(2, partners.size());
        assertEquals("f1", partners.get(0).follower.id);
        assertEquals(-10.0, partners.get(0).offsetSeconds, 1e-6);
        assertEquals("f2", partners.get(1).follower.id);
        assertEquals(15.0, partners.get(1).offsetSeconds, 1e-6);
    }

    @Test
    public void tiesGoToEarlierLeaderStartThenSmallerId() {
        DualViewPairMatcher.Clip l2 = leader("b", 10_000L, 40_000L);
        DualViewPairMatcher.Clip l1 = leader("a", 10_000L, 40_000L);
        DualViewPairMatcher.Clip f = follower("f1", 15_000L, 35_000L);
        DualViewPairMatcher.MatchResult res = DualViewPairMatcher.match(Arrays.asList(l2, f, l1));
        assertTrue(res.partnersByLeaderId.containsKey("a"));
        assertFalse(res.partnersByLeaderId.containsKey("b"));

        DualViewPairMatcher.Clip earlier = leader("z", 5_000L, 35_000L);
        DualViewPairMatcher.MatchResult res2 = DualViewPairMatcher.match(Arrays.asList(l1, earlier, f));
        assertTrue(res2.partnersByLeaderId.containsKey("z"));
    }

    @Test
    public void overlapsNextMarksWhenFrontRunsIntoNextLeader() {
        DualViewPairMatcher.Clip e1 = leader("e1", 10_000L, 40_000L);
        DualViewPairMatcher.Clip e2 = leader("e2", 42_000L, 70_000L);
        DualViewPairMatcher.Clip runningOver = follower("f_over", 12_000L, 48_000L); // 28s in e1, 6s in e2
        DualViewPairMatcher.Clip clean = follower("f_clean", 15_000L, 30_000L);

        DualViewPairMatcher.MatchResult res = DualViewPairMatcher.match(
                Arrays.asList(e1, e2, runningOver, clean));
        List<DualViewPairMatcher.PartnerMatch> partners = res.partnersByLeaderId.get("e1");
        assertEquals(2, partners.size());
        assertTrue(partners.get(0).overlapsNext);
        assertFalse(partners.get(1).overlapsNext);
    }

    @Test
    public void enrichPageUsesMtimeFallbackAndHidesClaimedInEventGroup() throws Exception {
        long t0 = 1_750_000_000_000L;
        JSONObject e1 = new JSONObject()
                .put("id", "id_e1")
                .put("filename", "event_20261210_120000.mp4")
                .put("timestamp", t0)
                .put("mp4Mtime", t0 + 30_000L)
                .put("videoUrl", "/video/id/id_e1");
        JSONObject dvr = new JSONObject()
                .put("id", "id_f1")
                .put("filename", "dvr_20261210_120005.mp4")
                .put("timestamp", t0 + 5_000L)
                .put("mp4Mtime", t0 + 25_000L)
                .put("videoUrl", "/video/id/id_f1")
                .put("deleteUrl", "/api/recordings/id/id_f1");

        List<JSONObject> page = new ArrayList<>(Arrays.asList(e1, dvr));
        DualViewPairMatcher.enrichPage(page, new ArrayList<>(page), true);
        assertEquals(1, page.size());
        JSONArray partners = page.get(0).getJSONArray("partners");
        assertEquals(1, partners.length());
        assertEquals("dvr_20261210_120005.mp4", partners.getJSONObject(0).getString("filename"));
        assertEquals(5.0, partners.getJSONObject(0).getDouble("offsetSeconds"), 1e-6);
        assertFalse(partners.getJSONObject(0).getBoolean("overlapsNext"));
    }

    @Test
    public void readMp4DurationMsParsesV0MvhdBox() throws Exception {
        ByteArrayOutputStream mvhdBody = new ByteArrayOutputStream();
        DataOutputStream md = new DataOutputStream(mvhdBody);
        md.writeByte(0); md.writeByte(0); md.writeByte(0); md.writeByte(0);
        md.writeInt(0); md.writeInt(0); // creation + modification
        md.writeInt(1000);   // timescale
        md.writeInt(42_500); // duration -> 42500 ms
        byte[] mvhdBox = wrapBox("mvhd", mvhdBody.toByteArray());
        byte[] moovBox = wrapBox("moov", mvhdBox);
        byte[] ftypBox = wrapBox("ftyp", new byte[8]);

        ByteArrayOutputStream mp4 = new ByteArrayOutputStream();
        mp4.write(ftypBox);
        mp4.write(moovBox);

        File f = tmp.newFile("sample.mp4");
        Files.write(f.toPath(), mp4.toByteArray());
        assertEquals(42_500L, DualViewPairMatcher.readMp4DurationMs(f));
    }

    private static byte[] wrapBox(String type, byte[] payload) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(out);
        dos.writeInt(8 + payload.length);
        dos.write(type.getBytes(StandardCharsets.US_ASCII));
        dos.write(payload);
        return out.toByteArray();
    }
}
