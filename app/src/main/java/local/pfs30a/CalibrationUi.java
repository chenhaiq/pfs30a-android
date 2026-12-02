package local.pfs30a;

import android.app.Activity;
import android.app.AlertDialog;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.text.InputType;
import android.view.View;
import android.widget.*;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Explicit review of batch dates and hospital/device pairs before storing coefficients. */
final class CalibrationUi {
    private final Activity activity;
    private final CalibrationStore store;
    private final SQLiteDatabase db;
    private final Runnable changed;
    private final ReportImporter importer;
    private AlertDialog manager;

    CalibrationUi(Activity activity, CalibrationStore store, SQLiteDatabase db,
                  ReportImporter importer, Runnable changed) {
        this.activity = activity;
        this.store = store;
        this.db = db;
        this.importer = importer;
        this.changed = changed;
    }

    void show() {
        LinearLayout body = column();
        text(body, "按批次校准", 22);
        text(body, "导入医院报告后，核对采样日期及指标，并选择对应的仪器原始记录。各项校准系数为医院值 ÷ 仪器值，同批多次配对取平均。", 15);
        text(body, "校准值为估算值，跨日配对可能包含生理变化，请优先选择同日、相近采样条件的记录。", 14);
        button(body, "导入医院报告图片", () -> { manager.dismiss(); importer.start(this::pair); });
        button(body, "添加试纸批次", () -> editBatch(null));
        for (CalibrationStore.Batch batch : store.batches()) {
            text(body, "CODE " + batch.code + "  ·  " +
                    (batch.start.isEmpty() ? "最早" : batch.start) + " 至 " +
                    (batch.end.isEmpty() ? "至今" : batch.end), 18);
            button(body, "编辑此批次日期", () -> editBatch(batch));
            List<CalibrationStore.Pair> pairs = store.pairs(batch.id);
            if (pairs.isEmpty()) text(body, "尚无校准配对，显示仪器原始值", 14);
            for (CalibrationStore.Pair pair : pairs) {
                StringBuilder detail = new StringBuilder("医院 ").append(pair.hospitalDate)
                        .append(" · 仪器 ").append(pair.deviceDate);
                for (Map.Entry<String, Double> item : pair.hospitalValues.entrySet()) {
                    detail.append("\n").append(item.getKey()).append("  医院 ")
                            .append(item.getValue()).append(" / 原始 ").append(pair.rawValues.get(item.getKey()));
                }
                text(body, detail.toString(), 14);
                button(body, "移除此配对", () -> new AlertDialog.Builder(activity)
                        .setMessage("移除后将根据其余配对重新计算此批次校准值。")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("移除", (dialog, which) -> {
                            store.removePair(pair.id);
                            changed.run();
                            manager.dismiss();
                            show();
                        }).show());
            }
        }
        manager = dialog("批次与校准", body).setPositiveButton("关闭", null).show();
    }

