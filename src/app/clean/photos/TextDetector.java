package app.clean.photos;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/** PaddleOCR PP-OCRv4 mobile text detector (DB, 4.7 MB): finds captions to put frames on. */
final class TextDetector {
    static final int LIMIT = 1536;
    private static TextDetector instance;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String input;

    static synchronized TextDetector get(Context c) throws Exception {
        if (instance == null) instance = new TextDetector(c.getApplicationContext());
        return instance;
    }

    private TextDetector(Context c) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())));
        try (AssetFileDescriptor fd = c.getAssets().openFd("det.onnx");
             FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
            ByteBuffer buf = in.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            session = env.createSession(buf, so);
        }
        input = session.getInputNames().iterator().next();
    }

    /** Frames for the text found in img: {frame l, t, r, b, inner l, t, r, b}, normalised. */
    synchronized List<float[]> detect(Bitmap img) throws OrtException {
        int W = img.getWidth(), H = img.getHeight();
        float s = Math.min(1f, LIMIT / (float) Math.max(W, H));
        int w = Math.max(32, Math.round(W * s / 32) * 32), h = Math.max(32, Math.round(H * s / 32) * 32);
        Bitmap small = Bitmap.createScaledBitmap(img, w, h, true);
        int n = w * h;
        int[] px = new int[n];
        small.getPixels(px, 0, w, 0, 0, w, h);
        if (small != img) small.recycle();
        // PaddleOCR feeds BGR with ImageNet mean/std in that order
        float[] in = new float[3 * n];
        for (int i = 0; i < n; i++) {
            int p = px[i];
            in[i] = ((p & 255) / 255f - 0.485f) / 0.229f;
            in[i + n] = (((p >> 8) & 255) / 255f - 0.456f) / 0.224f;
            in[i + 2 * n] = (((p >> 16) & 255) / 255f - 0.406f) / 0.225f;
        }
        float[] prob = new float[n];
        try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, h, w});
             OrtSession.Result r = session.run(Collections.singletonMap(input, t))) {
            ((OnnxTensor) r.get(0)).getFloatBuffer().get(prob);
        }
        List<float[]> out = new ArrayList<>();
        for (float[] b : TextBoxes.find(prob, w, h)) out.add(TextBoxes.frame(b, w, h));
        return out;
    }
}
