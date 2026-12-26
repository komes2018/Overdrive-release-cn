package com.overdrive.app.util;

import java.util.Locale;

/**
 * Display formatting for stored currency symbols.
 * Config/DB snapshots keep "CN¥" to distinguish CNY from JPY ("¥");
 * in Chinese locales strip the redundant "CN" prefix so costs read "¥12.50".
 */
public final class CurrencyFormatter {

    private CurrencyFormatter() {}

    public static String formatForLocale(String currency, String langTag) {
        if (currency == null) return "";
        String trimmed = currency.trim();
        if (trimmed.isEmpty()) return "";
        if (isChinese(langTag) && isCnyWithPrefix(trimmed)) {
            return "¥";
        }
        return trimmed;
    }

    public static String formatForLocale(String currency, Locale locale) {
        String tag = locale != null ? locale.toLanguageTag() : "";
        return formatForLocale(currency, tag);
    }

    public static String formatForChinese(String currency, String fallback) {
        String formatted = formatForLocale(currency, "zh-CN");
        return formatted.isEmpty() ? fallback : formatted;
    }

    private static boolean isChinese(String langTag) {
        if (langTag == null || langTag.trim().isEmpty()) return false;
        return langTag.trim().toLowerCase(Locale.ROOT).startsWith("zh");
    }

    private static boolean isCnyWithPrefix(String trimmed) {
        return trimmed.equalsIgnoreCase("CN¥") || trimmed.equalsIgnoreCase("CN￥");
    }
}
