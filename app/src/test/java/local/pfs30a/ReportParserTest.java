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
    @Test public void acceptsOneMisreadHeaderCharacterWithTableContext() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("结渠",240,100,34), token("参考范围",348,100,84), token("单位",460,100,49),
            token("结果",900,100,34), token("参考范围",1010,100,84), token("单位",1130,100,49),
            token("总胆固醇",90,200,120), token("3.25",240,200,40), token("mmol/L",470,200,60),
            token("甘油三酯",90,260,120), token("1.15",240,260,40), token("mmol/L",470,260,60),
            token("高密度脂蛋白胆",90,320,140), token("固醇",90,345,40),
            token("1.20",240,332,40), token("mmol/L",470,332,60),
            token("低密度脂蛋白胆",90,390,140), token("固醇",90,415,40),
            token("1.80",240,402,40), token("mmol/L",470,402,60));
        ReportParser.Report report = ReportParser.parse(tokens);
        assertEquals(4, report.values.size());
        assertEquals(3.25, report.values.get("TC"), 0);
        assertEquals(1.15, report.values.get("TG"), 0);
        assertEquals(1.20, report.values.get("HDL"), 0);
        assertEquals(1.80, report.values.get("LDL"), 0);
    }
    @Test public void acceptsSplitResultHeaderWithTableContext() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("结",240,100,16), token("果",258,100,16),
            token("参考范围",348,100,84), token("单位",460,100,49),
            token("总胆固醇",90,200,120), token("3.25",240,200,40), token("mmol/L",470,200,60));
        assertEquals(3.25, ReportParser.parse(tokens).values.get("TC"), 0);
    }
    @Test public void rejectsUnsupportedHeaderAndOtherTablesResults() {
        List<ReportParser.Token> tokens = Arrays.asList(
            token("未知",240,100,34), token("参考范围",348,100,84), token("单位",460,100,49),
            token("结果",900,100,34), token("参考范围",1010,100,84), token("单位",1130,100,49),
            token("总胆固醇",90,200,120), token("3.25",240,200,40), token("mmol/L",470,200,60),
            token("无关项目",740,200,120), token("9.99",900,200,40), token("mmol/L",1130,200,60));
        assertFalse(ReportParser.parse(tokens).values.containsKey("TC"));
        tokens = Arrays.asList(token("结渠",240,100,34),
            token("总胆固醇",90,200,120), token("3.25",240,200,40), token("mmol/L",470,200,60));
        assertTrue(ReportParser.parse(tokens).values.isEmpty());
    }
}
