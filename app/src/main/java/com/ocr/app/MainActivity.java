package com.ocr.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int PICK_DIR = 2001;
    private static final int PICK_IMAGE = 1001;
    private static int PICK_KIND = 0;

    // 6 种任务模式: 提示词 -> 显示名
    private static final String AUTO = "AUTO";
    private static final String[][] TASKS = {
        {"AUTO",             "自动识别"},
        {"OCR:",              "文字 OCR"},
        {"Table Recognition:","表格还原"},
        {"Formula Recognition:","公式 LaTeX"},
        {"Chart Recognition:","图表解读"},
        {"Seal Recognition:", "印章识别"},
    };

    private TextView tvStatus, tvResult, tvModel, tvMode, tvServerMem, tvMonitor;
    private ScrollView monitorScroll;
    private Button btnPickDir, btnStart, btnStop, btnPick, btnRecognize, btnPickLayout, btnLayoutView;
    private String layoutHtml = null;
    private final List<Button> modeButtons = new ArrayList<>();
    private String currentTask = "OCR:";

    private File mainModel, mmprojModel;
    private Process serverProc;
    private Bitmap pendingBitmap;
    private LayoutRunner layoutRunner;
    private File layoutModelFile;
    private boolean useLayout = false;
    private volatile boolean cancelled = false;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("ocr", MODE_PRIVATE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 50, 40, 40);

        // ---------- 模型 ----------
        root.addView(label("模型文件"));
        tvModel = new TextView(this);
        tvModel.setTextSize(13f);
        tvModel.setText("未选择");
        root.addView(tvModel);

        btnPickDir = new Button(this);
        btnPickDir.setText("主模型（PaddleOCR-VL gguf）");
        btnPickDir.setOnClickListener(v -> showModelDialog(0));
        root.addView(btnPickDir);

        Button btnPickMmproj = new Button(this);
        btnPickMmproj.setText("视觉投影（mmproj）");
        btnPickMmproj.setOnClickListener(v -> showModelDialog(1));
        root.addView(btnPickMmproj);

        btnPickLayout = new Button(this);
        btnPickLayout.setText("版式模型（PP-DocLayoutV4, 可选）");
        btnPickLayout.setOnClickListener(v -> showModelDialog(2));
        root.addView(btnPickLayout);

        // ---------- 服务 ----------
        root.addView(label("服务"));
        btnStart = new Button(this);
        btnStart.setText("启动 OCR 服务");
        btnStart.setOnClickListener(v -> startServer());
        root.addView(btnStart);

        btnStop = new Button(this);
        btnStop.setText("停止服务 / 释放内存");
        btnStop.setOnClickListener(v -> stopServer());
        root.addView(btnStop);

        // ---------- 任务模式 ----------
        root.addView(label("识别模式"));
        LinearLayout[] modeRows = {
            new LinearLayout(this), new LinearLayout(this), new LinearLayout(this)
        };
        for (LinearLayout r : modeRows) {
            r.setOrientation(LinearLayout.HORIZONTAL);
        }
        for (int i = 0; i < TASKS.length; i++) {
            final String prompt = TASKS[i][0];
            Button mb = new Button(this);
            mb.setText(TASKS[i][1]);
            mb.setTextSize(11f);
            mb.setOnClickListener(v -> selectTask(prompt));
            modeButtons.add(mb);
            modeRows[i / 3].addView(mb, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        for (LinearLayout r : modeRows) root.addView(r);

        tvMode = new TextView(this);
        tvMode.setTextSize(13f);
        tvMode.setText("当前模式：文字 OCR");
        root.addView(tvMode);


        // ---------- 图片 ----------
        root.addView(label("识别"));
        btnPick = new Button(this);
        btnPick.setText("选择图片");
        btnPick.setOnClickListener(v -> pickImage());
        root.addView(btnPick);

        btnRecognize = new Button(this);
        btnRecognize.setText("开始识别");
        btnRecognize.setOnClickListener(v -> recognize());
        root.addView(btnRecognize);

        btnLayoutView = new Button(this);
        btnLayoutView.setText("查看原版式（HTML）");
        btnLayoutView.setOnClickListener(v -> showLayoutHtml());
        root.addView(btnLayoutView);

        // ---------- 状态与结果 ----------
        tvStatus = new TextView(this);
        tvStatus.setTextSize(13f);
        tvStatus.setText("状态：未启动");
        root.addView(tvStatus);

        tvServerMem = new TextView(this);
        tvServerMem.setTextSize(12f);
        tvServerMem.setText("");
        root.addView(tvServerMem);

        ScrollView sv = new ScrollView(this);
        tvResult = new TextView(this);
        tvResult.setTextSize(14f);
        tvResult.setTextIsSelectable(true);
        tvResult.setPadding(0, 16, 0, 0);
        sv.addView(tvResult);
        root.addView(sv, new LinearLayout.LayoutParams(-1, dpToPx(260)));

        // ---------- 底部监视窗口 ----------
        TextView monLabel = new TextView(this);
        monLabel.setText("监视（请求/响应）");
        monLabel.setTextSize(12f);
        monLabel.setPadding(0, 10, 0, 4);
        root.addView(monLabel);

        monitorScroll = new ScrollView(this);
        tvMonitor = new TextView(this);
        tvMonitor.setTextSize(11f);
        tvMonitor.setTextIsSelectable(true);
        tvMonitor.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvMonitor.setBackgroundColor(0xFF0b0e12);
        tvMonitor.setPadding(10, 8, 10, 8);
        tvMonitor.setText("");
        monitorScroll.addView(tvMonitor);
        root.addView(monitorScroll, new LinearLayout.LayoutParams(-1, dpToPx(220)));

        // 整页可滚动 (控件太多, 屏幕放不下)
        ScrollView pageScroll = new ScrollView(this);
        pageScroll.addView(root);
        setContentView(pageScroll);

        // 恢复上次选的模型
        String mp = prefs.getString("main", null);
        String mm = prefs.getString("mmproj", null);
        if (mp != null) mainModel = new File(mp);
        if (mm != null) mmprojModel = new File(mm);
        // 版式模型: 只认上次选过的, 没有就弹下载窗
        String lp = prefs.getString("layout", null);
        if (lp != null && new File(lp).exists()) {
            layoutModelFile = new File(lp);
            loadLayoutModel();
        }
        updateModelLabel();
    }

        private TextView label(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(14f);
        t.setPadding(0, 20, 0, 4);
        return t;
    }

    private void updateModelLabel() {
        StringBuilder sb = new StringBuilder();
        sb.append("主模型: ").append(mainModel != null ? mainModel.getName() : "未选择").append("\n");
        sb.append("mmproj: ").append(mmprojModel != null ? mmprojModel.getName() : "未选择");
        tvModel.setText(sb.toString());
    }

    private void selectTask(String prompt) {
        currentTask = prompt;
        for (int i = 0; i < TASKS.length; i++) {
            modeButtons.get(i).setSelected(TASKS[i][0].equals(prompt));
        }
        String name = prompt;
        for (String[] t : TASKS) if (t[0].equals(prompt)) name = t[1];
        tvMode.setText("当前模式：" + name);
    }

    /** 弹窗: 自动下载 / 我已有文件 */
    private void showModelDialog(final int kind) {
        String title, url, desc;
        if (kind == 0) {
            title = "主模型 (PaddleOCR-VL)";
            url = "https://hf-mirror.com/PaddlePaddle/PaddleOCR-VL-1.8-GGUF/resolve/main/PaddleOCR-VL-1.8-GGUF.gguf";
            desc = "PaddleOCR-VL 识别模型, 约 890MB。";
        } else if (kind == 1) {
            title = "视觉投影 (mmproj)";
            url = "https://hf-mirror.com/PaddlePaddle/PaddleOCR-VL-1.8-GGUF/resolve/main/PaddleOCR-VL-1.8-GGUF-mmproj.gguf";
            desc = "mmproj 视觉投影, 约 840MB。";
        } else {
            title = "版式模型 (PP-DocLayoutV4, 可选)";
            url = "https://hf-mirror.com/PaddlePaddle/PP-DocLayoutV4_onnx/resolve/main/inference.onnx";
            desc = "版式检测模型, 约 130MB。不装也能用, 只是退回整页 OCR。";
        }

        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle(title);
        b.setMessage(desc + "\n\n下载地址:\n" + url
            + "\n\n点【自动下载】会下载到应用私有目录；\n点【我已有文件】自己选择文件。");
        b.setPositiveButton("自动下载", (d, w) -> downloadModel(kind, url));
        b.setNeutralButton("我已有文件", (d, w) -> pickModelFile(kind));
        b.setNegativeButton("取消", null);
        b.show();
    }

    /** 统一的文件选择器 */
    private void pickModelFile(int kind) {
        PICK_KIND = kind;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, 2000 + kind);
    }

    /** 统一下载: 下载到私有目录 */
    private void downloadModel(final int kind, final String url) {
        final String fname = kind == 0 ? "main.gguf" : (kind == 1 ? "mmproj.gguf" : "layout.onnx");
        setStatus("开始下载…");
        new Thread(() -> {
            java.net.HttpURLConnection c = null;
            java.io.InputStream in = null;
            java.io.FileOutputStream out = null;
            try {
                File dest = new File(getFilesDir(), fname);
                java.net.URL u = new java.net.URL(url);
                c = (java.net.HttpURLConnection) u.openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(120000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Mozilla/5.0");
                int code = c.getResponseCode();
                if (code >= 400) throw new Exception("HTTP " + code);
                long total = c.getContentLengthLong();
                in = c.getInputStream();
                out = new java.io.FileOutputStream(dest);
                byte[] buf = new byte[65536];
                long got = 0;
                int n, lastPct = -1;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (total > 0) {
                        int pct = (int) (got * 100 / total);
                        if (pct != lastPct && pct % 5 == 0) {
                            lastPct = pct;
                            final int fp = pct;
                            final long fg = got, ft = total;
                            ui.post(() -> setStatus("下载中 " + fp + "% ("
                                    + (fg / 1048576) + "MB / " + (ft / 1048576) + "MB)"));
                        }
                    }
                }
                out.flush(); out.close(); out = null;
                in.close(); in = null;

                if (dest.length() < 1000000) throw new Exception("下载不完整: " + dest.length() + " bytes");

                if (kind == 0) {
                    mainModel = dest;
                    prefs.edit().putString("main", dest.getAbsolutePath()).apply();
                } else if (kind == 1) {
                    mmprojModel = dest;
                    prefs.edit().putString("mmproj", dest.getAbsolutePath()).apply();
                } else {
                    layoutModelFile = dest;
                    prefs.edit().putString("layout", dest.getAbsolutePath()).apply();
                    ui.post(() -> { setStatus("下载完成，正在加载…"); loadLayoutModel(); });
                }
                ui.post(() -> { updateModelLabel(); setStatus("下载完成: " + fname); });
            } catch (Throwable e) {
                ui.post(() -> setStatus("下载失败: " + e));
            } finally {
                try { if (out != null) out.close(); } catch (Throwable ignored) {}
                try { if (in != null) in.close(); } catch (Throwable ignored) {}
                if (c != null) c.disconnect();
            }
        }).start();
    }

    /** 加载版式模型（ONNX） */
        /** 把 layout 模块的诊断接到监视窗 */
    private void wireLayoutDiag() {
        LayoutRunner.diagSink = line -> mon(line);
    }

