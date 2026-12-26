# PaddleOCR-VL for Android

在 Android 手机上本地运行 **PaddleOCR-VL-1.8** 的 APK，支持版式分析两阶段识别。
纯 CPU 推理，无需联网，无需 Gradle / Android Studio 构建。

---

## 现状

| 项目 | 状态 |
|---|---|
| PaddleOCR-VL 本地推理 | ✅ 可用（llama.cpp GGUF） |
| 版式检测 PP-DocLayoutV4 | ✅ 可用（ONNX Runtime） |
| 6 种识别模式 | ✅ OCR / 表格 / 公式 / 图表 / 印章 / 自动 |
| 输出 | Markdown 文本 + HTML 版式还原视图 |
| 进度监视窗 | ✅ 请求/响应实时日志 |
| 构建方式 | 手写脚本（aapt2 + d8 + apksigner），无 Gradle |
| **云端 API 接入** | ❌ 待做（见 Roadmap） |
| **多图批量 → 文档** | ❌ 待做（见 Roadmap） |

---

## 快速开始

### 1. 安装 APK

```
app/build/v28-signed.apk   （自行构建，见下）
```

### 2. 准备模型

模型**不随 APK 分发**，需自行下载放到手机存储：

| 文件 | 大小 | 来源 |
|---|---|---|
| `PaddleOCR-VL-1.8-GGUF-Q4_K_M.gguf` | 286MB | [官方 GGUF](https://huggingface.co/PaddlePaddle/PaddleOCR-VL-1.8-GGUF) 自行量化（见下） |
| `PaddleOCR-VL-1.8-GGUF-mmproj-Q8_0.gguf` | 570MB | 同上 |
| `PP-DocLayoutV4.onnx`（可选，版式检测） | 130MB | [官方 ONNX](https://huggingface.co/PaddlePaddle/PP-DocLayoutV4_onnx) |

**量化方法**（速度差 12 倍，必做）：

```bash
llama-quantize PaddleOCR-VL-1.8-GGUF.gguf        main-Q4_K_M.gguf Q4_K_M
llama-quantize PaddleOCR-VL-1.8-GGUF-mmproj.gguf mmproj-Q8_0.gguf Q8_0
```

### 3. 使用

1. 点【主模型】→ 选 `...Q4_K_M.gguf`
2. 点【视觉投影】→ 选 `...mmproj-Q8_0.gguf`
3. 点【版式模型】→ 选 `PP-DocLayoutV4.onnx`（可选）
4. 点【启动 OCR 服务】→ 等状态变「服务就绪」
5. 选图片 → 选模式 → 开始识别

---

## 性能实测（这台 8 核 ARM64 手机）

### 量化是决定性优化

| 配置 | 单张耗时 |
|---|---|
| 原始 BF16（892MB + 841MB） | 88 秒 |
| + mmproj 量化 Q8_0 | 23 秒 |
| **+ 主模型量化 Q4_K_M** | **7.4 秒** |

### CPU 线程配置（量化后重测，结论与直觉相反）

| 配置 | 耗时 |
|---|---|
| **4 线程 + 绑大核 (`--cpu-mask 0xf0`)** | **8.5s** ✅ |
| + flash-attention on | 7.8s ✅ |
| 8 线程全核 (`--cpu-mask 0xff`) | 23.8s ❌ |
| `--prio 2 --cpu-strict 1` | 33.2s ❌ |

**关键：不要开超过物理大核数**（这台是 4×A78 + 4×A55）。
量化后是计算受限，小核（A55）会拖慢同步屏障。

---

## 踩过的坑（重要，省得重蹈）

### 1. 图像预处理必须除以 255

官方 `inference.yml` 里 `norm_type: none` 指**不做 mean/std 标准化**，
但**仍需 `/255`**。漏掉这步 → 模型分数只有 0.08，全部被阈值过滤 → 检测 0 个区域。

```
RGB 0-255 直喂 → maxScore 0.0804 ❌
RGB ÷255      → maxScore 0.8600 ✅
```

### 2. 版式模型输出是 10 列四边形，不是 6 列 bbox

`fetch_name_0` 形状 `[300, 10]`，每行：
```
[cls_id, score, x1,y1, x2,y2, x3,y3, x4,y4]
```
取四点外接矩形用。

### 3. 版式区域有嵌套包含关系

模型会把「正文块」和其中的「公式块」同时框出来（IoU 0.48，NMS 滤不掉）。
绝对定位渲染会重叠。当前策略：**跳过被更大区域包含的子区域**（代价是丢失独立公式框）。

### 4. Android 10+ 不能从 filesDir 执行二进制

SELinux 禁止。修复：**直接从 `nativeLibraryDir` 执行**（系统解包的 lib 目录允许 exec）。
前提是 ELF 是 PIE (ET_DYN)。`llama-server` 需要改名为 `libllama-server-bin.so` 才能被解包。

### 5. 分区存储禁止按路径读 /storage/emulated/0 的非媒体文件

`EACCES` (errno 13)。修复：**用 ContentResolver 复制到应用私有目录**再读。

### 6. ORT 需要两个 native 库

`libonnxruntime.so` + `libonnxruntime4j_jni.so`。少一个 → `UnsatisfiedLinkError`。

### 7. 明文 HTTP 被拦

targetSdk ≥ 28 默认禁止。需 manifest 加 `android:usesCleartextTraffic="true"`。

### 8. 停止服务后再启动会 code 1 退出

端口 8118 残留占用。修复：停止时等进程真退出 + 兜底 `kill -9` 残留进程。

---

## 构建（无 Gradle）

设备上直接构建需要工具链，见 `build-scripts/build.sh` 头部注释。

```bash
bash build-scripts/build.sh 29    # 产出 app/build/v29-signed.apk
```

工具链来源：
- **JBR 21 (Android arm64)**：https://github.com/I-hope1/AndroidJBR/releases
- **aapt2 / d8 / apksigner**：https://packages.termux.dev/ (apt 仓库)
- **android.jar**：https://dl.google.com/android/repository/platform-33_r02.zip
- **ONNX Runtime Android AAR**：https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/

---

## Roadmap / 待做功能

### 高优先级

- [ ] **云端 API 模式**（主要需求）
  用户反馈：上百张图片本地跑太慢，应以 API 为主、本地为辅。
  实现要点：在 app 内配置 API Key + endpoint，把 OCR 请求转发到云端，
  保留本地模式作为离线回退。推荐提供商见 `docs/API_PROVIDERS.md`。
- [ ] **多选图片批量识别 → 合成文档**
  一次选很多张 → 逐个识别 → 拼接成 Markdown/HTML 文档导出。
- [ ] 批量进度条 + 批量失败重试

### 中优先级

- [ ] 版式渲染：解决嵌套重叠（当前跳过子区域，信息有损）
- [ ] 长按结果文本导出/分享
- [ ] 识别历史记录

### 低优先级

- [ ] 图片裁剪/预览
- [ ] 多语言界面

---

## 目录结构

```
app/src/main/
  AndroidManifest.xml
  java/com/ocr/app/
    MainActivity.java   主界面 + 识别流程编排
    LayoutModel.java    版式检测后处理（标签表 / NMS / 渲染格式）
    LayoutRunner.java   ONNX Runtime 调用
build-scripts/
  build.sh              完整构建脚本
  mkzip.js              纯 JS zip 打包（APK 追加文件）
  arx.js                ar 归档解包（deb 提取用）
  unxz.mjs              xz 解压（WASM，提取 deb 里的二进制）
docs/
  API_PROVIDERS.md      云端 OCR API 提供商对比与接入教程
```

## 许可

本项目代码 MIT。使用的模型各有其许可：
- PaddleOCR-VL-1.8: Apache-2.0
- PP-DocLayoutV4: Apache-2.0

---

## 如何参与

欢迎接手以下工作（见 Roadmap）。

**提 issue**：https://github.com/skyLibrakabrith/paddleocr-android/issues

**开发前必读**：
1. 本文「踩过的坑」8 条 —— 都是实测踩出来的，能省很多时间
2. `docs/API_PROVIDERS.md` —— 云端 API 接入方案已调研好

**构建环境**：本项目**不用 Gradle**（Android 设备上直接用手写脚本构建）。
如果方便，也欢迎帮忙补一份标准 Gradle 构建配置。

---

## 已经做了什么 / 还没做

### ✅ 已完成

- 本地 PaddleOCR-VL-1.8 推理（llama.cpp GGUF）
- 版式检测 PP-DocLayoutV4（ONNX Runtime）
- 6 种识别模式 + 自动模式
- 模型量化优化（88s → 7.4s 单张）
- CPU 线程调优（4 线程绑大核最优）
- 图片预处理（尺寸上限、JPEG 压缩）
- 结果 HTML 版式还原视图
- 底部实时监视窗（请求/响应/耗时）
- 模型文件选择（自动下载 / 本地选择）
- 分区存储适配（ContentResolver 复制）

### ❌ 未完成（留给协作者）

- [ ] **云端 API 模式** ← 用户明确要求，优先级最高
- [ ] **批量多选图片 → 合成文档**
- [ ] 版式嵌套重叠的更好解法（当前跳过子区域有信息损失）
- [ ] 识别结果导出（Markdown/HTML 文件）

---

## 已知限制

- 单张图片识别仍需数秒（本地 CPU 推理上限）
- 版式模型对「正文中嵌公式」的场景会产生嵌套框，绝对定位渲染重叠
- 模型体积大（量化后 286MB + 570MB），首次加载慢
- 构建依赖手工准备工具链（见 `build-scripts/build.sh` 头部）
