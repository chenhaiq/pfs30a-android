package local.pfs30a;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.*;

/** Extracts draft values from OCR geometry. Every draft must be reviewed by the user. */
public final class ReportParser {
    public static final String[] ITEMS = {"TC", "TG", "HDL", "LDL"};
    private static final Pattern NUMBER = Pattern.compile("^(\\d+(?:\\.\\d+)?)$");
    private static final Pattern DATE = Pattern.compile("(20\\d{2})[-/年.](\\d{1,2})[-/月.](\\d{1,2})日?");
    public static final class Report {
        public String date = "";
        public final LinkedHashMap<String, Double> values = new LinkedHashMap<>();
        public final List<String> notes = new ArrayList<>();
    }
    public static final class Token {
        public final String text;
        public final float left, top, right, bottom;
        public Token(String text, float left, float top, float right, float bottom) {
            this.text = text;
            this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        }
        float y() { return (top + bottom) / 2; }
        float x() { return (left + right) / 2; }
        float height() { return Math.max(1, bottom - top); }
    }
    private static String compact(String text) {
        return text.replaceAll("\\s+", "").replace('：', ':').replace('／', '/')
            .replace('．', '.').replace('（', '(').replace('）', ')');
    }
    private static String item(String text) {
        text = compact(text).toUpperCase(Locale.ROOT);
        if (text.contains("高密度") || text.matches(".*\\bHDL(?:-C)?\\b.*")) return "HDL";
        if (text.contains("低密度") || text.matches(".*\\bLDL(?:-C)?\\b.*")) return "LDL";
        if (text.contains("甘油三酯") || text.matches(".*\\bTG\\b.*")) return "TG";
        if (text.contains("总胆固醇") || text.matches(".*\\bTC\\b.*")) return "TC";
        return null;
    }
    private static String nameAt(Token anchor, List<Token> tokens) {
        StringBuilder text = new StringBuilder(anchor.text);
        float edge = anchor.right;
        for (Token next : tokens) {
            if (next.left < anchor.right || Math.abs(next.y() - anchor.y()) > anchor.height() * .6f) continue;
            if (next.left - edge > anchor.height() * 2) break;
            if (compact(next.text).matches(".*\\d.*")) break;
            text.append(next.text);
            edge = next.right;
        }
        return text.toString();
    }
    private static boolean sameHeaderRow(Token left, Token right) {
        return Math.abs(left.y() - right.y()) <= Math.max(left.height(), right.height()) * .7f;
    }
    private static boolean hasResultColumnContext(Token header, List<Token> tokens) {
        boolean referenceFound = false;
        for (Token token : tokens) {
            if (token.left < header.right || !sameHeaderRow(header, token)) continue;
            String text = compact(token.text);
            if (text.equals("单位")) return referenceFound;
            if (text.equals("参考范围")) {
                if (referenceFound) return false;
                referenceFound = true;
            } else if (text.equals("结果") || text.contains("名称")) {
                return false;
            }
        }
        return false;
    }
    private static List<Token> resultHeaders(List<Token> tokens) {
        List<Token> headers = new ArrayList<>();
        for (Token token : tokens) {
            String text = compact(token.text);
            if (text.equals("结果")) {
                headers.add(token);
                continue;
            }
            Token candidate = token;
            if (text.equals("结")) {
                for (Token next : tokens) {
                    if (next.left < token.right || !sameHeaderRow(token, next)) continue;
                    if (next.left - token.right > token.height()) break;
                    if (compact(next.text).equals("果")) {
                        candidate = new Token("结果", token.left, Math.min(token.top, next.top),
                                next.right, Math.max(token.bottom, next.bottom));
                        text = "结果";
                        break;
                    }
                }
            }
            // A one-glyph OCR error needs both adjacent table headers as evidence.
            if (text.length() == 2 && (text.startsWith("结") || text.endsWith("果"))
                    && hasResultColumnContext(candidate, tokens)) headers.add(candidate);
        }
        return headers;
    }
    private static boolean crossesTableBoundary(Token label, Token header, List<Token> tokens) {
        for (Token token : tokens) {
            if (token.left <= label.left || token.right >= header.left || !sameHeaderRow(header, token)) continue;
            String text = compact(token.text);
            if (text.equals("单位") || text.equals("参考范围")) return true;
        }
        return false;
    }
    public static Report parse(List<Token> input) {
        Report report = new Report();
        List<Token> tokens = new ArrayList<>(input);
        tokens.sort(Comparator.comparingDouble(t -> t.left));
        List<Token> headers = resultHeaders(tokens);
        report.date = findDate(tokens);
        if (report.date.isEmpty()) report.notes.add("日期未能唯一识别，请填写采样日期。");
        Set<String> ambiguous = new HashSet<>();
        for (Token label : tokens) {
            String key = item(nameAt(label, tokens));
            if (key == null) continue;
            Token header = null;
            for (Token token : headers) {
                if (token.top >= label.top || token.x() <= label.left || crossesTableBoundary(label, token, tokens)) continue;
                if (header == null || token.x() < header.x()) header = token;
            }
            // Without a result-column header, a reference bound could look like a value.
            if (header == null) continue;
            List<Token> candidates = new ArrayList<>();
            for (Token token : tokens) {
                if (token.left <= label.left || token.y() < label.y() - label.height() * .65f
                    || token.y() > label.y() + label.height() * 1.4f) continue;
                if (header != null && Math.abs(token.x() - header.x()) > Math.max(header.right - header.left, label.height()) * 1.3f) continue;
                if (NUMBER.matcher(compact(token.text)).matches()) candidates.add(token);
            }
            candidates.sort(Comparator.comparingDouble(t -> t.left));
            if (candidates.isEmpty()) continue;
            Token valueToken = candidates.get(0);
            // Use the nearest row in the result column. A tie remains for manual review.
            if (header != null) {
                candidates.sort(Comparator.comparingDouble(t -> Math.abs(t.y() - label.y())));
                valueToken = candidates.get(0);
                if (candidates.size() > 1 && Math.abs(Math.abs(candidates.get(1).y() - label.y())
                    - Math.abs(valueToken.y() - label.y())) < label.height() * .15f) continue;
            }
            float columnEnd = Float.MAX_VALUE;
            for (Token token : headers) {
                if (token.x() > valueToken.x() + label.height() * 3)
                    columnEnd = Math.min(columnEnd, token.x() - label.height() * 3);
            }
            StringBuilder units = new StringBuilder();
            for (Token token : tokens) {
                if (token.left >= valueToken.right && token.left < columnEnd
                    && Math.abs(token.y() - valueToken.y()) < valueToken.height() * .8f)
                    units.append(token.text);
            }
            String unitText = compact(units.toString()).toLowerCase(Locale.ROOT);
            if (!unitText.contains("mmol/l") || unitText.contains("mg/dl")) continue;
            double value = Double.parseDouble(compact(valueToken.text));
            if (!(value > 0) || !Double.isFinite(value)) continue;
            Double previous = report.values.put(key, value);
            if (previous != null && Double.compare(previous, value) != 0) ambiguous.add(key);
        }
        for (String key : ambiguous) report.values.remove(key);
        for (String key : ITEMS) if (!report.values.containsKey(key))
            report.notes.add(key + " 未能可靠识别，请对照原图补充；可以留空。");
        return report;
    }
    private static String findDate(List<Token> tokens) {
        for (String label : new String[]{"采样", "采血", "采集", "报告"}) {
            Set<String> dates = new HashSet<>();
            boolean sourceFound = false;
            for (Token anchor : tokens) {
                if (!compact(anchor.text).contains(label)) continue;
                sourceFound = true;
                StringBuilder row = new StringBuilder();
                for (Token token : tokens) {
                    if (token.left < anchor.left || Math.abs(token.y() - anchor.y()) >= anchor.height() * .7f) continue;
                    String tokenText = compact(token.text);
                    if (token != anchor && (tokenText.contains("采样") || tokenText.contains("采血")
                        || tokenText.contains("采集") || tokenText.contains("报告")
                        || tokenText.contains("申请") || tokenText.contains("接收"))) break;
                    row.append(token.text);
                }
                Matcher matcher = DATE.matcher(compact(row.toString()));
                if (matcher.find()) {
                    String date = validDate(matcher);
                    if (!date.isEmpty()) dates.add(date);
                }
            }
            if (dates.size() == 1) return dates.iterator().next();
            if (sourceFound) return "";
        }
        return "";
    }
    private static String validDate(Matcher match) {
        try {
            return LocalDate.of(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)),
                Integer.parseInt(match.group(3))).toString();
        } catch (RuntimeException error) { return ""; }
    }
    public static boolean validDate(String text) {
        try { return LocalDate.parse(text).toString().equals(text); }
        catch (DateTimeParseException error) { return false; }
    }
}
