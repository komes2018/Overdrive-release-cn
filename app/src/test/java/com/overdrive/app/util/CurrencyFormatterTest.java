package com.overdrive.app.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

public class CurrencyFormatterTest {

    @Test
    public void stripsCnPrefixOnlyInChineseLocales() {
        assertEquals("¥", CurrencyFormatter.formatForLocale("CN¥", "zh-CN"));
        assertEquals("¥", CurrencyFormatter.formatForLocale("CN¥", "zh-TW"));
        assertEquals("¥", CurrencyFormatter.formatForLocale("CN¥", "zh"));
        assertEquals("¥", CurrencyFormatter.formatForLocale("CN￥", "zh-CN"));
        assertEquals("¥", CurrencyFormatter.formatForLocale("cn¥", Locale.SIMPLIFIED_CHINESE));
        assertEquals("¥", CurrencyFormatter.formatForLocale(" CN¥ ", "zh-Hans-CN"));

        assertEquals("CN¥", CurrencyFormatter.formatForLocale("CN¥", "en"));
        assertEquals("CN¥", CurrencyFormatter.formatForLocale("CN¥", "en-US"));
        assertEquals("CN¥", CurrencyFormatter.formatForLocale("CN¥", Locale.US));

        assertEquals("¥", CurrencyFormatter.formatForLocale("¥", "en"));
        assertEquals("$", CurrencyFormatter.formatForLocale("$", "zh-CN"));
        assertEquals("€", CurrencyFormatter.formatForLocale("€", "zh-CN"));
        assertEquals("", CurrencyFormatter.formatForLocale(null, "zh-CN"));
        assertEquals("", CurrencyFormatter.formatForLocale("   ", "zh-CN"));
    }

    @Test
    public void formatForChineseUsesFallbackWhenBlank() {
        assertEquals("¥", CurrencyFormatter.formatForChinese("CN¥", "$"));
        assertEquals("¥", CurrencyFormatter.formatForChinese("", "¥"));
        assertEquals("¥", CurrencyFormatter.formatForChinese(null, "¥"));
        assertEquals("$", CurrencyFormatter.formatForChinese("$", "¥"));
    }

    @Test
    public void notifiersAndGlassOverlayUseCurrencyFormatter() throws IOException {
        String tripNotifier = readRepoFile("app/src/main/java/com/overdrive/app/trips/TripNotifier.java");
        String chargeNotifier = readRepoFile("app/src/main/java/com/overdrive/app/notifications/ChargingReportNotifier.java");
        String glassStrings = readRepoFile("app/src/main/java/com/overdrive/app/overlay/glass/GlassStrings.kt");
        String glassTrip = readRepoFile("app/src/main/java/com/overdrive/app/overlay/glass/GlassTripView.kt");
        String customSignals = readRepoFile("app/src/main/java/com/overdrive/app/overlay/glass/CustomSignals.kt");

        assertTrue(tripNotifier.contains("CurrencyFormatter.formatForChinese(trip.currency, \"¥\")"));
        assertTrue(chargeNotifier.contains("CurrencyFormatter.formatForChinese(s.currency, \"¥\")"));
        assertTrue(glassStrings.contains("CurrencyFormatter.formatForLocale(currency, locale)"));
        assertTrue(glassTrip.contains("GlassStrings.formatCurrency(st.currency)"));
        assertTrue(customSignals.contains("GlassStrings.formatCurrency(trip?.currency ?: cc?.currency)"));
    }

    private static String readRepoFile(String relativePath) throws IOException {
        Path current = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
        while (current != null) {
            Path direct = current.resolve(relativePath);
            if (Files.isRegularFile(direct)) {
                return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
            }
            Path fromModule = current.resolve(relativePath.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not locate " + relativePath);
    }
}
