package com.overdrive.app.ai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Random;

/** Host regression tests for {@link NormalizedRgbInput}; no Android or TFLite runtime required. */
public class NormalizedRgbInputTest {

    @Test
    public void normalizesAndReusesDirectBufferAcrossSizesAndPaths() {
        Random random = new Random(2026);
        for (int size : new int[]{1, 256, 4095, 4096, 4097, 1228800}) {
            NormalizedRgbInput normalizer = new NormalizedRgbInput(size);
            byte[] rgb = new byte[size];
            ByteBuffer previous = null;
            for (int frame = 0; frame < 6; frame++) {
                if (frame == 0) {
                    for (int i = 0; i < size; i++) rgb[i] = (byte) i;
                } else if (frame == 1) {
                    Arrays.fill(rgb, (byte) 114);
                } else {
                    random.nextBytes(rgb);
                }
                ByteBuffer heap = ByteBuffer.wrap(rgb);
                ByteBuffer direct = ByteBuffer.allocateDirect(size);
                direct.put(rgb);
                heap.position(size / 2);
                for (int path = 0; path < 3; path++) {
                    ByteBuffer result = path == 0 ? normalizer.prepare(rgb)
                            : normalizer.prepare(path == 1 ? heap : direct);
                    if (previous != null) assertSame("Not reused", previous, result);
                    previous = result;
                    assertTrue(result.isDirect());
                    assertEquals(0, result.position());
                    assertEquals(size * 4, result.remaining());
                    assertEquals(ByteOrder.nativeOrder(), result.order());
                    FloatBuffer values = result.asFloatBuffer();
                    for (int i = 0; i < size; i++) {
                        float expected = ((rgb[i] & 0xff) - 0f) / 255f;
                        assertEquals("Mismatch at " + i,
                                Float.floatToIntBits(expected),
                                Float.floatToIntBits(values.get()));
                    }
                    // Simulate interpreter advancing the borrowed input's position.
                    result.position(result.limit());
                }
                assertEquals("Source cursor changed", size / 2, heap.position());
                assertEquals("Direct source cursor changed", size, direct.position());
            }
        }
    }

    @Test
    public void rejectsMismatchedInputSizes() {
        NormalizedRgbInput normalizer = new NormalizedRgbInput(3);
        for (int size : new int[]{2, 4}) {
            try {
                normalizer.prepare(new byte[size]);
                fail("Accepted bad array size " + size);
            } catch (IllegalArgumentException expected) {}
            try {
                normalizer.prepare(ByteBuffer.allocate(size));
                fail("Accepted bad buffer size " + size);
            } catch (IllegalArgumentException expected) {}
        }
    }
}
