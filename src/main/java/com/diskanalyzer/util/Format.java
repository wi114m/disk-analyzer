package com.diskanalyzer.util;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class Format {

    private static final Locale UK = Locale.forLanguageTag("uk-UA");
    private static final String[] UNITS = {"Б", "КБ", "МБ", "ГБ", "ТБ", "ПБ"};
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
            .withZone(ZoneId.systemDefault());

    private Format() {
    }

    public static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " " + UNITS[0];
        }
        double value = bytes;
        int unit = 0;
        while (value >= 1024 && unit < UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        String pattern = value >= 100 ? "0" : value >= 10 ? "0.0" : "0.00";
        return decimal(pattern).format(value) + " " + UNITS[unit];
    }

    public static String percent(double ratio) {
        return decimal("0.0").format(ratio * 100) + " %";
    }

    public static String count(long n) {
        return NumberFormat.getIntegerInstance(UK).format(n);
    }

    public static String count(long n, String one, String few, String many) {
        long mod10 = n % 10;
        long mod100 = n % 100;
        String word = mod10 == 1 && mod100 != 11 ? one
                : mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14) ? few : many;
        return count(n) + " " + word;
    }

    public static String files(long n) {
        return count(n, "файл", "файли", "файлів");
    }

    public static String date(long epochMillis) {
        return epochMillis <= 0 ? "" : DATE.format(Instant.ofEpochMilli(epochMillis));
    }

    private static DecimalFormat decimal(String pattern) {
        return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(UK));
    }
}
