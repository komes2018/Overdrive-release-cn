package com.overdrive.app.daemon;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Guards separate mobile-data keepalive command execution and reporting (upstream #2509). */
public class AccMobileDataKeepAliveTest {

    @Test
    public void secondCommandRunsUnlessCanceledExpiredOrSuperseded() {
        // Normal failure of `svc data enable` still allows `mobile_data_always_on`.
        assertTrue(AccSentryDaemon.shouldRunMobileDataAlwaysOn(false, 500L, true));
        assertFalse(AccSentryDaemon.shouldRunMobileDataAlwaysOn(true, 500L, true));
        assertFalse(AccSentryDaemon.shouldRunMobileDataAlwaysOn(false, 0L, true));
        assertFalse(AccSentryDaemon.shouldRunMobileDataAlwaysOn(false, -1L, true));
        assertFalse(AccSentryDaemon.shouldRunMobileDataAlwaysOn(false, 500L, false));
    }

    @Test
    public void healthyAssertTimestampRequiresBothCommandsToSucceed() {
        assertTrue(AccSentryDaemon.shouldRecordMobileDataKeepAliveSuccess(true, true));
        assertFalse(AccSentryDaemon.shouldRecordMobileDataKeepAliveSuccess(false, true));
        assertFalse(AccSentryDaemon.shouldRecordMobileDataKeepAliveSuccess(true, false));
        assertFalse(AccSentryDaemon.shouldRecordMobileDataKeepAliveSuccess(false, false));
    }
}
