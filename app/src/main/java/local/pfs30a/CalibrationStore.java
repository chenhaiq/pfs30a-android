package local.pfs30a;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Additive storage. Original instrument records are never updated by calibration. */
public final class CalibrationStore {
    public static final String[] METRICS = {"TC", "TG", "HDL", "LDL"};
    private final SQLiteDatabase db;

    public static final class Batch {
        public final long id;
        public final String code, start, end;

        Batch(long id, String code, String start, String end) {
            this.id = id;
            this.code = code;
            this.start = start;
            this.end = end;
        }
    }

    public static final class Pair {
        public long id, batchId;
        public String hospitalDate, deviceReport, deviceDate;
        public final Map<String, Double> hospitalValues = new LinkedHashMap<>();
        public final Map<String, Double> rawValues = new LinkedHashMap<>();
    }

    public static final class Result {
        public Batch batch;
        private boolean ratioCalibrated;
        public final Map<String, String> originalValues = new LinkedHashMap<>();
        public final Map<String, String> calibratedValues = new LinkedHashMap<>();
        public final Map<String, Double> factors = new LinkedHashMap<>();

        public boolean isCalibrated(String metric) {
            if ("TC/HDL".equals(metric)) {
                return ratioCalibrated;
            }
            return factors.containsKey(metric)
                    && CalibrationMath.numeric(originalValues.get(metric)) != null;
        }
    }

    public CalibrationStore(SQLiteDatabase db) {
        this.db = db;
        db.beginTransaction();
        try {
            db.execSQL("CREATE TABLE IF NOT EXISTS strip_batches ("
                    + "id INTEGER PRIMARY KEY, code TEXT NOT NULL UNIQUE, "
                    + "start_date TEXT NOT NULL, end_date TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS calibration_pairs ("
                    + "id INTEGER PRIMARY KEY, batch_id INTEGER NOT NULL, "
                    + "hospital_date TEXT NOT NULL, device_report TEXT NOT NULL, "
                    + "device_date TEXT NOT NULL, "
                    + "hospital_tc REAL, raw_tc REAL, hospital_tg REAL, raw_tg REAL, "
                    + "hospital_hdl REAL, raw_hdl REAL, hospital_ldl REAL, raw_ldl REAL, "
                    + "UNIQUE(batch_id, hospital_date))");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public List<Batch> batches() {
        List<Batch> batches = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT id,code,start_date,end_date FROM strip_batches "
                + "ORDER BY start_date,id", null)) {
            while (cursor.moveToNext()) {
                batches.add(new Batch(cursor.getLong(0), cursor.getString(1),
                        cursor.getString(2), cursor.getString(3)));
            }
        }
        return batches;
    }

    public Batch batchForDate(String value) {
        if (value == null || value.length() < 10) return null;
        String date = CalibrationMath.date(value.substring(0, 10));
        for (Batch batch : batches()) {
            if (CalibrationMath.contains(batch.start, batch.end, date)) return batch;
        }
        return null;
    }

    /** Empty endpoints represent unbounded dates. End dates are inclusive. */
    public long saveBatch(long id, String code, String start, String end) {
        code = code.trim();
        start = start.trim();
        end = end.trim();
        if (code.isEmpty() || code.length() > 40) {
            throw new IllegalArgumentException("请填写有效的试纸 code（最多 40 字符）");
        }
        if (!start.isEmpty()) start = CalibrationMath.date(start);
        if (!end.isEmpty()) end = CalibrationMath.date(end);
        if (!start.isEmpty() && !end.isEmpty() && start.compareTo(end) > 0) {
            throw new IllegalArgumentException("结束日期应晚于或等于开始日期");
        }
        db.beginTransaction();
        try {
            boolean exists = id == 0;
            for (Batch batch : batches()) {
                if (batch.id == id) {
                    exists = true;
                    continue;
                }
                if (batch.code.equals(code)) throw new IllegalArgumentException("该 code 已存在");
                if (CalibrationMath.overlaps(start, end, batch.start, batch.end)) {
                    throw new IllegalArgumentException("使用日期与 code " + batch.code + " 重叠");
                }
            }
            if (!exists) throw new IllegalArgumentException("批次已不存在，请刷新后重试");
            for (Pair pair : pairs(id)) {
                if (!CalibrationMath.contains(start, end, pair.deviceDate.substring(0, 10))) {
                    throw new IllegalArgumentException("日期调整会排除已配对的仪器记录，请先移除对应校准");
                }
            }
            ContentValues row = new ContentValues();
            row.put("code", code);
            row.put("start_date", start);
            row.put("end_date", end);
            if (id == 0) id = db.insertOrThrow("strip_batches", null, row);
            else db.update("strip_batches", row, "id=?", new String[]{Long.toString(id)});
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    public List<Pair> pairs(long batchId) {
        List<Pair> result = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT id,batch_id,hospital_date,device_report,device_date,"
                + "hospital_tc,raw_tc,hospital_tg,raw_tg,hospital_hdl,raw_hdl,hospital_ldl,raw_ldl "
                + "FROM calibration_pairs WHERE batch_id=? ORDER BY hospital_date DESC,id DESC",
                new String[]{Long.toString(batchId)})) {
            while (cursor.moveToNext()) {
                Pair pair = new Pair();
                pair.id = cursor.getLong(0);
                pair.batchId = cursor.getLong(1);
                pair.hospitalDate = cursor.getString(2);
                pair.deviceReport = cursor.getString(3);
                pair.deviceDate = cursor.getString(4);
                for (int i = 0; i < METRICS.length; i++) {
                    int column = 5 + i * 2;
                    if (!cursor.isNull(column) && !cursor.isNull(column + 1)) {
                        pair.hospitalValues.put(METRICS[i], cursor.getDouble(column));
                        pair.rawValues.put(METRICS[i], cursor.getDouble(column + 1));
                    }
                }
                result.add(pair);
            }
        }
        return result;
    }

