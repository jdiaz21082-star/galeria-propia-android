package com.galeria.propia;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import org.tensorflow.lite.Interpreter;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

/** On-device MobileFaceNet embedding extractor. Images never leave the device. */
final class FaceRecognitionEngine implements AutoCloseable {
    private static final int INPUT_SIZE = 112;
    private static final int EMBEDDING_SIZE = 128;
    private final Interpreter interpreter;

    FaceRecognitionEngine(Context context) throws Exception {
        byte[] model;
        try (InputStream in = context.getAssets().open("face_recognizer.tflite");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
            model = out.toByteArray();
        }
        ByteBuffer mapped = ByteBuffer.allocateDirect(model.length).order(ByteOrder.nativeOrder());
        mapped.put(model);
        mapped.rewind();
        Interpreter.Options options = new Interpreter.Options().setNumThreads(2);
        interpreter = new Interpreter(mapped, options);
        interpreter.allocateTensors();
        if (interpreter.getInputTensorCount() != 2 || interpreter.getOutputTensorCount() < 1) {
            interpreter.close();
            throw new IllegalStateException("Formato inesperado del modelo facial");
        }
    }

    synchronized float[] embedding(Bitmap source, Rect faceBounds) {
        if (source == null || faceBounds == null || source.isRecycled()) return null;
        Bitmap crop = null;
        Bitmap scaled = null;
        try {
            int side = Math.max(faceBounds.width(), faceBounds.height());
            side = Math.max(16, (int)(side * 1.28f));
            int cx = faceBounds.centerX();
            int cy = faceBounds.centerY();
            int left = Math.max(0, Math.min(source.getWidth() - 1, cx - side / 2));
            int top = Math.max(0, Math.min(source.getHeight() - 1, cy - side / 2));
            int right = Math.min(source.getWidth(), left + side);
            int bottom = Math.min(source.getHeight(), top + side);
            int width = right - left;
            int height = bottom - top;
            if (width < 16 || height < 16) return null;
            // Keep the crop square when it touches an image edge.
            int square = Math.min(width, height);
            left = Math.max(0, Math.min(source.getWidth() - square, cx - square / 2));
            top = Math.max(0, Math.min(source.getHeight() - square, cy - square / 2));
            crop = Bitmap.createBitmap(source, left, top, square, square);
            scaled = Bitmap.createScaledBitmap(crop, INPUT_SIZE, INPUT_SIZE, true);

            ByteBuffer first = imageTensor(scaled);
            ByteBuffer second = imageTensor(scaled);
            float[][] embeddings = new float[2][EMBEDDING_SIZE];
            Map<Integer, Object> outputs = new HashMap<>();
            outputs.put(0, embeddings);
            interpreter.runForMultipleInputsOutputs(new Object[]{first, second}, outputs);
            float[] result = embeddings[0].clone();
            float norm = 0f;
            for (float v : result) norm += v * v;
            norm = (float)Math.sqrt(norm);
            if (norm < 1e-8f) return null;
            for (int i = 0; i < result.length; i++) result[i] /= norm;
            return result;
        } catch (Exception e) {
            return null;
        } finally {
            if (scaled != null && scaled != crop && !scaled.isRecycled()) scaled.recycle();
            if (crop != null && !crop.isRecycled()) crop.recycle();
        }
    }

    private ByteBuffer imageTensor(Bitmap bitmap) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(3 * INPUT_SIZE * INPUT_SIZE * 4)
                .order(ByteOrder.nativeOrder());
        // Qualcomm model input is NCHW RGB float32 in [0,1].
        for (int channel = 0; channel < 3; channel++) {
            for (int y = 0; y < INPUT_SIZE; y++) {
                for (int x = 0; x < INPUT_SIZE; x++) {
                    int pixel = bitmap.getPixel(x, y);
                    int value = channel == 0 ? ((pixel >> 16) & 255)
                            : channel == 1 ? ((pixel >> 8) & 255) : (pixel & 255);
                    buffer.putFloat(value / 255.0f);
                }
            }
        }
        buffer.rewind();
        return buffer;
    }

    @Override public void close() {
        interpreter.close();
    }
}
