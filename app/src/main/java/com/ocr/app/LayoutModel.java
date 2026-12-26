package com.ocr.app;

import android.graphics.Bitmap;

import java.io.File;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * PP-DocLayoutV4 版式检测 (ONNX)
 *
 * 输入: image (1,3,800,800) f32, im_shape (1,2), scale_factor (1,2)
 * 输出: fetch_name_0 (N,6) = [cls_id, score, xmin, ymin, xmax, ymax]
 */
public class LayoutModel {

    public static final int INPUT_SIZE = 800;

    /** 25 个版面类别, 顺序与 inference.yml 的 label_list 一致 */
    public static final String[] LABELS = {
        "abstract", "algorithm", "aside_text", "chart", "content",
        "display_formula", "doc_title", "figure_title", "footer", "footer_image",
        "footnote", "formula_number", "header", "header_image", "image",
        "inline_formula", "number", "paragraph_title", "reference", "reference_content",
        "seal", "table", "text", "vertical_text", "vision_footnote"
    };

    /** 哪些类别应该走哪个 OCR 任务提示词 */
    public static String promptForLabel(String label) {
        if (label == null) return "OCR:";
        if (label.contains("table")) return "Table Recognition:";
        if (label.contains("formula")) return "Formula Recognition:";
        if (label.contains("chart")) return "Chart Recognition:";
        if (label.contains("seal")) return "Seal Recognition:";
        return "OCR:";
    }

    /** 纯图片类区域: 没有可识别文字, 跳过 (省时间) */
    public static boolean skipLabel(String label) {
        if (label == null) return false;
        return label.equals("image") || label.equals("header_image")
            || label.equals("footer_image");
    }

