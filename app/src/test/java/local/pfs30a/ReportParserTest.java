package local.pfs30a;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReportParserTest {
    private ReportParser.Token token(String text, int x, int y, int width) {
        return new ReportParser.Token(text, x, y, x + width, y + 20);
    }
    @Test public void extractsSplitLabelWithinCorrectTableColumn() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("结果", 240, 100, 40), token("结果", 740, 100, 40),
            token("高密度脂蛋白胆", 90, 200, 140), token("固醇",90,222,40),
            token("1.25", 240, 212, 40), token("1.00-2.00",340,212,90),
            token("mmol/L",460,212,70), token("8.00",740,212,40),
            token("低密度脂蛋白",90,270,140), token("1.85",240,280,40),
            token("mmol/L",460,280,70),
            token("采样时间:", 30, 400, 100), token("2025-3-2",140,400,100),
            token("报告时间:", 450,400,100), token("2025-3-3",560,400,100));
        ReportParser.Report report = ReportParser.parse(tokens);
        assertEquals("2025-03-02", report.date);
        assertEquals(1.25, report.values.get("HDL"), 0);
        assertEquals(1.85, report.values.get("LDL"), 0);
        assertFalse(report.values.containsKey("TC"));
    }
    @Test public void requiresResultColumnAndMatchingUnits() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("总胆固醇",90,200,120), token("2.00",340,200,40), token("mmol/L",460,200,70));
        assertTrue(ReportParser.parse(tokens).values.isEmpty());
        tokens = Arrays.asList(
            token("结果",240,100,40), token("总胆固醇",90,200,120),
            token("120",240,200,40), token("mg/dL",460,200,70));
        assertTrue(ReportParser.parse(tokens).values.isEmpty());
    }
    @Test public void doesNotTakeAdjacentReportDateAsSamplingDate() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("采样时间:",30,400,100), token("报告时间:",450,400,100),
            token("2025-03-03",560,400,120));
        assertEquals("", ReportParser.parse(tokens).date);
    }
    @Test public void rejectsInvalidDateAndAmbiguousValues() {
        assertFalse(ReportParser.validDate("2025-02-30"));
        List<ReportParser.Token> tokens = Arrays.asList(
            token("结果",240,100,40), token("甘油三酯",90,200,120),
            token("1.05",240,200,40), token("mmol/L",460,200,70),
            token("甘油三酯",90,260,120), token("1.15",240,260,40), token("mmol/L",460,260,70));
        assertFalse(ReportParser.parse(tokens).values.containsKey("TG"));
    }
}
