package local.pfs30a;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.text.InputType;
import android.widget.*;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import java.util.*;
import java.io.InputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Image picker and local OCR. Only user-confirmed numeric fields leave this component. */
public final class ReportImporter {
    private static final int REQUEST_IMAGE = 7162;
    private final Activity activity;
    private final TextRecognizer recognizer;
    private Consumer<ReportParser.Report> onConfirmed;
    private AlertDialog progress;
    private volatile boolean closed;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();

    public ReportImporter(Activity activity) {
        this.activity = activity;
        recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
    }
    public void setOnConfirmed(Consumer<ReportParser.Report> callback) {
        onConfirmed = callback;
    }
    public void start(Consumer<ReportParser.Report> callback) {
        setOnConfirmed(callback);
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        try { activity.startActivityForResult(intent, REQUEST_IMAGE); }
        catch (RuntimeException error) { showEditor(new ReportParser.Report(), "无法打开图片选择器，可手动填写报告。", null); }
    }
    public boolean handleResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_IMAGE) return false;
        if (closed || resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri uri = data.getData();
        progress = new AlertDialog.Builder(activity).setMessage("正在手机本地识别报告…").setCancelable(false).show();
        decoder.execute(() -> {
            try {
                Bitmap bitmap = decodeImage(uri);
                float scale = Math.min(1f, 1600f / Math.max(bitmap.getWidth(), bitmap.getHeight()));
                Bitmap preview = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                    Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
                activity.runOnUiThread(() -> {
                    if (!closed) recognize(bitmap, preview);
                });
            } catch (Exception | OutOfMemoryError error) {
                activity.runOnUiThread(() -> {
                    if (closed) return;
                    dismissProgress();
                    showEditor(new ReportParser.Report(), "无法读取这张图片，可手动填写报告。", null);
                });
            }
        });
        return true;
    }
    private Bitmap decodeImage(Uri uri) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(stream, null, options);
        }
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("无法读取图像尺寸");
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 4096)
            options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap bitmap;
        try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(stream, null, options);
        }
        if (bitmap == null) throw new IOException("无法读取图像");
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
            orientation = new ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException ignored) {
            // Some image providers return formats without EXIF metadata.
        }
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(-90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(-90); break;
            default: return bitmap;
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
    }
    private void recognize(Bitmap bitmap, Bitmap preview) {
        recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnSuccessListener(result -> {
            if (closed) return;
            dismissProgress();
            List<ReportParser.Token> tokens = new ArrayList<>();
            for (Text.TextBlock block : result.getTextBlocks()) {
                for (Text.Line line : block.getLines()) {
                    for (Text.Element element : line.getElements()) {
                        Rect box = element.getBoundingBox();
                        if (box != null) tokens.add(new ReportParser.Token(element.getText(), box.left, box.top, box.right, box.bottom));
                    }
                }
            }
            ReportParser.Report report = ReportParser.parse(tokens);
            showEditor(report, String.join("\n", report.notes), preview);
        }).addOnFailureListener(error -> {
            if (closed) return;
            dismissProgress();
            showEditor(new ReportParser.Report(), "识别失败，可对照图片手动填写。", preview);
        });
    }
    private void showEditor(ReportParser.Report draft, String message, Bitmap image) {
        if (closed || activity.isFinishing()) return;
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);
        TextView hint = new TextView(activity);
        hint.setText("请核对采样日期和四项结果，单位均为 mmol/L。缺失项目可留空。\n" + message);
        content.addView(hint);
        EditText date = field(content, "采样日期（yyyy-MM-dd）", draft.date, false);
        Map<String, EditText> inputs = new LinkedHashMap<>();
        String[] names = {"TC · 总胆固醇", "TG · 甘油三酯", "HDL · 高密度脂蛋白", "LDL · 低密度脂蛋白"};
        for (int i = 0; i < ReportParser.ITEMS.length; i++) {
            String key = ReportParser.ITEMS[i];
            Double value = draft.values.get(key);
            inputs.put(key, field(content, names[i], value == null ? "" : Double.toString(value), true));
        }
        if (image != null) {
            ImageView preview = new ImageView(activity);
            preview.setAdjustViewBounds(true);
            preview.setImageBitmap(image);
            content.addView(preview);
        }
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("核对医院报告").setView(scroll)
            .setPositiveButton("确认，选择配对记录", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            ReportParser.Report confirmed = new ReportParser.Report();
            confirmed.date = date.getText().toString().trim();
            if (!ReportParser.validDate(confirmed.date)) { date.setError("请输入有效的 yyyy-MM-dd 日期"); return; }
            for (Map.Entry<String, EditText> input : inputs.entrySet()) {
                String text = input.getValue().getText().toString().trim();
                if (text.isEmpty()) continue;
                try {
                    double value = Double.parseDouble(text);
                    if (!Double.isFinite(value) || value <= 0) throw new NumberFormatException();
                    confirmed.values.put(input.getKey(), value);
                } catch (NumberFormatException error) { input.getValue().setError("请输入大于 0 的数值"); return; }
            }
            if (confirmed.values.isEmpty()) { hint.setText("请至少填写一项医院检测结果。"); return; }
            dialog.dismiss();
            if (onConfirmed != null) onConfirmed.accept(confirmed);
        }));
        dialog.show();
    }
    private EditText field(LinearLayout parent, String label, String value, boolean numeric) {
        TextView title = new TextView(activity);
        title.setText(label);
        parent.addView(title);
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL : InputType.TYPE_CLASS_TEXT);
        input.setText(value);
        parent.addView(input);
        return input;
    }
    private void dismissProgress() {
        if (progress != null) { progress.dismiss(); progress = null; }
    }
    public void close() {
        closed = true;
        dismissProgress();
        decoder.shutdownNow();
        recognizer.close();
    }
}