    /** One hospital sampling date per batch contributes once. Re-import updates that pair. */
    public long savePair(long batchId, String hospitalDate, String deviceReport,
                         Map<String, Double> hospital) {
        hospitalDate = CalibrationMath.date(hospitalDate);
        db.beginTransaction();
        try {
            String csv, deviceDate;
            try (Cursor source = db.rawQuery("SELECT csv,date FROM records WHERE report=?",
                    new String[]{deviceReport})) {
                if (!source.moveToFirst()) throw new IllegalArgumentException("配对的仪器记录不存在");
                csv = source.getString(0);
                deviceDate = source.getString(1);
            }
            Batch batch = batchForDate(deviceDate);
            if (batch == null || batch.id != batchId) {
                throw new IllegalArgumentException("仪器记录日期与所选试纸批次不匹配");
            }
            String[] raw = csv.split(",", -1);
            if (raw.length < 8 || !"mmol/L".equals(raw[2])) {
                throw new IllegalArgumentException("校准配对需要 mmol/L 单位的完整仪器记录");
            }
            ContentValues row = new ContentValues();
            row.put("batch_id", batchId);
            row.put("hospital_date", hospitalDate);
            row.put("device_report", deviceReport);
            row.put("device_date", deviceDate);
            int count = 0;
            for (int i = 0; i < METRICS.length; i++) {
                String metric = METRICS[i];
                String column = metric.toLowerCase(java.util.Locale.US);
                row.putNull("hospital_" + column);
                row.putNull("raw_" + column);
                Double value = hospital.get(metric);
                if (value == null) continue;
                CalibrationMath.positive(value);
                Double original = CalibrationMath.numeric(raw[3 + i]);
                if (original == null) {
                    throw new IllegalArgumentException(metric + " 仪器值不能用于校准，请留空该医院指标");
                }
                CalibrationMath.positive(value / original);
                row.put("hospital_" + column, value);
                row.put("raw_" + column, original);
                count++;
            }
            if (count == 0) throw new IllegalArgumentException("请至少填写一项医院检测值");
            long id = 0;
            try (Cursor existing = db.rawQuery("SELECT id FROM calibration_pairs "
                    + "WHERE batch_id=? AND hospital_date=?",
                    new String[]{Long.toString(batchId), hospitalDate})) {
                if (existing.moveToFirst()) id = existing.getLong(0);
            }
            if (id == 0) id = db.insertOrThrow("calibration_pairs", null, row);
            else db.update("calibration_pairs", row, "id=?", new String[]{Long.toString(id)});
            db.setTransactionSuccessful();
            return id;
        } finally {
            db.endTransaction();
        }
    }

    public void removePair(long id) {
        db.delete("calibration_pairs", "id=?", new String[]{Long.toString(id)});
    }

    public Result adjusted(String csv) {
        Result result = new Result();
        String[] row = csv.split(",", -1);
        if (row.length < 8) return result;
        for (int i = 0; i < METRICS.length; i++) result.originalValues.put(METRICS[i], row[3 + i]);
        result.originalValues.put("TC/HDL", row[7]);
        result.calibratedValues.putAll(result.originalValues);
        result.batch = batchForDate(row[1]);
        if (result.batch == null || !"mmol/L".equals(row[2])) return result;
        List<Pair> pairs = pairs(result.batch.id);
        Map<String, Double> adjusted = new LinkedHashMap<>();
        for (String metric : METRICS) {
            List<Double> ratios = new ArrayList<>();
            for (Pair pair : pairs) {
                if (pair.hospitalValues.containsKey(metric)) {
                    ratios.add(pair.hospitalValues.get(metric) / pair.rawValues.get(metric));
                }
            }
            Double raw = CalibrationMath.numeric(result.originalValues.get(metric));
            if (raw == null) continue;
            double factor = CalibrationMath.meanFactor(ratios);
            double value = raw * factor;
            if (!Double.isFinite(value) || value <= 0) continue;
            adjusted.put(metric, value);
            if (!ratios.isEmpty()) {
                result.factors.put(metric, factor);
                result.calibratedValues.put(metric, CalibrationMath.format(value));
            }
        }
        if ((result.factors.containsKey("TC") || result.factors.containsKey("HDL"))
                && adjusted.containsKey("TC") && adjusted.containsKey("HDL")) {
            double ratio = adjusted.get("TC") / adjusted.get("HDL");
            if (Double.isFinite(ratio) && ratio > 0) {
                result.calibratedValues.put("TC/HDL", CalibrationMath.format(ratio));
                result.ratioCalibrated = true;
            }
        }
        return result;
    }
}
