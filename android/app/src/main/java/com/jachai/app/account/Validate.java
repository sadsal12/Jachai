package com.jachai.app.account;

import java.util.regex.Pattern;

/** Quick checks as people type, so mistakes show up before a code is sent. The server checks again. */
public final class Validate {
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[A-Za-z]{2,}$");
    private static final Pattern BD_MOBILE = Pattern.compile("^0?1[3-9]\\d{8}$");

    private Validate() {}

    /** Just the digits, with Bangla (০-৯) and other scripts' digits turned into 0-9. */
    public static String digits(String raw) {
        if (raw == null) return "";
        StringBuilder b = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            int d = Character.digit(raw.charAt(i), 10);
            if (d >= 0) b.append((char) ('0' + d));
        }
        return b.toString();
    }

    /** {@code countryCode} without "+", e.g. "880". Local Bangladeshi numbers look like 01712345678. */
    public static boolean phone(String countryCode, String raw) {
        String d = digits(raw);
        if ("880".equals(countryCode)) {
            if (d.startsWith("880")) d = d.substring(3);
            return BD_MOBILE.matcher(d).matches();
        }
        if (d.startsWith(countryCode) && d.length() > countryCode.length() + 6) d = d.substring(countryCode.length());
        d = d.replaceFirst("^0+", "");
        int total = countryCode.length() + d.length();
        return d.length() >= 6 && total >= 8 && total <= 15;
    }

    public static boolean email(String raw) {
        String s = raw == null ? "" : raw.trim();
        return s.length() <= 254 && EMAIL.matcher(s).matches();
    }

    public static boolean name(String raw) {
        return raw != null && !raw.trim().isEmpty() && raw.trim().length() <= 80;
    }

    /** Enough real text to check: at least 10 characters, and at least some letters or digits. */
    public static boolean checkableText(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() < 10) return false;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isLetterOrDigit(s.codePointAt(i))) return true;
        }
        return false;
    }

    public static boolean looksLikeEmail(String identifier) {
        return identifier != null && identifier.contains("@");
    }
}
