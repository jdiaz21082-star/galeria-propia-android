package com.galeria.propia;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Size;
import androidx.exifinterface.media.ExifInterface;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.label.ImageLabel;
import com.google.mlkit.vision.label.ImageLabeler;
import com.google.mlkit.vision.label.ImageLabeling;
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetector;
import com.google.mlkit.vision.face.FaceDetectorOptions;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Local-only image index. Photos are read from MediaStore and never uploaded. */
public final class SmartOrganizer extends SQLiteOpenHelper {
    public interface Callback { void onComplete(boolean ok, String message); }
    private static final String DB_NAME = "smart_gallery_index.db";
    private static final int DB_VERSION = 2;
    private final Context app;
    private final ImageLabeler labeler;
    private final FaceDetector faceDetector;
    private final ConcurrentHashMap<String, Record> memory = new ConcurrentHashMap<>();

    public SmartOrganizer(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
        app = context.getApplicationContext();
        labeler = ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS);
        FaceDetectorOptions options = new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .build();
        faceDetector = FaceDetection.getClient(options);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE photo_index(uri TEXT PRIMARY KEY, labels TEXT NOT NULL, faces INTEGER NOT NULL, color TEXT NOT NULL, gps TEXT NOT NULL, analyzed_at INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) { }

    public void analyze(Uri uri, Callback callback) {
        try {
            InputImage input = InputImage.fromFilePath(app, uri);
            labeler.process(input)
                .addOnSuccessListener(labels -> faceDetector.process(input)
                    .addOnSuccessListener(faces -> {
                        StringBuilder tags = new StringBuilder();
                        for (ImageLabel label : labels) {
                            if (label.getConfidence() >= 0.55f) {
                                if (tags.length() > 0) tags.append("|");
                                tags.append(label.getText().toLowerCase(Locale.ROOT));
                            }
                        }
                        String color = dominantColor(uri);
                        save(uri.toString(), tags.toString(), faces.size(), color, readGps(uri));
                        if (callback != null) callback.onComplete(true, "Analizada");
                    })
                    .addOnFailureListener(e -> {
                        save(uri.toString(), join(labels), 0, dominantColor(uri), readGps(uri));
                        if (callback != null) callback.onComplete(true, "Analizada sin detección facial");
                    }))
                .addOnFailureListener(e -> {
                    if (callback != null) callback.onComplete(false, e.getMessage());
                });
        } catch (Exception e) {
            if (callback != null) callback.onComplete(false, e.getMessage());
        }
    }

    private String join(List<ImageLabel> labels) {
        StringBuilder out = new StringBuilder();
        for (ImageLabel label : labels) if (label.getConfidence() >= 0.55f) {
            if (out.length() > 0) out.append("|");
            out.append(label.getText().toLowerCase(Locale.ROOT));
        }
        return out.toString();
    }

    private void save(String uri, String labels, int faces, String color, String gps) {
        ContentValues values = new ContentValues();
        values.put("uri", uri); values.put("labels", labels);
        values.put("faces", faces); values.put("color", color); values.put("gps", gps == null ? "" : gps);
        values.put("analyzed_at", System.currentTimeMillis());
        getWritableDatabase().insertWithOnConflict("photo_index", null, values, SQLiteDatabase.CONFLICT_REPLACE);
        memory.put(uri, new Record(labels, faces, color, gps == null ? "" : gps));
    }

