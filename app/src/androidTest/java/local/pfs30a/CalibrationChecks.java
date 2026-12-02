package local.pfs30a;

import android.app.Instrumentation;
import android.os.Bundle;
import android.database.sqlite.SQLiteDatabase;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import java.io.File;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Device checks use isolated synthetic records. Optional OCR image is supplied locally. */
public class CalibrationChecks extends Instrumentation {
    private Bundle arguments;
    public void onCreate(Bundle args) { super.onCreate(args); arguments=args; start(); }
    public void onStart() {
        Bundle result=new Bundle();
        try {
            checkStorage();
            result.putString("storage", "PASS");
            String image=arguments.getString("image");
            if(image!=null && "true".equals(arguments.getString("editor"))) {
                checkEditor(image, result);
            } else if(image!=null) {
                TextRecognizer recognizer=TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
                try {
                    InputImage input=InputImage.fromFilePath(getTargetContext(),Uri.fromFile(new File(image)));
                    Text text=Tasks.await(recognizer.process(input),120,TimeUnit.SECONDS);
                    List<ReportParser.Token> tokens=new ArrayList<>();
                    for(Text.TextBlock block:text.getTextBlocks()) for(Text.Line line:block.getLines())
                        for(Text.Element element:line.getElements()) {
                            Rect r=element.getBoundingBox();
                            if(r!=null) tokens.add(new ReportParser.Token(element.getText(),r.left,r.top,r.right,r.bottom));
                        }
                    ReportParser.Report report=ReportParser.parse(tokens);
                    result.putString("ocr_date", report.date);
                    result.putString("ocr_values", report.values.toString());
                    check(report.values.size()==4 && !report.date.isEmpty(),"OCR requires date and four values");
                } finally { recognizer.close(); }
            }
            finish(-1,result);
        } catch(Exception error) {
            result.putString("failure",error.toString()); finish(0,result);
        }
    }
    /** Exercises the production picker-result, decode, recognition and editor population path. */
    private void checkEditor(String image, Bundle result) {
        MainActivity activity=(MainActivity)startActivitySync(new android.content.Intent(
                getTargetContext(),MainActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
        android.content.Intent data=new android.content.Intent().setData(Uri.fromFile(new File(image)));
        runOnMainSync(() -> activity.onActivityResult(7162, android.app.Activity.RESULT_OK, data));
        long deadline=android.os.SystemClock.elapsedRealtime()+30000;
        List<String> fields=new ArrayList<>();
        while(android.os.SystemClock.elapsedRealtime()<deadline) {
            fields.clear();
            android.view.accessibility.AccessibilityNodeInfo root=getUiAutomation().getRootInActiveWindow();
            if(root!=null) {
                collectEditorFields(root,fields);
                root.recycle();
            }
            if(fields.size()==5) {
                result.putString("editor_fields", fields.toString());
                for(String field:fields) check(!field.trim().isEmpty(),"Editor contains a blank field");
                check(ReportParser.validDate(fields.get(0)),"Editor date is invalid");
                for(int i=1;i<fields.size();i++) check(Double.parseDouble(fields.get(i))>0,"Editor metric is invalid");
                result.putString("editor", "PASS");
                return;
            }
            android.os.SystemClock.sleep(250);
        }
        result.putString("editor_fields", fields.toString());
        throw new IllegalStateException("Report editor did not expose five fields within 30 seconds");
    }
    private void collectEditorFields(android.view.accessibility.AccessibilityNodeInfo node,List<String> fields) {
        if("local.pfs30a".contentEquals(node.getPackageName()==null?"":node.getPackageName())
                && "android.widget.EditText".contentEquals(node.getClassName()==null?"":node.getClassName())) {
            fields.add(node.getText()==null?"":node.getText().toString());
        }
        for(int i=0;i<node.getChildCount();i++) {
            android.view.accessibility.AccessibilityNodeInfo child=node.getChild(i);
            if(child!=null) {
                collectEditorFields(child,fields);
                child.recycle();
            }
        }
    }
    private void checkStorage() {
        SQLiteDatabase db=SQLiteDatabase.create(null);
        try {
            db.execSQL("CREATE TABLE records (report TEXT PRIMARY KEY,date TEXT,summary TEXT,csv TEXT)");
            String raw="1,2024-03-10 08:00,mmol/L,4.00,2.00,1.00,2.00,4.00,";
            db.execSQL("INSERT INTO records VALUES(?,?,?,?)",new Object[]{raw,"2024-03-10 08:00","sample",raw});
            CalibrationStore store=new CalibrationStore(db);
            long first=store.saveBatch(0,"TEST-A","","2024-03-19");
            store.saveBatch(0,"TEST-B","2024-03-25","");
            check(store.batchForDate("2024-03-20")==null,"gap");
            check(store.batchForDate("2024-03-19").id==first,"inclusive boundary");
            try { store.saveBatch(0,"OVERLAP","2024-03-18","2024-03-26"); throw new AssertionError("overlap accepted"); }
            catch(IllegalArgumentException expected) {}
            Map<String,Double> hospital=new LinkedHashMap<>();
            hospital.put("TC",3.2); hospital.put("HDL",1.2); hospital.put("LDL",1.5);
            long pair=store.savePair(first,"2024-03-10",raw,hospital);
            store.savePair(first,"2024-03-10",raw,hospital);
            check(store.pairs(first).size()==1,"duplicate");
            CalibrationStore.Result adjusted=store.adjusted(raw);
            check(adjusted.calibratedValues.get("LDL").equals("1.50"),"LDL factor");
            check(adjusted.originalValues.get("LDL").equals("2.00"),"raw retained");
            check(adjusted.calibratedValues.get("TC/HDL").equals("2.67"),"derived ratio");
            check(!adjusted.isCalibrated("TG"),"missing item stays raw");
            hospital.put("LDL",2.5);
            store.savePair(first,"2024-03-11",raw,hospital);
            check(store.adjusted(raw).calibratedValues.get("LDL").equals("2.00"),"mean factor");
            store=new CalibrationStore(db);
            check(store.pairs(first).size()==2,"schema reopen");
            try(Cursor c=db.rawQuery("SELECT csv FROM records",null)) { c.moveToFirst(); check(c.getString(0).equals(raw),"original row preserved"); }
            store.removePair(pair);
            check(store.adjusted(raw).calibratedValues.get("LDL").equals("2.50"),"remove recalculates");
        } finally { db.close(); }
    }
    private void check(boolean value,String message) { if(!value) throw new IllegalStateException(message); }
}
