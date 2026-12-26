package com.ocr.app;

import android.graphics.Bitmap;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

import java.io.File;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

/** 用 ONNX Runtime 跑 PP-DocLayoutV4 */
public class LayoutRunner {

    /** 诊断日志回调 (接到监视窗) */
    public static java.util.function.Consumer<String> diagSink = null;
    private static void diag(String s) {
        if (diagSink != null) diagSink.accept("[layout] " + s);
    }

    private OrtEnvironment env;
    private OrtSession session;
    private String inputImageName, inputImShapeName, inputScaleName, outputName;

    public void load(File onnxFile) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions opts = new OrtSession.SessionOptions();
        opts.setIntraOpNumThreads(4);
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        session = env.createSession(onnxFile.getAbsolutePath(), opts);
        // 从 session 里拿输入名
        Map<String, ai.onnxruntime.NodeInfo> ins = session.getInputInfo();
        for (String k : ins.keySet()) {
            if (k.equals("image")) inputImageName = k;
            else if (k.equals("im_shape")) inputImShapeName = k;
            else if (k.equals("scale_factor")) inputScaleName = k;
        }
        if (inputImageName == null || inputImShapeName == null || inputScaleName == null) {
            // 兜底: 用前三个
            String[] keys = ins.keySet().toArray(new String[0]);
            inputImageName = keys[0];
            inputImShapeName = keys[1];
            inputScaleName = keys[2];
        }
        outputName = "fetch_name_0";
        for (String k : session.getOutputNames()) {
            if (k.contains("fetch_name_0")) outputName = k;
        }
    }

    public boolean isLoaded() { return session != null; }

    public LayoutModel.Result detect(Bitmap bmp, float threshold) throws Exception {
        float[] imShape = new float[2];
        float[] scaleF = new float[2];
        float[] img = LayoutModel.preprocess(bmp, imShape, scaleF);

        OnnxTensor tImage = OnnxTensor.createTensor(env, FloatBuffer.wrap(img),
                new long[]{1, 3, LayoutModel.INPUT_SIZE, LayoutModel.INPUT_SIZE});
        OnnxTensor tShape = OnnxTensor.createTensor(env, FloatBuffer.wrap(imShape), new long[]{1, 2});
        OnnxTensor tScale = OnnxTensor.createTensor(env, FloatBuffer.wrap(scaleF), new long[]{1, 2});

        Map<String, OnnxTensor> inputs = new HashMap<>();
        inputs.put(inputImageName, tImage);
        inputs.put(inputImShapeName, tShape);
        inputs.put(inputScaleName, tScale);

        OrtSession.Result out = session.run(inputs);
        try {
            OnnxTensor boxT = (OnnxTensor) out.get(outputName).orElseThrow();
            long[] shape = boxT.getInfo().getShape();
            int n = (int) shape[0];
            int cols = (int) shape[1];
            float[][] boxes = new float[n][cols];
            FloatBuffer fb = boxT.getFloatBuffer();
            float maxScore = -1f, minScore = 9f;
            int validCls = 0;
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < cols; j++) boxes[i][j] = fb.get(i * cols + j);
                float sc = cols > 1 ? boxes[i][1] : 0f;
                if (sc > maxScore) maxScore = sc;
                if (sc < minScore) minScore = sc;
                if (cols > 0 && boxes[i][0] >= 0) validCls++;
            }
            diag("输出 shape=[" + n + "," + cols + "] score " + String.format("%.3f", minScore)
                 + "~" + String.format("%.3f", maxScore) + " 有效cls=" + validCls);
            if (n > 0) {
                StringBuilder sb = new StringBuilder("前3行: ");
                for (int i = 0; i < Math.min(3, n); i++) {
                    sb.append("[");
                    for (int j = 0; j < Math.min(cols, 6); j++)
                        sb.append(String.format("%.1f", boxes[i][j])).append(j < Math.min(cols,6)-1 ? "," : "");
                    sb.append("] ");
                }
                diag(sb.toString());
            }
            return LayoutModel.postprocess(boxes, bmp.getWidth(), bmp.getHeight(), threshold);
        } finally {
            out.close();
            tImage.close(); tShape.close(); tScale.close();
        }
    }

    public void close() {
        try { if (session != null) session.close(); } catch (Exception ignored) {}
        session = null;
    }
}