    public boolean isIndexed(String uri) {
        if (memory.containsKey(uri)) return true;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT labels,faces,color,gps FROM photo_index WHERE uri=?", new String[]{uri})) {
            if (!c.moveToFirst()) return false;
            memory.put(uri, new Record(c.getString(0), c.getInt(1), c.getString(2), c.getString(3)));
            return true;
        }
    }

    public boolean matches(String uri, String field, String value) {
        Record record = memory.get(uri);
        if (record == null) {
            try (Cursor c = getReadableDatabase().rawQuery(
                    "SELECT labels,faces,color,gps FROM photo_index WHERE uri=?", new String[]{uri})) {
                if (!c.moveToFirst()) return false;
                record = new Record(c.getString(0), c.getInt(1), c.getString(2), c.getString(3));
                memory.put(uri, record);
            }
        }
        String v = translate(value.toLowerCase(Locale.ROOT));
        if ("contenido".equals(field) || "objeto".equals(field) || "ropa".equals(field))
            return record.labels.contains(v);
        if ("color".equals(field)) return record.color.contains(v);
        if ("ubicacion".equals(field) || "gps".equals(field)) return !record.gps.isEmpty() && record.gps.contains(v);
        if ("rostros".equals(field))
            return record.faces > 0 && ("si".equals(v) || "sí".equals(v) || "true".equals(v) || String.valueOf(record.faces).equals(v));
        return false;
    }

    private String translate(String word) {
        String[][] aliases = {
            {"persona","person"}, {"personas","person"}, {"gente","person"},
            {"perro","dog"}, {"perros","dog"}, {"gato","cat"}, {"gatos","cat"},
            {"auto","car"}, {"carro","car"}, {"coche","car"}, {"vehiculo","vehicle"},
            {"pie","foot"}, {"pies","foot"}, {"tacon","high heel"}, {"tacones","high heel"},
            {"sandalia","sandal"}, {"sandalias","sandal"}, {"zapato","shoe"}, {"zapatos","shoe"},
            {"arbol","tree"}, {"flor","flower"}, {"barco","boat"}, {"barcos","boat"},
            {"cama","bed"}, {"habitacion","bedroom"}, {"cuarto","bedroom"}, {"centrocomercial","shopping mall"}, {"centro_comercial","shopping mall"},
            {"comida","food"}, {"playa","beach"}, {"cielo","sky"}, {"edificio","building"},
            {"bicicleta","bicycle"}, {"telefono","mobile phone"}, {"mesa","table"},
            {"silla","chair"}, {"agua","water"}, {"montana","mountain"}, {"montaña","mountain"}, {"campo","field"}, {"playa","beach"}, {"centro comercial","shopping mall"}, {"persona","person"}
        };
        for (String[] pair : aliases) if (pair[0].equals(word)) return pair[1];
        return word;
    }

    private static final class Record {
        final String labels,color,gps; final int faces;
        Record(String l,int f,String c,String g){labels=l==null?"":l;faces=f;color=c==null?"":c;gps=g==null?"":g;}
    }

    public int indexedCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM photo_index", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private String readGps(Uri uri) {
        try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) return "";
            ExifInterface exif = new ExifInterface(in);
            float[] coords = new float[2];
            return exif.getLatLong(coords) ? String.format(Locale.ROOT, "%.5f,%.5f", coords[0], coords[1]) : "";
        } catch (Exception e) { return ""; }
    }

    private String dominantColor(Uri uri) {
        Bitmap bitmap = null;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29)
                bitmap = app.getContentResolver().loadThumbnail(uri, new Size(48, 48), null);
            else try (java.io.InputStream in = app.getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options opts = new BitmapFactory.Options(); opts.inSampleSize = 16;
                bitmap = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bitmap == null) return "desconocido";
            long red=0, green=0, blue=0, count=0;
            int step=Math.max(1, Math.min(bitmap.getWidth(), bitmap.getHeight())/24);
            for(int y=0;y<bitmap.getHeight();y+=step) for(int x=0;x<bitmap.getWidth();x+=step) {
                int p=bitmap.getPixel(x,y); red+=(p>>16)&255; green+=(p>>8)&255; blue+=p&255; count++;
            }
            if(count==0)return "desconocido";
            int r=(int)(red/count),g=(int)(green/count),b=(int)(blue/count);
            if(Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b))<24) {
                int avg=(r+g+b)/3; return avg<55?"negro":avg>205?"blanco":"gris";
            }
            if(r>g*1.22 && r>b*1.22)return "rojo";
            if(g>r*1.18 && g>b*1.12)return "verde";
            if(b>r*1.18 && b>g*1.10)return "azul";
            if(r>150 && g>105 && b<100)return "amarillo";
            if(r>150 && b>130)return "rosado";
            if(r>g*1.12 && g>b*1.12)return "naranja";
            return "multicolor";
        } catch(Exception e) { return "desconocido"; }
        finally { if(bitmap!=null) bitmap.recycle(); }
    }

    public void closeModels() { labeler.close(); faceDetector.close(); }
}
