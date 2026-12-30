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
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local-only image index and face grouping. No image or biometric vector is uploaded. */
public final class SmartOrganizer extends SQLiteOpenHelper {
    public interface Callback { void onComplete(boolean ok, String message); }
    private static final String DB_NAME = "smart_gallery_index.db";
    private static final int DB_VERSION = 3;
    private final Context app;
    private final ImageLabeler labeler;
    private final FaceDetector faceDetector;
    private final FaceRecognitionEngine faceRecognizer;
    private final ExecutorService faceExecutor = Executors.newSingleThreadExecutor();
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
        FaceRecognitionEngine engine = null;
        try { engine = new FaceRecognitionEngine(app); } catch (Exception ignored) { }
        faceRecognizer = engine;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE photo_index(uri TEXT PRIMARY KEY, labels TEXT NOT NULL, faces INTEGER NOT NULL, color TEXT NOT NULL, gps TEXT NOT NULL, analyzed_at INTEGER NOT NULL)");
        createFaceTables(db);
    }
    private void createFaceTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS people(id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS face_embeddings(id INTEGER PRIMARY KEY AUTOINCREMENT, uri TEXT NOT NULL, face_index INTEGER NOT NULL, embedding BLOB NOT NULL, person_id INTEGER NOT NULL, UNIQUE(uri,face_index))");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_face_person ON face_embeddings(person_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_face_uri ON face_embeddings(uri)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 3) createFaceTables(db);
    }

    public void analyze(Uri uri, Callback callback) {
        Bitmap bitmap = null;
        try {
            bitmap = loadAnalysisBitmap(uri);
            if (bitmap == null) throw new IllegalStateException("No se pudo leer la fotografía");
            InputImage input = InputImage.fromBitmap(bitmap, 0);
            Bitmap source = bitmap;
            labeler.process(input)
                .addOnSuccessListener(labels -> detectAndStore(uri, source, input, labels, callback))
                .addOnFailureListener(e -> detectAndStore(uri, source, input, new ArrayList<>(), callback));
        } catch (Exception e) {
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            if (callback != null) callback.onComplete(false, e.getMessage());
        }
    }

    private Bitmap loadAnalysisBitmap(Uri uri) throws Exception {
        if (android.os.Build.VERSION.SDK_INT >= 29)
            return app.getContentResolver().loadThumbnail(uri, new Size(1024, 1024), null);
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            return BitmapFactory.decodeStream(in, null, options);
        }
    }

    private void detectAndStore(Uri uri, Bitmap bitmap, InputImage input,
                                List<ImageLabel> labels, Callback callback) {
        faceDetector.process(input)
            .addOnSuccessListener(faces -> processFaces(uri, bitmap, labels, faces, callback))
            .addOnFailureListener(e -> processFaces(uri, bitmap, labels, new ArrayList<>(), callback));
    }

    private void processFaces(Uri uri, Bitmap bitmap, List<ImageLabel> labels,
                              List<Face> faces, Callback callback) {
        faceExecutor.execute(() -> {
            try {
                String tags = join(labels);
                String color = dominantColor(bitmap);
                String gps = readGps(uri);
                if (faceRecognizer != null) {
                    for (int i = 0; i < faces.size(); i++) {
                        float[] vector = faceRecognizer.embedding(bitmap, faces.get(i).getBoundingBox());
                        if (vector != null) saveFaceEmbedding(uri.toString(), i, vector);
                    }
                }
                save(uri.toString(), tags, faces.size(), color, gps);
                if (callback != null) callback.onComplete(true, "Analizada");
            } catch (Exception e) {
                if (callback != null) callback.onComplete(false, e.getMessage());
            } finally {
                if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
            }
        });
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

    private void saveFaceEmbedding(String uri, int faceIndex, float[] vector) {
        SQLiteDatabase db = getWritableDatabase();
        long personId = findBestPerson(db, vector);
        if (personId < 0) {
            ContentValues person = new ContentValues();
            person.put("name", "");
            person.put("created_at", System.currentTimeMillis());
            personId = db.insert("people", null, person);
        }
        if (personId < 0) return;
        ByteBuffer bytes = ByteBuffer.allocate(vector.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vector) bytes.putFloat(v);
        ContentValues face = new ContentValues();
        face.put("uri", uri); face.put("face_index", faceIndex);
        face.put("embedding", bytes.array()); face.put("person_id", personId);
        db.insertWithOnConflict("face_embeddings", null, face, SQLiteDatabase.CONFLICT_REPLACE);
    }

    private long findBestPerson(SQLiteDatabase db, float[] vector) {
        long bestId = -1;
        float bestScore = 0.66f;
        try (Cursor people = db.rawQuery("SELECT id FROM people ORDER BY id", null)) {
            while (people.moveToNext()) {
                long id = people.getLong(0);
                try (Cursor samples = db.rawQuery(
                        "SELECT embedding FROM face_embeddings WHERE person_id=? ORDER BY id DESC LIMIT 8",
                        new String[]{String.valueOf(id)})) {
                    while (samples.moveToNext()) {
                        byte[] raw = samples.getBlob(0);
                        if (raw == null || raw.length != vector.length * 4) continue;
                        ByteBuffer data = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
                        float dot = 0f;
                        for (float v : vector) dot += v * data.getFloat();
                        if (dot > bestScore) { bestScore = dot; bestId = id; }
                    }
                }
            }
        }
        return bestId;
    }

    public boolean isIndexed(String uri) {
        if (memory.containsKey(uri)) return true;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT labels,faces,color,gps FROM photo_index WHERE uri=?", new String[]{uri})) {
            if (!c.moveToFirst()) return false;
            int faceCount = c.getInt(1);
            if (faceRecognizer != null && faceCount > 0) {
                try (Cursor f = getReadableDatabase().rawQuery(
                        "SELECT COUNT(*) FROM face_embeddings WHERE uri=?", new String[]{uri})) {
                    if (f.moveToFirst() && f.getInt(0) == 0) return false;
                }
            }
            memory.put(uri, new Record(c.getString(0), faceCount, c.getString(2), c.getString(3)));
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

    public static final class Person {
        public final long id;
        public final String name;
        public final int photoCount;
        public final String sampleUri;
        Person(long id, String name, int count, String sample) {
            this.id=id; this.name=name==null?"":name; this.photoCount=count; this.sampleUri=sample==null?"":sample;
        }
        public String displayName() { return name.trim().isEmpty() ? "Persona sin nombre" : name; }
    }

    public List<Person> getPeople() {
        ArrayList<Person> result = new ArrayList<>();
        String sql = "SELECT p.id,p.name,COUNT(DISTINCT f.uri),(SELECT f2.uri FROM face_embeddings f2 WHERE f2.person_id=p.id ORDER BY f2.id LIMIT 1) FROM people p LEFT JOIN face_embeddings f ON f.person_id=p.id GROUP BY p.id ORDER BY CASE WHEN p.name='' THEN 1 ELSE 0 END,p.name COLLATE NOCASE,p.id";
        try (Cursor c = getReadableDatabase().rawQuery(sql, null)) {
            while (c.moveToNext()) result.add(new Person(c.getLong(0), c.getString(1), c.getInt(2), c.getString(3)));
        }
        return result;
    }

    public void renamePerson(long id, String name) {
        ContentValues values = new ContentValues(); values.put("name", name == null ? "" : name.trim());
        getWritableDatabase().update("people", values, "id=?", new String[]{String.valueOf(id)});
    }

    public boolean matchesPerson(String uri, long personId) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM face_embeddings WHERE uri=? AND person_id=? LIMIT 1",
                new String[]{uri, String.valueOf(personId)})) { return c.moveToFirst(); }
    }

    public HashSet<String> getPersonPhotoUris(long personId) {
        HashSet<String> uris = new HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT DISTINCT uri FROM face_embeddings WHERE person_id=?",
                new String[]{String.valueOf(personId)})) {
            while (c.moveToNext()) uris.add(c.getString(0));
        }
        return uris;
    }

    public int indexedCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM photo_index", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    private String translate(String word) {
        String[][] aliases = {
            {"persona","person"},{"personas","person"},{"gente","person"},
            {"perro","dog"},{"perros","dog"},{"gato","cat"},{"gatos","cat"},
            {"auto","car"},{"carro","car"},{"coche","car"},{"vehiculo","vehicle"},
            {"pie","foot"},{"pies","foot"},{"tacon","high heel"},{"tacones","high heel"},
            {"sandalia","sandal"},{"sandalias","sandal"},{"zapato","shoe"},{"zapatos","shoe"},
            {"arbol","tree"},{"flor","flower"},{"barco","boat"},{"barcos","boat"},
            {"cama","bed"},{"habitacion","bedroom"},{"cuarto","bedroom"},
            {"centrocomercial","shopping mall"},{"centro_comercial","shopping mall"},
            {"comida","food"},{"playa","beach"},{"cielo","sky"},{"edificio","building"},
            {"bicicleta","bicycle"},{"telefono","mobile phone"},{"mesa","table"},
            {"silla","chair"},{"agua","water"},{"montana","mountain"},{"montaña","mountain"},
            {"campo","field"}
        };
        for (String[] pair : aliases) if (pair[0].equals(word)) return pair[1];
        return word;
    }

    private static final class Record {
        final String labels,color,gps; final int faces;
        Record(String l,int f,String c,String g){labels=l==null?"":l;faces=f;color=c==null?"":c;gps=g==null?"":g;}
    }

    private String readGps(Uri uri) {
        try (InputStream in = app.getContentResolver().openInputStream(uri)) {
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
            else try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                BitmapFactory.Options opts = new BitmapFactory.Options(); opts.inSampleSize = 16;
                bitmap = BitmapFactory.decodeStream(in, null, opts);
            }
            return dominantColor(bitmap);
        } catch(Exception e) { return "desconocido"; }
        finally { if(bitmap!=null&&!bitmap.isRecycled()) bitmap.recycle(); }
    }

    private String dominantColor(Bitmap bitmap) {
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
    }

    public void closeModels() {
        labeler.close();
        faceDetector.close();
        faceExecutor.shutdownNow();
        if (faceRecognizer != null) faceRecognizer.close();
    }
}