private void loadLayoutModel() {
        if (layoutModelFile == null || !layoutModelFile.exists()) {
            setStatus("版式模型文件不存在");
            useLayout = false;
            return;
        }
        if (!canReadFile(layoutModelFile)) {
            setStatus("版式模型无法读取(权限)。请点【版式模型】重新选择或自动下载");
            useLayout = false;
            return;
        }
        setStatus("正在加载版式模型…");
        new Thread(() -> {
            try {
                wireLayoutDiag();
                if (layoutRunner == null) layoutRunner = new LayoutRunner();
                layoutRunner.load(layoutModelFile);
                useLayout = true;
                ui.post(() -> setStatus("版式模型已加载: " + layoutModelFile.getName()));
            } catch (Throwable e) {
                useLayout = false;
                final String em = String.valueOf(e);
                ui.post(() -> setStatus("版式模型加载失败: " + em));
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;

        // 模型文件选择 (2000=主模型, 2001=mmproj, 2002=版式模型)
        // 注意: Android 11+ 分区存储禁止按路径读 /storage/emulated/0 的非媒体文件(EACCES),
        //       所以这里通过 ContentResolver 复制到应用私有目录
        if (req >= 2000 && req <= 2002) {
            final int kind = req - 2000;
            final Uri uri = data.getData();
            final String fname = kind == 0 ? "main.gguf" : (kind == 1 ? "mmproj.gguf" : "layout.onnx");
            setStatus("正在导入模型文件（复制到私有目录，请稍候）…");
            new Thread(() -> {
                try {
                    File dest = importAndValidate(uri, kind, fname);
                    if (kind == 0) {
                        mainModel = dest;
                        prefs.edit().putString("main", dest.getAbsolutePath()).apply();
                    } else if (kind == 1) {
                        mmprojModel = dest;
                        prefs.edit().putString("mmproj", dest.getAbsolutePath()).apply();
                    } else {
                        layoutModelFile = dest;
                        prefs.edit().putString("layout", dest.getAbsolutePath()).apply();
                        ui.post(() -> loadLayoutModel());
                    }
                    final long sz = dest.length() / 1048576;
                    ui.post(() -> { updateModelLabel(); setStatus("已导入: " + fname + " (" + sz + "MB)"); });
                } catch (Throwable e) {
                    ui.post(() -> setStatus("导入失败: " + e));
                }
            }).start();
            return;
        }

        if (req == PICK_IMAGE) {
            setStatus("已选图片，正在读取…");
            final Uri imgUri = data.getData();
            new Thread(() -> {
                try {
                    // 采样解码, 避免大图 OOM
                    Bitmap bm = decodeSampled(imgUri, 3000);
                    if (pendingBitmap != null && pendingBitmap != bm) {
                        try { pendingBitmap.recycle(); } catch (Throwable ignored) {}
                    }
                    pendingBitmap = bm;
                    setStatus("图片已读入 " + bm.getWidth() + "x" + bm.getHeight()
                        + "（识别时会按模式自动调整尺寸）");
                } catch (Throwable e) {
                    setStatus("读图失败：" + e);
                }
            }).start();
        }
    }

    /** 尝试把 content uri 转成真实文件路径 */
    /** 把 picker 选中的文件复制到应用私有目录 (绕开分区存储的 EACCES) */
    private File importToPrivate(Uri uri, String name) throws Exception {
        File dest = new File(getFilesDir(), name);
        InputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) throw new Exception("无法打开选中的文件");
            out = new java.io.FileOutputStream(dest);
            byte[] buf = new byte[262144];
            int n; long got = 0; long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                if (got - lastReport > 52428800L) {   // 每 50MB 报一次
                    lastReport = got;
                    final long fg = got;
                    ui.post(() -> setStatus("复制中 " + (fg / 1048576) + "MB…"));
                }
            }
            out.flush();
            out.close(); out = null;
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
        if (dest.length() == 0) throw new Exception("复制得到空文件");
        return dest;
    }

    /** 能否真正读取文件 (分区存储下 canRead() 并不可靠, 必须实际打开) */
    /** 导入并校验: 先复制成临时文件, 校验通过才落地; 失败则删除且不破坏原文件 */
    private File importAndValidate(Uri uri, int kind, String fname) throws Exception {
        // 原文件名 (用于识别 mmproj)
        String origName = null;
        android.database.Cursor cur = null;
        try {
            cur = getContentResolver().query(uri, null, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                int ci = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (ci >= 0) origName = cur.getString(ci);
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (cur != null) cur.close(); } catch (Throwable ignored) {}
        }
        if (origName == null) {
            String p = resolvePath(uri);
            if (p != null) origName = new File(p).getName();
        }

        // 空间检查
        long free = freeSpaceMB();
        if (free >= 0 && free < 200) {
            throw new Exception("存储空间不足 (剩余 " + free + "MB, 至少需要 200MB)");
        }

        File tmp = new File(getFilesDir(), fname + ".part");
        InputStream in = null;
        java.io.FileOutputStream out = null;
        try {
            in = getContentResolver().openInputStream(uri);
            if (in == null) throw new Exception("无法打开选中的文件");
            out = new java.io.FileOutputStream(tmp);
            byte[] buf = new byte[262144];
            int n; long got = 0; long lastReport = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                if (got - lastReport > 52428800L) {
                    lastReport = got;
                    final long fg = got;
                    ui.post(() -> setStatus("复制中 " + (fg / 1048576) + "MB…"));
                }
            }
            out.flush();
            out.close(); out = null;
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }

        // 校验
        String err = validateModelFile(tmp, kind, origName);
        if (err != null && !"WARN".equals(err)) {
            tmp.delete();
            throw new Exception(err);
        }
        if ("WARN".equals(err)) {
            ui.post(() -> setStatus("提醒: 这个文件名里没有 mmproj, 但已按 mmproj 使用"));
        }

        File dest = new File(getFilesDir(), fname);
        if (dest.exists()) dest.delete();
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new Exception("无法保存文件");
        }
        return dest;
    }

    private boolean canReadFile(File f) {
        if (f == null || !f.exists()) return false;
        InputStream is = null;
        try { is = new java.io.FileInputStream(f); return is.read() >= 0; }
        catch (Throwable e) { return false; }
        finally { try { if (is != null) is.close(); } catch (Throwable ignored) {} }
    }

    /** 校验模型文件: 返回 null 表示通过, 否则返回错误信息 */
    private String validateModelFile(File f, int kind, String origName) {
        if (f == null || !f.exists()) return "文件不存在";
        long len = f.length();
        long min = (kind == 0 || kind == 1) ? 50L * 1024 * 1024 : 1L * 1024 * 1024;
        if (len < min) {
            return "文件太小 (" + (len / 1048576) + "MB)，不像是模型文件";
        }
        byte[] head = new byte[4];
        java.io.FileInputStream fis = null;
        try {
            fis = new java.io.FileInputStream(f);
            int got = fis.read(head);
            if (got < 1) return "文件是空的";
        } catch (Throwable e) {
            return "无法读取文件: " + e;
        } finally {
            try { if (fis != null) fis.close(); } catch (Throwable ignored) {}
        }

        if (kind == 0 || kind == 1) {
            String magic = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!magic.startsWith("GGUF")) {
                return "不是 GGUF 模型文件（文件头是 '" + magic.trim() + "'）";
            }
            String n = (origName == null ? "" : origName).toLowerCase();
            boolean isMmproj = n.contains("mmproj");
            if (kind == 0 && isMmproj) {
                return "这是 mmproj 视觉投影文件，不能当主模型。请选择主模型 gguf";
            }
            if (kind == 1 && !isMmproj) {
                // 只是提醒, 不阻止
                return "WARN";
            }
        } else {
            // ONNX: protobuf 通常以 0x08 开头 (field 1 varint = ir_version)
            if ((head[0] & 0xFF) != 0x08) {
                return "不是 ONNX 模型文件（文件头 " + (head[0] & 0xFF) + "）";
            }
        }
        return null;
    }

    /** 检查私有目录剩余空间是否够 (MB) */
    private long freeSpaceMB() {
        try {
            android.os.StatFs st = new android.os.StatFs(getFilesDir().getAbsolutePath());
            return st.getAvailableBytes() / 1048576L;
        } catch (Throwable e) { return -1; }
    }

    private String resolvePath(Uri uri) {
        if ("file".equals(uri.getScheme())) return uri.getPath();
        String p = uri.getPath();
        if (p != null && p.contains("/storage/")) {
            int idx = p.indexOf("/storage/");
            return p.substring(idx);
        }
        // 尝试 document id
        String docId = uri.getLastPathSegment();
        if (docId != null) {
            if (docId.contains(":")) {
                String rel = docId.substring(docId.indexOf(":") + 1);
                return "/storage/emulated/0/" + rel;
            }
            return "/storage/emulated/0/" + docId;
        }
        return null;
    }

        /** 往底部监视窗追加一行 (自动滚动到底) */
        private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

