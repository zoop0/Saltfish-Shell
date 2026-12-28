# Saltfish Shell Tiana 后端（咸鱼 Shell 后台）

Go 单文件服务，部署在 Tiana Function `fn-TyQqyv2Uo3n2Csjc63mlb4Bo`，源码与线上发布版本保持一致。

## 主要接口

- `GET/POST /announcement`：普通公告。App 启动时优先读取这里；管理员在管理页“公告”栏目保存后立即生效。
- `POST /ai/chat`：鲸鱼 AI 对话。按 `configuredAIChannels()` 的顺序逐个尝试，一个通道忙线/限流/超时自动切换下一个。
- `GET /ai/config`：查看当前可用通道与主通道（不返回任何 Key）。
- `GET /ai/probe?provider=通道名称`：用当前函数出口测试单个免费通道；需要网关 Function Token（与 `/ai/chat` 一致，不在客户端界面展示）。
- `/manifest/*`、`/release/*`、`/apk/*`：App 更新清单与发布。

## 鲸鱼 AI 通道配置

固定付费/自定义通道读取环境变量：`DEEPSEEK_API_KEY`、`SILICONFLOW_API_KEY`、`ZHIPU_API_KEY`、`OPENROUTER_API_KEY`、`MOONSHOT_API_KEY`、`GEMINI_API_KEY`、`GROQ_API_KEY`。未配置 Key 时跳过。

无需 Key 的免费通道按以下顺序自动故障切换：

1. **Stonechat FLM** — `https://flm.stonech.at/v1/chat/completions`，默认模型 `auto`（环境变量 `FLM_URL` / `FLM_MODEL`）
2. **Free.ai DeepSeek** — `https://api.free.ai/v1/chat/completions`，默认模型 `deepseek-r1`（`FREEAI_DEEPSEEK_URL` / `FREEAI_DEEPSEEK_MODEL`）
3. **Free.ai** — 同端点，默认模型 `qwen7b`（`FREEAI_URL` / `FREEAI_MODEL`）
4. **BlockRun**、**APISFreeLLM**、**Pollinations** 作为后续兜底

可用 `AI_PRIMARY=通道名称` 调整主通道；不设置时按以上顺序。需要切换或替换免费通道时，只需修改 `configuredAIChannels()` 中 `freeChannels` 的 URL / 默认模型或对应环境变量，客户端无需更新。

## 约定

- 后端目录不保存任何 API Key 或 Function Token。
- `mode` 字段目前由客户端写入 system prompt（普通 / Shell / Root），后端只负责转发对话与自动切换通道。
- `/ai/chat` 最多保留最近 32 条消息，单条 60000 字符以内，总体积上限 512KB。