    /** 裁掉裁剪图的四周白边, 减少像素 -> 减少视觉 token */
    public static Bitmap trimWhite(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w < 8 || h < 8) return bmp;
        int minX = w, minY = h, maxX = -1, maxY = -1;
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            bmp.getPixels(row, 0, w, 0, y, w, 1);
            for (int x = 0; x < w; x++) {
                int p = row[x];
                int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, bl = p & 0xFF;
                // 近白判定
                if (r > 240 && g > 240 && bl > 240) continue;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
        }
        if (maxX < minX || maxY < minY) return bmp;   // 全白
        int pad = 4;
        int nx = Math.max(0, minX - pad), ny = Math.max(0, minY - pad);
        int nx2 = Math.min(w - 1, maxX + pad), ny2 = Math.min(h - 1, maxY + pad);
        int nw = nx2 - nx + 1, nh = ny2 - ny + 1;
        if (nw >= w && nh >= h) return bmp;   // 没裁掉
        if (nw < 8 || nh < 8) return bmp;
        try { return Bitmap.createBitmap(bmp, nx, ny, nw, nh); }
        catch (Throwable e) { return bmp; }
    }

    public static class Region {
        public int clsId;
        public String label;
        public float score;
        public float xmin, ymin, xmax, ymax;
        public int order;   // 阅读顺序
    }

    /** 检测结果 */
    public static class Result {
        public List<Region> regions = new ArrayList<>();
        public float[] pageDeform;   // 可选: 页面几何矫正参数
    }

    /** 图像预处理: 缩放到 800x800, 转 CHW, 归一化(mean 0, norm none 即 /255 不做归一化? 官方 norm_type=none) */
    public static float[] preprocess(Bitmap bmp, float[] outImShape, float[] outScaleF) {
        int ow = bmp.getWidth(), oh = bmp.getHeight();
        Bitmap scaled = Bitmap.createScaledBitmap(bmp, INPUT_SIZE, INPUT_SIZE, true);

        int[] pixels = new int[INPUT_SIZE * INPUT_SIZE];
        scaled.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE);

        float[] chw = new float[3 * INPUT_SIZE * INPUT_SIZE];
        int plane = INPUT_SIZE * INPUT_SIZE;
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            // 必须除以 255 归一化到 0~1 (官方 norm_type=none 指不做 mean/std 标准化, 但仍除 255)
            chw[i]                 = ((p >> 16) & 0xFF) / 255f;   // R
            chw[plane + i]         = ((p >> 8) & 0xFF) / 255f;    // G
            chw[2 * plane + i]     = (p & 0xFF) / 255f;           // B
        }

        outImShape[0] = INPUT_SIZE;
        outImShape[1] = INPUT_SIZE;
        outScaleF[0] = (float) INPUT_SIZE / (float) oh;
        outScaleF[1] = (float) INPUT_SIZE / (float) ow;
        return chw;
    }

    /** 后处理: 过滤 + NMS + 坐标限制 */
    public static Result postprocess(float[][] boxes, int origW, int origH, float threshold) {
        Result res = new Result();
        List<Region> cands = new ArrayList<>();

        // 输出格式: [cls_id, score, x1,y1, x2,y2, x3,y3, x4,y4]  (10 列, 四边形)
        for (float[] b : boxes) {
            if (b == null || b.length < 10) continue;
            int clsId = Math.round(b[0]);
            float score = b[1];
            if (clsId < 0 || clsId >= LABELS.length) continue;
            if (score < threshold) continue;

            // 四边形 -> 外接矩形
            float x1 = b[2], y1 = b[3], x2 = b[4], y2 = b[5];
            float x3 = b[6], y3 = b[7], x4 = b[8], y4 = b[9];
            float mnx = Math.min(Math.min(x1, x2), Math.min(x3, x4));
            float mny = Math.min(Math.min(y1, y2), Math.min(y3, y4));
            float mxx = Math.max(Math.max(x1, x2), Math.max(x3, x4));
            float mxy = Math.max(Math.max(y1, y2), Math.max(y3, y4));

            Region r = new Region();
            r.clsId = clsId;
            r.label = LABELS[clsId];
            r.score = score;
            r.xmin = Math.max(0f, mnx);
            r.ymin = Math.max(0f, mny);
            r.xmax = Math.min(origW, mxx);
            r.ymax = Math.min(origH, mxy);
            if (r.xmax <= r.xmin || r.ymax <= r.ymin) continue;
            cands.add(r);
        }

        // NMS (同类或多类都做: 这里用类别无关 NMS)
        Collections.sort(cands, new Comparator<Region>() {
            public int compare(Region a, Region b) { return Float.compare(b.score, a.score); }
        });
        List<Region> kept = new ArrayList<>();
        for (Region c : cands) {
            boolean dup = false;
            for (Region k : kept) {
                if (iou(k, c) > 0.5f) { dup = true; break; }
                // 包含关系: 小框几乎完全落在大框内 -> 视为重复 (版式模型会把正文中的公式同时框出)
                float inter = overlapArea(k, c);
                float small = Math.min(area(k), area(c));
                if (small > 0 && inter / small > 0.85f) { dup = true; break; }
            }
            if (!dup) kept.add(c);
        }

        // 按阅读顺序排序: 先上后下、先左后右
        Collections.sort(kept, new Comparator<Region>() {
            public int compare(Region a, Region b) {
                float ay = (a.ymin + a.ymax) / 2f, by = (b.ymin + b.ymax) / 2f;
                float lineTol = Math.min(a.ymax - a.ymin, b.ymax - b.ymin) * 0.5f;
                if (Math.abs(ay - by) > lineTol) return Float.compare(ay, by);
                return Float.compare(a.xmin, b.xmin);
            }
        });

        for (int i = 0; i < kept.size(); i++) kept.get(i).order = i;
        res.regions = kept;
        return res;
    }

    private static float area(Region r) {
        return Math.max(0, r.xmax - r.xmin) * Math.max(0, r.ymax - r.ymin);
    }

    private static float overlapArea(Region a, Region b) {
        float w = Math.min(a.xmax, b.xmax) - Math.max(a.xmin, b.xmin);
        float h = Math.min(a.ymax, b.ymax) - Math.max(a.ymin, b.ymin);
        return (w > 0 && h > 0) ? w * h : 0f;
    }

    private static float iou(Region a, Region b) {
        float ix1 = Math.max(a.xmin, b.xmin), iy1 = Math.max(a.ymin, b.ymin);
        float ix2 = Math.min(a.xmax, b.xmax), iy2 = Math.min(a.ymax, b.ymax);
        float iw = Math.max(0, ix2 - ix1), ih = Math.max(0, iy2 - iy1);
        float inter = iw * ih;
        float aa = (a.xmax - a.xmin) * (a.ymax - a.ymin);
        float ba = (b.xmax - b.xmin) * (b.ymax - b.ymin);
        float uni = aa + ba - inter;
        return uni <= 0 ? 0 : inter / uni;
    }
}