private void mon(String line) {
        final String txt = line;
        ui.post(() -> {
            String cur = tvMonitor.getText() == null ? "" : tvMonitor.getText().toString();
            StringBuilder sb = new StringBuilder(cur);
            if (cur.length() > 4000) sb = new StringBuilder(cur.substring(cur.length() - 3000));
            if (sb.length() > 0) sb.append("\n");
            sb.append(txt);
            tvMonitor.setText(sb.toString());
            if (monitorScroll != null) {
                monitorScroll.post(() -> monitorScroll.fullScroll(ScrollView.FOCUS_DOWN));
            }
        });
    }

    private void monClear() {
        ui.post(() -> tvMonitor.setText(""));
    }

private void setStatus(String s) {
        ui.post(() -> tvStatus.setText("状态：" + s));
    }

    private void setResult(String s) {
        ui.post(() -> tvResult.setText(s));
    }

    /** 准备可执行文件
     *  Android 10+ SELinux 禁止从 /data/data/ 执行二进制(filesDir 属于 app_data_file),
     *  但 nativeLibraryDir (系统从 APK 解包的 lib 目录) 是允许执行的,
     *  所以直接返回那里的 libllama-server-bin.so 路径。
     */
    private File prepareServerBinary() throws Exception {
        ApplicationInfo ai = getApplicationInfo();
        File f = new File(ai.nativeLibraryDir, "libllama-server-bin.so");
        if (!f.exists()) {
            throw new Exception("找不到 " + f.getAbsolutePath() + "，请重装 APK");
        }
        // 确保有执行权限(owner/group/other 都可执行)
        f.setExecutable(true, false);
        return f;
    }

    /** 找到 llama-server 子进程 PID (同 uid 下遍历 /proc) */
    private int findServerPid() {
        try {
            File proc = new File("/proc");
            String[] nums = proc.list();
            if (nums == null) return -1;
            for (String n : nums) {
                if (!Character.isDigit(n.charAt(0))) continue;
                File cmd = new File("/proc/" + n + "/cmdline");
                if (!cmd.canRead()) continue;
                java.io.FileInputStream fis = null;
                try {
                    fis = new java.io.FileInputStream(cmd);
                    byte[] buf = new byte[512];
                    int len = fis.read(buf);
                    if (len <= 0) continue;
                    String cmdStr = new String(buf, 0, len).replace('\0', ' ');
                    if (cmdStr.contains("llama-server")) return Integer.parseInt(n);
                } catch (Throwable ignored) {
                } finally {
                    try { if (fis != null) fis.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    /** 读进程 RSS (MB) */
    private long readRssMB(int pid) {
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.FileReader("/proc/" + pid + "/statm"));
            String line = br.readLine();
            br.close();
            String[] parts = line.split(" ");
            long pages = Long.parseLong(parts[1]);
            return pages * 4096L / 1048576L;
        } catch (Throwable e) { return -1; }
    }

    /** 监控服务进程内存 (证明模型真的加载进内存了) */
    private void startMemMonitor() {
        new Thread(() -> {
            while (serverProc != null) {
                int pid = findServerPid();
                if (pid > 0) {
                    long mb = readRssMB(pid);
                    final String txt = "服务进程 PID " + pid + " · 内存 " + mb + " MB";
                    ui.post(() -> tvServerMem.setText(txt));
                } else {
                    ui.post(() -> tvServerMem.setText("服务进程未找到"));
                }
                try { Thread.sleep(3000); } catch (Throwable e) { break; }
            }
            ui.post(() -> tvServerMem.setText(""));
        }).start();
    }

    private void startServer() {
        if (serverProc != null) { setStatus("服务已在运行"); return; }
        // 清理可能残留的旧进程 (否则端口 8118 被占, 新进程会 code 1 退出)
        int resid = findServerPid();
        if (resid > 0) {
            mon("发现残留服务进程 PID " + resid + "，正在清理");
            try { android.os.Process.sendSignal(resid, 9); } catch (Throwable ignored) {}
            for (int i = 0; i < 30; i++) {
                if (findServerPid() <= 0) break;
                try { Thread.sleep(100); } catch (Throwable ignored) {}
            }
        }
        if (mainModel == null || mmprojModel == null) {
            setStatus("请先选择主模型和 mmproj 文件");
            return;
        }
        if (!mainModel.exists() || !mmprojModel.exists()) {
            setStatus("模型文件不存在，请重新选择");
            return;
        }
        if (!canReadFile(mainModel) || !canReadFile(mmprojModel)) {
            setStatus("模型文件无法读取(权限)。请重新点【主模型】/【视觉投影】选择");
            return;
        }
        setStatus("正在启动 OCR 服务…");
        new Thread(() -> {
            try {
                File bin = prepareServerBinary();
                ProcessBuilder pb = new ProcessBuilder(
                    bin.getAbsolutePath(),
                    "--model", mainModel.getAbsolutePath(),
                    "--mmproj", mmprojModel.getAbsolutePath(),
                    "--alias", "paddleocr",
                    "--host", "127.0.0.1",
                    "--port", "8118",
                    "--n-gpu-layers", "0",
                    "--threads", "4",
                    "--cpu-mask", "0xf0",
                    "--flash-attn", "on",
                    "--ctx-size", "4096",
                    "--no-warmup"
                );
                pb.environment().put("LD_LIBRARY_PATH", getApplicationInfo().nativeLibraryDir);
                pb.redirectErrorStream(true);
                serverProc = pb.start();
                final Process proc = serverProc;
                new Thread(() -> {
                    try (java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(proc.getInputStream()))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            if (line.contains("listening on")) {
                                setStatus("服务就绪，可以识别了");
                            } else if (line.contains("error") || line.contains("failed")
                                    || line.contains("failed to") || line.contains("abort")) {
                                final String l = line.length() > 120 ? line.substring(0, 120) : line;
                                setStatus("服务输出: " + l);
                            }
                        }
                    } catch (Throwable ignored) {}
                    // 进程退出
                    try {
                        int code = proc.waitFor();
                        serverProc = null;
                        setStatus("服务已退出 (code " + code + ")");
                    } catch (Throwable ignored) {}
                }).start();
                setStatus("服务已启动，加载模型约需 1 分钟…");
                startMemMonitor();
            } catch (Throwable e) {
                setStatus("启动失败：" + e);
            }
        }).start();
    }

    private void stopServer() {
        cancelled = true;   // 停止正在进行的识别
        final Process p0 = serverProc;
        serverProc = null;
        if (p0 != null) {
            setStatus("正在停止服务…");
            new Thread(() -> {
                try { p0.destroy(); } catch (Throwable ignored) {}
                // 等待最多 5 秒让进程退出
                boolean gone = false;
                for (int i = 0; i < 50; i++) {
                    try { p0.exitValue(); gone = true; break; } catch (Throwable e) { /* 还在跑 */ }
                    try { Thread.sleep(100); } catch (Throwable ignored) {}
                }
                if (!gone) {
                    try { p0.destroyForcibly(); } catch (Throwable ignored) {}
                    try { Thread.sleep(500); } catch (Throwable ignored) {}
                }
                // 兜底: 按 ps 找残留的 llama-server 杀掉
                killResidualServer();
                ui.post(() -> setStatus("服务已停止，可以重新启动"));
            }).start();
        } else {
            killResidualServer();
            setStatus("服务本来就没在运行");
        }
    }

    /** 兜底: 杀掉可能残留的 llama-server 进程 (防止端口被占) */
    private void killResidualServer() {
        try {
            int pid = findServerPid();
            if (pid > 0) {
                android.os.Process.sendSignal(pid, 9);
            }
        } catch (Throwable ignored) {}
    }

    private void pickImage() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*");
        startActivityForResult(i, PICK_IMAGE);
    }

    private void recognize() {
        if (pendingBitmap == null) { setStatus("请先选择图片"); return; }
        if (serverProc == null) { setStatus("OCR 服务未启动，请先点【启动 OCR 服务】"); return; }
        cancelled = false;
        final String task = currentTask;
        monClear();
        mon("=== 开始识别 模式=" + task + " ===");
        setStatus("识别中…");
        new Thread(() -> {
            try {
                if (AUTO.equals(task)) {
                    doAuto();
                } else {
                    String content = callOcr(task);
                    setResult(content);
                    setStatus("识别完成");
                }
            } catch (Throwable e) {
                setStatus("识别失败：" + e);
            }
        }).start();
    }

    /** 自动模式: 先 OCR, 再根据内容判断是否需要专用模式 */
    /** 两阶段: 版式检测 → 裁剪 → 逐区域识别（官方流程） */
    private void doLayoutPipeline() {
        setStatus("版式检测中…");
        mon("→ 版式检测输入 " + pendingBitmap.getWidth() + "x" + pendingBitmap.getHeight());
        LayoutModel.Result res;
        try {
            res = layoutRunner.detect(pendingBitmap, 0.5f);
        } catch (Throwable e) {
            setStatus("版式检测失败: " + e);
            return;
        }
        mon("← 版式检测得到 " + (res.regions == null ? 0 : res.regions.size()) + " 个区域");
        if (cancelled) { setStatus("已取消"); return; }
        if (res.regions == null || res.regions.isEmpty()) {
            setStatus("未检测到版面区域，改用整页识别");
            doAuto();
            return;
        }

        int skipCount = 0;
        for (LayoutModel.Region rr : res.regions) if (LayoutModel.skipLabel(rr.label)) skipCount++;
        setStatus("检测到 " + res.regions.size() + " 区（跳过 " + skipCount + " 个纯图片区），开始识别…");
        StringBuilder all = new StringBuilder();
        final int pageW = pendingBitmap.getWidth();
        final int pageH = pendingBitmap.getHeight();
        StringBuilder html = new StringBuilder(2048);
        html.append("<html><head><meta charset='utf-8'><style>")
            .append("body{margin:0;padding:6px;background:#101418;color:#e8eaed;font-family:sans-serif}")
            .append("#pg{position:relative;width:100%;}")
            .append(".b{position:absolute;overflow:hidden;line-height:1.12;font-size:2vw;white-space:pre-wrap}")
            .append(".t{font-weight:700;font-size:2.6vw}")
            .append(".q{border:1px dashed #6a7480;color:#6a7480;font-size:1.6vw;display:flex;align-items:center;justify-content:center}")
            .append(".h{font-weight:700;font-size:2.3vw}")
            .append(".f{font-family:monospace;font-style:italic;color:#c9d1d9}")
            .append(".tb{font-family:monospace;font-size:1.7vw}")
            .append(".s{color:#f0c674;border:1px solid #4a5568;border-radius:3px}")
            .append(".c{color:#9ece6a}")
            .append(".hf{color:#8b949e;font-size:1.6vw}")
            .append("</style></head><body><div id='pg'>");
        int n = 0;
        for (LayoutModel.Region r : res.regions) {
            if (cancelled) break;
            // 若该区域几乎完全落在另一个更大的区域里 -> 跳过 (避免重复识别 + 渲染重叠)
            boolean nested = false;
            for (LayoutModel.Region other : res.regions) {
                if (other == r) continue;
                float oa = (other.xmax - other.xmin) * (other.ymax - other.ymin);
                float ra = (r.xmax - r.xmin) * (r.ymax - r.ymin);
                if (oa <= ra) continue;   // other 不是更大的框
                float iw = Math.min(r.xmax, other.xmax) - Math.max(r.xmin, other.xmin);
                float ih = Math.min(r.ymax, other.ymax) - Math.max(r.ymin, other.ymin);
                if (iw > 0 && ih > 0 && (iw * ih) / ra > 0.85f) { nested = true; break; }
            }
            if (nested) {
                mon("  跳过嵌套区域 " + r.label + " (已被更大区域覆盖)");
                continue;
            }
            n++;
            final int cn = n;
            final int ctotal = res.regions.size();
            if (LayoutModel.skipLabel(r.label)) {
                all.append("### [").append(r.label).append("] （跳过：纯图片区）\n\n");
                                html.append(htmlBlock(r, "图片", "b q", pageW, pageH));
continue;
            }
            mon("[" + cn + "/" + ctotal + "] " + r.label + " bbox=(" + Math.round(r.xmin) + "," + Math.round(r.ymin) + "," + Math.round(r.xmax) + "," + Math.round(r.ymax) + ")");
            ui.post(() -> setStatus("识别第 " + cn + "/" + ctotal + " 区（" + r.label + "）…"));
            try {
                int bw = pendingBitmap.getWidth(), bh = pendingBitmap.getHeight();
                int x = Math.max(0, (int) r.xmin), y = Math.max(0, (int) r.ymin);
                int x2 = Math.min(bw, (int) r.xmax), y2 = Math.min(bh, (int) r.ymax);
                int w = x2 - x, h = y2 - y;
                if (w < 8 || h < 8 || x >= bw || y >= bh) continue;
                Bitmap crop0 = Bitmap.createBitmap(pendingBitmap, x, y, w, h);
                Bitmap crop = LayoutModel.trimWhite(crop0);
                if (crop != crop0) { try { crop0.recycle(); } catch (Throwable ignored) {} }

                // 按区域类型选提示词
                String prompt = LayoutModel.promptForLabel(r.label);
                Bitmap saved = pendingBitmap;
                pendingBitmap = crop;
                String text;
                try {
                    text = callOcr(prompt);
                } finally {
                    pendingBitmap = saved;
                    try { if (crop != saved) crop.recycle(); } catch (Throwable ignored) {}
                }
                int ind = Math.max(0, Math.round(Math.max(0f, r.xmin) / (float) pageW * 8));
                all.append(formatRegion(r.label, text, ind));
                html.append(htmlBlock(r, htmlTextFor(r.label, text), htmlClassFor(r.label), pageW, pageH));
            } catch (Exception e) {
                all.append("### [").append(r.label).append("] 识别失败: ")
                   .append(e.getMessage()).append("\n\n");
            }
        }
        layoutHtml = html.toString() + "</div></body></html>";
        setResult(all.toString());
        if (cancelled) setStatus("已取消（已识别 " + n + " 个区域）");
        else setStatus("完成（" + res.regions.size() + " 区域）");
    }

    /** 按版面元素类型组织输出, 尽量保留原图版式: 标题分级/表格/公式/引用 */
    private static String formatRegion(String label, String text, int indent) {
        if (text == null) text = "";
        text = text.trim();
        if (text.isEmpty()) return "";
        String lb = label == null ? "" : label;
        String flat = text.replace('\n', ' ');
        StringBuilder b = new StringBuilder();
        if (lb.equals("doc_title")) {
            b.append("# ").append(flat);
        } else if (lb.equals("paragraph_title")) {
            b.append("## ").append(flat);
        } else if (lb.equals("figure_title")) {
            b.append("**").append(flat).append("**");
        } else if (lb.equals("display_formula")) {
            b.append("19009\n").append(text).append("\n19009");
        } else if (lb.equals("seal")) {
            b.append("[印章] ").append(text);
        } else if (lb.equals("chart")) {
            b.append("[图表] ").append(text);
        } else if (lb.equals("header") || lb.equals("footer")
                || lb.equals("footnote") || lb.equals("reference")
                || lb.equals("reference_content") || lb.equals("vision_footnote")) {
            b.append("> ").append(text.replace("\n", "\n> "));
        } else {
            b.append(text);
        }
        String out = b.toString();
        if (indent > 0) {
            StringBuilder pad = new StringBuilder();
            for (int i = 0; i < indent; i++) pad.append(' ');
            StringBuilder ib = new StringBuilder();
            for (String line : out.split("\n")) {
                ib.append(pad).append(line).append("\n");
            }
            out = ib.toString().trim();
        }
        return out + "\n\n";
    }

        /** 按版面元素类型选 HTML 样式类 */
    private static String htmlClassFor(String label) {
        if (label == null) return "b";
        switch (label) {
            case "doc_title":        return "b t";
            case "paragraph_title":  return "b h";
            case "display_formula":
            case "inline_formula":   return "b f";
            case "table":            return "b tb";
            case "seal":             return "b s";
            case "chart":            return "b c";
            case "header":
            case "footer":           return "b hf";
            default:                 return "b";
        }
    }

    /** 按版面元素类型给 HTML 内容加前缀 */
    private static String htmlTextFor(String label, String text) {
        if (label == null || text == null) return text;
        if (label.equals("seal"))  return "[印章] " + text;
        if (label.equals("chart")) return "[图表] " + text;
        if (label.equals("table")) return text;
        return text;
    }

    /** 生成一个绝对定位的 HTML 块 (百分比坐标, 保住版式) */
    private static String htmlBlock(LayoutModel.Region r, String text, String cls, int pw, int ph) {
        double l = Math.max(0, r.xmin) / pw * 100.0;
        double t = Math.max(0, r.ymin) / ph * 100.0;
        double w = Math.max(0, r.xmax - r.xmin) / pw * 100.0;
        double h = Math.max(0, r.ymax - r.ymin) / ph * 100.0;
        String esc = text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\n", "<br>");
        return "<div class='" + cls + "' style='left:" + f2(l) + "%;top:" + f2(t)
                + "%;width:" + f2(w) + "%;height:" + f2(h) + "%'>" + esc + "</div>";
    }

    private static String f2(double v) {
        return String.format(java.util.Locale.US, "%.2f", v);
    }

    /** 用 WebView 展示原版式还原视图 */
    private void showLayoutHtml() {
        if (layoutHtml == null) { setStatus("先用版式模型识别一次"); return; }
        android.webkit.WebView wv = new android.webkit.WebView(this);
        wv.getSettings().setJavaScriptEnabled(false);
        wv.setBackgroundColor(0xFF101418);
        wv.loadDataWithBaseURL(null, layoutHtml, "text/html", "utf-8", null);
        new android.app.AlertDialog.Builder(this)
            .setTitle("原版式还原")
            .setView(wv)
            .setPositiveButton("关闭", null)
            .show();
    }

