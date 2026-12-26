# 云端 OCR API 提供商（接入指南）

> 目标：把大量图片交给云端 API 处理，本地模型仅作离线回退。
> 上百张图片场景下，本地 CPU 识别每张 7~8 秒，云端通常 1~3 秒且可并发。

---

## 推荐提供商

### 1. 百度智能云 · 文字识别（PaddleOCR 官方系）

- 网址：https://cloud.baidu.com/product/ocr
- 和本地模型同源（PaddleOCR 是百度开源的），中文识别结果最接近
- 免费额度：每月 1000 次（个人认证）
- 接口：REST，无需 SDK，直接 HTTP POST

**接入示例**（图片识别）：

```bash
# 1. 取 access_token
curl -X POST "https://aip.baidubce.com/oauth/2.0/token?grant_type=client_credentials&client_id=API_KEY&client_secret=SECRET_KEY"

# 2. 调通用文字识别
curl -X POST "https://aip.baidubce.com/rest/2.0/ocr/v1/general_basic?access_token=TOKEN" \
  -H "Content-Type: application/x-www-form-urlencoded" \
  --data-urlencode "image=<base64 后的图片>" \
  --data-urlencode "detect_direction=true"
```

**表格识别**：`/rest/2.0/ocr/v1/table`（返回 HTML 表格）

---

### 2. 阿里云 · OCR 统一识别

- 网址：https://www.aliyun.com/product/ocr
- 免费额度：每月 500 次
- 支持：通用文字、表格、公式、票据、证件

```bash
aliyun ocr RecognizeGeneral --image_url "https://..." 
```

---

### 3. 腾讯云 · 文字识别

- 网址：https://cloud.tencent.com/product/ocr
- 免费额度：每月 1000 次
- 支持：通用、表格、公式、印章识别

**Python SDK**：

```python
from tencentcloud.ocr.v20181119 import ocr_client, models
client = ocr_client.OcrClient(cred, "ap-guangzhou")
req = models.GeneralBasicOCRRequest()
req.ImageBase64 = base64.b64encode(open("a.jpg","rb").read()).decode()
print(client.GeneralBasicOCR(req).TextDetections)
```

---

### 4. 火山引擎（字节）· 视觉智能

- 网址：https://www.volcengine.com/product/OCR
- 免费额度：每月 1000 次
- 有「文档解析」接口，支持版式

---

### 5. 通用 OpenAI 兼容方式（自建/第三方）

如果已有 OpenAI 兼容的视觉模型（如 GPT-4o、Qwen-VL-API、GLM-4V），
可以复用本 app 现有的 HTTP 调用逻辑，只需换 endpoint + 模型名 + Key：

```json
POST https://api.openai.com/v1/chat/completions
{
  "model": "gpt-4o",
  "messages": [{
    "role": "user",
    "content": [
      {"type":"image_url","image_url":{"url":"data:image/jpeg;base64,..."}},
      {"type":"text","text":"OCR:"}
    ]
  }]
}
```

> 注意：这类视觉大模型和 PaddleOCR-VL 的 prompt 习惯不同（`OCR:` 未必有效），
> 接入时建议用自然语言指令，如「请识别图中所有文字，按原版式输出 Markdown」。

---

## 计费对比（2026 年公开价，供参考）

| 提供商 | 免费额度 | 通用 OCR | 表格识别 |
|---|---|---|---|
| 百度智能云 | 1000 次/月 | 约 ¥0.005/次 | 约 ¥0.02/次 |
| 阿里云 | 500 次/月 | 约 ¥0.004/次 | 约 ¥0.015/次 |
| 腾讯云 | 1000 次/月 | 约 ¥0.005/次 | 约 ¥0.02/次 |

> ⚠️ 具体价格随时变动，接入前请以各官网页面为准。

**成本估算**：100 张图片 ≈ 100 次调用 ≈ ¥0.5（百度通用 OCR）。
用免费额度基本够个人使用。

---

## 接入实现建议（给后续协作者）

当前 app 的识别逻辑集中在 `MainActivity.callOcr()`，它向
`http://127.0.0.1:8118/v1/chat/completions` 发 OpenAI 兼容请求。

**最小改动方案**：

1. 新增 `ApiConfig`：保存 provider / apiKey / endpoint / model（SharedPreferences）
2. 把 `callOcr()` 拆成两个实现：
   - `callLocalOcr(task)`  —— 现有逻辑不变
   - `callCloudOcr(task)`  —— 按 provider 构造请求
3. 在 UI 加一个开关：「识别引擎：本地 / 云端」
4. 云端返回格式不同（如百度的 `words_result`），需要适配到同一输出结构

**注意点**：

- API Key 存 SharedPreferences 即可（本 app 不联网同步），但**不要硬编码**
- 云端需要图片 **base64 或 URL**，注意各家的大小限制（通常 4MB）
- 批量场景建议并发控制（如 3~5 并发），`--parallel` 类似做法
- 失败重试：网络错误 / 限流（429）