    private void editBatch(CalibrationStore.Batch batch) {
        LinearLayout body = column();
        EditText code = field(body, "试纸 CODE", batch == null ? "" : batch.code);
        EditText start = field(body, "开始日期 yyyy-MM-dd，可留空表示最早", batch == null ? "" : batch.start);
        EditText end = field(body, "结束日期 yyyy-MM-dd，可留空表示至今", batch == null ? "" : batch.end);
        TextView error = text(body, "", 14);
        AlertDialog dialog = dialog("试纸批次", body).setNegativeButton("取消", null)
                .setPositiveButton("保存", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                store.saveBatch(batch == null ? 0 : batch.id, code.getText().toString().trim(),
                        start.getText().toString().trim(), end.getText().toString().trim());
                changed.run();
                dialog.dismiss();
                manager.dismiss();
                show();
            } catch (IllegalArgumentException exception) { error.setText(exception.getMessage()); }
        }));
        dialog.show();
    }

    void pair(ReportParser.Report report) {
        List<String> rows = new ArrayList<>();
        try (Cursor cursor = db.rawQuery("SELECT csv FROM records ORDER BY date DESC, report DESC", null)) {
            while (cursor.moveToNext()) rows.add(cursor.getString(0));
        }
        rows.sort(Comparator.comparingLong(row -> distance(row, report.date)));
        LinearLayout body = column();
        text(body, "医院采样日期 " + report.date + "\n" + report.values + " mmol/L", 16);
        CalibrationStore.Batch reportBatch = store.batchForDate(report.date);
        text(body, "报告日期对应批次 " + (reportBatch == null ? "待分配" : "CODE " + reportBatch.code), 14);
        text(body, "选择一次仪器原始检测进行配对。按与报告日期的距离排序，批次以选定仪器记录日期为准。", 14);
        List<String> options = new ArrayList<>();
        options.add("请选择配对记录");
        for (String csv : rows) {
            String[] row = csv.split(",", -1);
            CalibrationStore.Batch batch = store.batchForDate(row[1]);
            options.add(row[1] + " · #" + row[0] + " · " +
                    (batch == null ? "批次待分配" : "CODE " + batch.code) +
                    " · LDL " + row[6] + " " + row[2]);
        }
        Spinner selection = new Spinner(activity);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        selection.setAdapter(adapter);
        body.addView(selection);
        TextView error = text(body, "", 14);
        AlertDialog dialog = dialog("配对原始记录", body).setNegativeButton("取消", null)
                .setPositiveButton("核对系数", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int position = selection.getSelectedItemPosition();
            if (position == 0) { error.setText("请选择配对记录；没有记录时请先从仪器接收。"); return; }
            String csv = rows.get(position - 1);
            CalibrationStore.Batch batch = store.batchForDate(csv.split(",", -1)[1]);
            if (batch == null) { error.setText("这条仪器记录尚未分配试纸批次，请先管理批次日期。"); return; }
            confirmPair(report, csv, batch, dialog, error);
        }));
        dialog.show();
    }

    private void confirmPair(ReportParser.Report report, String csv, CalibrationStore.Batch batch,
                             AlertDialog pairing, TextView error) {
        String[] row = csv.split(",", -1);
        if (!row[2].equals("mmol/L")) { error.setText("目前校准配对支持 mmol/L 原始记录。"); return; }
        StringBuilder details = new StringBuilder("CODE ").append(batch.code)
                .append("\n医院 ").append(report.date).append("\n仪器 ").append(row[1])
                .append(" · #").append(row[0]).append("\n");
        String[] items = {"TC", "TG", "HDL", "LDL"};
        try {
            for (int i = 0; i < items.length; i++) {
                Double hospital = report.values.get(items[i]);
                if (hospital == null) continue;
                double raw = Double.parseDouble(row[i + 3]);
                if (!Double.isFinite(raw) || raw <= 0) throw new NumberFormatException();
                details.append("\n").append(items[i]).append("  ")
                        .append(hospital).append(" ÷ ").append(raw).append(" = ")
                        .append(String.format(Locale.US, "%.4f", hospital / raw));
            }
        } catch (NumberFormatException exception) {
            error.setText("所选原始记录存在无效结果，请选择各配对项目均为正数的记录。");
            return;
        }
        CalibrationStore.Batch hospitalBatch = store.batchForDate(report.date);
        if (hospitalBatch != null && hospitalBatch.id != batch.id) {
            details.append("\n\n报告日期对应 CODE ").append(hospitalBatch.code)
                    .append("，所选仪器记录对应 CODE ").append(batch.code)
                    .append("。请特别核对试纸批次；保存将作用于所选仪器批次。");
        }
        if (!row[1].startsWith(report.date)) details.append("\n\n采样日期不同，请确认这两次检测适合用于配对。");
        details.append("\n\n保存后应用于此批次所有记录。同批同日医院报告将更新已有配对。");
        new AlertDialog.Builder(activity).setTitle("确认校准配对").setMessage(details.toString())
                .setNegativeButton("返回核对", null).setPositiveButton("保存校准", (d, w) -> {
                    try {
                        store.savePair(batch.id, report.date, csv, report.values);
                        pairing.dismiss();
                        changed.run();
                        Toast.makeText(activity, "已保存，记录与图表已重新计算", Toast.LENGTH_LONG).show();
                    } catch (IllegalArgumentException exception) { error.setText(exception.getMessage()); }
                }).show();
    }

    private long distance(String csv, String date) {
        try {
            return Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(date),
                    LocalDate.parse(csv.split(",", -1)[1].substring(0, 10))));
        } catch (Exception exception) { return Long.MAX_VALUE; }
    }

    private LinearLayout column() {
        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        body.setPadding(padding, padding, padding, padding);
        return body;
    }
    private TextView text(LinearLayout body, String value, int size) {
        TextView view = new TextView(activity);
        view.setText(value); view.setTextSize(size); view.setPadding(0, 10, 0, 10);
        body.addView(view); return view;
    }
    private EditText field(LinearLayout body, String title, String value) {
        text(body, title, 14);
        EditText field = new EditText(activity);
        field.setSingleLine(true); field.setText(value);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        body.addView(field); return field;
    }
    private void button(LinearLayout body, String title, Runnable action) {
        Button button = new Button(activity); button.setText(title);
        button.setOnClickListener(v -> action.run()); body.addView(button);
    }
    private AlertDialog.Builder dialog(String title, LinearLayout body) {
        ScrollView scroll = new ScrollView(activity); scroll.addView(body);
        return new AlertDialog.Builder(activity).setTitle(title).setView(scroll);
    }
}