private void doAuto() {
        if (useLayout && layoutRunner != null) { doLayoutPipeline(); return; }
        setStatus("自动识别中（第1步 OCR）…");
        String first;
        try {
            first = callOcr("OCR:");
        } catch (Exception e) {
            setStatus("识别失败：" + e.getMessage());
            return;
        }

        // 判断是否像表格 (含 | 或大量对齐空格)
        boolean looksTable = first.contains("|") && first.split("\\|").length >= 3;
        // 判断是否像公式 (希腊字母/数学符号/LaTeX 指令)
        boolean looksFormula = first.matches("(?s).*(\\frac|\\sqrt|\\sum|\\int|[\u03b1-\u03c9]|[\u2260\u2264\u2265\u00b1\u2211\u221a]).*");

        if (looksTable) {
            setStatus("检测到表格，用表格模式重新识别…");
            try {
                setResult(callOcr("Table Recognition:"));
                setStatus("识别完成（表格模式）");
            } catch (Exception e) {
                setResult(first);
                setStatus("表格模式失败，回退到 OCR");
            }
        } else if (looksFormula) {
            setStatus("检测到公式，用公式模式重新识别…");
            try {
                setResult(callOcr("Formula Recognition:"));
                setStatus("识别完成（公式模式）");
            } catch (Exception e) {
                setResult(first);
                setStatus("公式模式失败，回退到 OCR");
            }
        } else {
            setResult(first);
            setStatus("识别完成（OCR）");
        }
    }

    /** 调用 OCR 服务, 返回去掉 JSON 包装的文本 */
    /** 采样解码: 限制最长边不超过 maxSide, 避免大图 OOM */
    private Bitmap decodeSampled(Uri uri, int maxSide) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        InputStream in1 = getContentResolver().openInputStream(uri);
        if (in1 == null) throw new Exception("无法打开图片");
        try { BitmapFactory.decodeStream(in1, null, bounds); } finally { try { in1.close(); } catch (Throwable ignored) {} }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new Exception("不是有效的图片文件");

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2;

        BitmapFactory.Options opt = new BitmapFactory.Options();
        opt.inSampleSize = sample;
        InputStream in2 = getContentResolver().openInputStream(uri);
        if (in2 == null) throw new Exception("无法打开图片");
        try {
            Bitmap bm = BitmapFactory.decodeStream(in2, null, opt);
            if (bm == null) throw new Exception("图片解码失败");
            return bm;
        } finally { try { in2.close(); } catch (Throwable ignored) {} }
    }

    /** 按官方规则预处理图片: 缩放 + base64
     *  规则1: max_pixels = (task是否spotting ? 2048 : 1280) * 28 * 28
     *  规则2: spotting 且 宽高都 < 1500 时, 放大2倍
     */
    private String prepareImageB64(String task) {
        if (pendingBitmap == null) return null;
        Bitmap bm = pendingBitmap;
        int w = bm.getWidth(), h = bm.getHeight();
        // 限制最大像素 (官方上限)
        long maxPixels = 1280L * 28L * 28L;
        long curPixels = (long) w * (long) h;
        if (curPixels > maxPixels) {
            double scale = Math.sqrt((double) maxPixels / (double) curPixels);
            w = Math.max(1, (int) Math.round(w * scale));
            h = Math.max(1, (int) Math.round(h * scale));
        }

        Bitmap out = bm;
        if (w != bm.getWidth() || h != bm.getHeight()) {
            out = Bitmap.createScaledBitmap(bm, w, h, true);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        // JPEG 95: 比 PNG 小很多, 大幅降低 base64 内存占用
        out.compress(Bitmap.CompressFormat.JPEG, 95, bos);
        byte[] data = bos.toByteArray();
        String b64 = Base64.encodeToString(data, Base64.NO_WRAP);
        // 回收临时缩放位图, 避免内存累积
        if (out != bm) { try { out.recycle(); } catch (Throwable ignored) {} }
        return b64;
    }

    private String callOcr(String task) throws Exception {
        if (cancelled) throw new Exception("已取消");
        String b64 = prepareImageB64(task);
        if (b64 == null) throw new Exception("还没有选择图片");
        mon("→ 请求 任务=" + task + " 主图=" + pendingBitmap.getWidth() + "x" + pendingBitmap.getHeight()
            + " base64=" + (b64.length() / 1024) + "KB");
        String body = "{\"model\":\"paddleocr\",\"messages\":[{\"role\":\"user\",\"content\":["
            + "{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/jpeg;base64," + b64 + "\"}},"
            + "{\"type\":\"text\",\"text\":\"" + task + "\"}]}],"
            + "\"max_tokens\":512,\"temperature\":0}";
        long t0 = System.currentTimeMillis();
        java.net.HttpURLConnection c = (java.net.HttpURLConnection)
            new java.net.URL("http://127.0.0.1:8118/v1/chat/completions").openConnection();
        c.setDoOutput(true);
        c.setConnectTimeout(15000);
        c.setReadTimeout(600000);
        c.setRequestProperty("Content-Type", "application/json");
        c.getOutputStream().write(body.getBytes("UTF-8"));
        int code = c.getResponseCode();
        java.io.InputStream is = code < 400 ? c.getInputStream() : c.getErrorStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        String resp = bo.toString("UTF-8");
        long t1 = System.currentTimeMillis();
        if (code >= 400) {
            mon("← HTTP " + code + " " + resp.substring(0, Math.min(160, resp.length())));
            throw new Exception("HTTP " + code + ": " + resp.substring(0, Math.min(200, resp.length())));
        }
        String content = extractContent(resp);
        int ti = resp.indexOf("\"timings\"");
        String tm = (ti > 0 && resp.indexOf("}", ti) > 0) ? resp.substring(ti, Math.min(ti + 160, resp.length())) : "";
        mon("← HTTP " + code + " 耗时 " + (t1 - t0) + "ms 返回 " + content.length() + " 字");
        if (!tm.isEmpty()) mon("   " + tm.replace("\n", " "));
        mon("   内容: " + content.substring(0, Math.min(120, content.length())).replace("\n", " "));
        return content;
    }

    /** 从返回 JSON 里提取 content 文本 */
    private String extractContent(String json) {
        int i = json.indexOf("\"content\":\"");
        if (i < 0) return json;
        int start = i + "\"content\":\"".length();
        StringBuilder sb = new StringBuilder();
        boolean esc = false;
        for (int p = start; p < json.length(); p++) {
            char ch = json.charAt(p);
            if (esc) {
                if (ch == 'n') sb.append('\n');
                else if (ch == 't') sb.append('\t');
                else sb.append(ch);
                esc = false;
            } else if (ch == '\\') {
                esc = true;
            } else if (ch == '"') {
                break;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }
}
