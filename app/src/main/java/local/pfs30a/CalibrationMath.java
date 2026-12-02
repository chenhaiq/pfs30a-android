package local.pfs30a;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Locale;

/** Pure numeric rules used by the stored batch calibrations. */
public final class CalibrationMath {
    private CalibrationMath() {}

    public static double positive(double value) {
        if (!Double.isFinite(value) || value <= 0) {
            throw new IllegalArgumentException("校准值必须是大于零的有限数值");
        }
        return value;
    }

    public static Double numeric(String value) {
        if (value == null || !value.matches("[0-9]+(?:\\.[0-9]+)?")) return null;
        try {
            return positive(Double.parseDouble(value));
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    public static double meanFactor(Collection<Double> ratios) {
        if (ratios.isEmpty()) return 1.0;
        double mean = 0;
        int count = 0;
        for (double ratio : ratios) {
            positive(ratio);
            mean += (ratio - mean) / ++count;
        }
        return positive(mean);
    }

    public static String format(double value) {
        return String.format(Locale.US, "%.2f", positive(value));
    }

    public static String date(String value) {
        try {
            if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}")) {
                throw new IllegalArgumentException("日期格式应为 yyyy-MM-dd");
            }
            return LocalDate.parse(value).toString();
        } catch (DateTimeParseException error) {
            throw new IllegalArgumentException("日期无效，请使用 yyyy-MM-dd", error);
        }
    }

    public static boolean contains(String start, String end, String date) {
        return (start.isEmpty() || date.compareTo(start) >= 0)
                && (end.isEmpty() || date.compareTo(end) <= 0);
    }

    public static boolean overlaps(String start, String end, String otherStart, String otherEnd) {
        return (end.isEmpty() || otherStart.isEmpty() || end.compareTo(otherStart) >= 0)
                && (otherEnd.isEmpty() || start.isEmpty() || otherEnd.compareTo(start) >= 0);
    }
}
