package com.overdrive.app.byd.cloud;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Guards CN shared-account 240 retry policy and core-function capabilities (upstream e3a7a65f5). */
public class ChinaSharedPinRetryTest {

    @Test
    public void retriesOnlyChinaNonSharedCode240() {
        assertTrue(BydCloudClient.shouldRetryCnSharedPinVerify(true, false, "240"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(true, true, "240"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(false, false, "240"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(true, false, "3"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(true, false, "15"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(true, false, "0"));
        assertFalse(BydCloudClient.shouldRetryCnSharedPinVerify(true, false, null));
    }

    @Test
    public void acceptsSharedRetryUnlessStillCode240() {
        assertTrue(BydCloudClient.shouldAcceptCnSharedRetry("0"));
        assertTrue(BydCloudClient.shouldAcceptCnSharedRetry("15"));
        assertTrue(BydCloudClient.shouldAcceptCnSharedRetry("3"));
        assertTrue(BydCloudClient.shouldAcceptCnSharedRetry(""));
        assertTrue(BydCloudClient.shouldAcceptCnSharedRetry(null));
        assertFalse(BydCloudClient.shouldAcceptCnSharedRetry("240"));
    }

    @Test
    public void chinaCoreFunctionsAllowsOnlyCoreRemoteControls() {
        CloudCapabilities caps = CloudCapabilities.chinaCoreFunctions("TESTVIN0000000001", 1234L);
        assertTrue(caps.isForVin("TESTVIN0000000001"));
        assertTrue(caps.supports(CloudCapabilities.Feature.LOCK));
        assertTrue(caps.supports(CloudCapabilities.Feature.UNLOCK));
        assertTrue(caps.supports(CloudCapabilities.Feature.FIND_CAR));
        assertTrue(caps.supports(CloudCapabilities.Feature.FLASH_LIGHTS));
        assertTrue(caps.supports(CloudCapabilities.Feature.CLIMATE));
        assertFalse(caps.supports(CloudCapabilities.Feature.TRUNK_OPEN));
        assertFalse(caps.supports(CloudCapabilities.Feature.SEAT_DRIVER));
        assertFalse(caps.supports(CloudCapabilities.Feature.SMART_CHARGING));
    }
}
