# AI 语音助手（Android · Kotlin + Compose）

一款语音优先的安卓 AI 助手：**离线语音唤醒 → 离线普通话/四川话整句识别 → OpenAI 兼容大模型 → 系统 TTS 播报 → 自动连续对话**。1.0.6 改进**离线模型导入解压**：流式选择性解压只提取 `model*.onnx` 与 `tokens.txt` 并原子替换，显著降低车机/低存储设备的空间占用与失败率；1.0.5 修复**车机（吉利银河 OS 等无系统文件选择器的 ROM）点击配置文件/离线模型导入立即闪退**的问题，并新增内置文件选择器与本地导入目录；1.0.4 新增**配置文件**：把全部大模型配置（多套，含默认模型选择）与高德 Web 服务 Key 保存为一份 JSON 文件，支持外部编辑后导入与导出；1.0.3 增强：**全双工语音打断、情感对话/人设、唤醒应答、其他音频播放时也能唤醒并压低媒体音量、系统顶部交互浮窗、语音点歌（QQ音乐/网易云音乐/汽水音乐）、高德多途经点导航（优先所在城市）**；同时支持实时天气（GPS/城市名，Open-Meteo 数据交给大模型回答）、自定义中文唤醒词、单会话不落库，以及文字聊天、图片理解、提示词模板与多模型切换。

- 应用名：AI 语音助手
- 包名：`com.example.aiassistant`
- 版本：1.0.6（debug 自用/测试包）
- 最低系统：Android 8.0（API 26）；APK 仅包含 `arm64-v8a`（64 位 ARM 手机）
- 调试 APK：`dist/ai-voice-assistant-debug.apk`

### 版本变更摘要

- **1.0.6（当前）**
  - **模型导入/下载解压失败修复**：新增 `ArchiveExtractor.extractSelected` 流式选择性解压，直接从输入流只提取 FireRed 的 `model*.onnx` 与 `tokens.txt` 到 `filesDir/speech/asr.staging`，跳过 `test_wavs` 等文件，不再“压缩包复制 + 完整解压 + 再次复制 model”三步；导入峰值空间由约 2–3GB 降到约 800MB，下载解压也省去完整解压副本与二次复制
  - **安全替换**：旧模型先改名为 `asr.old` 备份，staging 在同一文件系统内改名替换，失败自动恢复旧模型；解压/校验失败不会删除现有可用模型
  - **更明确的失败提示**：解压前检查可用空间（需约 850MB，提示当前可用 MB）；校验模型大小/`tokens.txt` 完整性并提示实际大小；解压异常包装为「解压失败：原因」；不再静默失败
  - 导入不再把整个压缩包复制到 cacheDir（直接从 `content://`/`file://` 流式读取），下载校验后直接从 `.part` 文件流式解压
- **1.0.5**
  - **车机/无 DocumentsUI 导入闪退修复**：系统 `ACTION_OPEN_DOCUMENT` 不可用时 `launcher.launch()` 抛出 `ActivityNotFoundException` 会导致点击「导入」瞬间闪退；现所有系统文件选择器启动均安全捕获异常，并回退 `ACTION_GET_CONTENT` → 内置文件选择器；导出/图片选择同样加保护并有本地目录保存回退
  - **内置文件选择器**：配置/模型卡片新增「内置选择」；可直接浏览 App 专属导入目录、系统下载目录、内部存储、U 盘/可移动存储卷，按 `.json/.txt` 或模型压缩包后缀过滤；Android 11+ 引导授予「所有文件访问权限」，Android 8–10 申请 `READ_EXTERNAL_STORAGE`；无法授权时仍可使用 App 专属导入目录
  - **模型导入修复**：`ArchiveExtractor` 解压上限由 600MiB 提升到 1.5GiB（原上限小于 FireRedASR2 约 740MB 的 model.onnx，导致通过 App 下载/导入官方模型失败）；模型导入支持 `file://` 与 `content://`，不返回 DISPLAY_NAME 时按路径/文件头（`BZh`/`PK`/gzip）识别压缩格式；导入/下载增加 OOM 提示兜底，避免低内存车机闪退
  - **其他加固**：配置导入在 IO 线程读取与解析并兜底异常输入；导入确认框限制超长模型名/模型名显示；修复 `AppConfigFile.defaultModel` 空模型列表潜在越界
- **1.0.4**
  - **配置文件（多模型 + 高德 Key）**：设置 → 配置文件可导出/导入一份 JSON，包含**全部大模型配置**（名称、Base URL、API Key、模型名、视觉支持，可增删多套）、`defaultModel` 默认模型引用与 `amapWebKey`；不包含聊天记录与其他设置；不提供 App 内编辑，可用任意文本编辑器修改导出的 JSON 后再导入
  - 导入前显示确认对话框（逐个模型展示名称/模型名/Base URL/掩码 API Key/默认与视觉标记、高德 Key 处理方式），确认后**全量替换模型配置**并设置默认模型；导入时逐项校验（错误定位到第几个模型与字段）；导入文件未写 `amapWebKey` 时保留本机高德 Key，空字符串则清除；其他设置不变
  - 密钥仍由 Android Keystore 加密保存，但导出的文件含明文密钥
  - 顺带修复：Snackbar 消息置空时被 LaunchedEffect 取消导致提示一闪而过/不显示的问题（导入错误、导入成功等提示现可正常显示）
- **1.0.3**
  - **方言离线识别**：改用 FireRedASR2 CTC int8（约 520MB 下载包 / 740MB 模型），整句离线识别**普通话 + 四川话**；旧版 2023 模型判为过期并需重新下载/导入；新增「正在识别…」阶段
  - **全双工语音打断**：AEC（VOICE_COMMUNICATION + 硬件回声消除 + 扬声器路由）+ bargeVad + 预卷缓冲 + 回显文本校验；误打断/残余回声后可续播剩余回答
  - **聆听可靠性**：句末静音 1.2s、单句最长 30s；说话前等待静音不再写入识别缓冲；能量回退 + 超时保护；识别期间继续说话会并入同一句
  - **情感对话**：三套人设（温柔贴心/活泼元气/沉稳可靠）+ 文本情绪识别 + 共情提示 + 系统 TTS 语速/音高韵律；可关闭共情
  - **唤醒应答**：只唤醒不提问时按人设回应一句（如「我在呢，请说」）；一口气说「唤醒词+问题」不播回应直接回答（2s 预卷 + 去唤醒词前缀）
  - **其他音频下唤醒 / 压低媒体音量**：媒体播放时切换更灵敏 KWS 并用离线 ASR 确认候选；会话期间以 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` 压低其他媒体音量（聆听、播报、提示语、测试播报），结束恢复
  - **系统顶部浮窗**：唤醒后在状态栏下方显示圆角浮窗，实时展示状态、你说、助手流式文本；回待唤醒自动隐藏；需「显示在其他应用上层」权限
  - **语音点歌**：点歌走 QQ音乐/网易云音乐/汽水音乐深链（按设置选择或自动），暂停/继续/上一首/下一首/停止用系统媒体按键；失败回退打开 App 主界面
  - **高德导航（多途经点）**：大模型抽取结构化指令 → 高德 Web 服务解析地点（优先当前城市，`/v3/ip` 缓存 30 分钟）→ 调起高德地图 App 多途经点路线规划；无 Key/未安装/地点找不到给出语音引导
  - 修复：会话期间音频路由到扬声器；`<sil>` 等模型特殊词元过滤；TTS 单句错误不再中断整轮
- **1.0.2**：实时天气（Open-Meteo + 大模型）、单会话不落库、前台服务增加 location 类型
- **1.0.1**：OpenCode Go 兼容（`x-opencode-session`、`User-Agent`、Base URL 自动补全）
- **1.0.0**：离线唤醒/识别、连续对话、自定义唤醒词、文字聊天/图片/多模型/导出等

---

## 1. 功能一览

### 语音助手

- **离线唤醒**：sherpa-onnx 中文 KWS 模型随 APK 打包（wenetspeech 3.3M int8），锁屏/后台可用
- **自定义唤醒词**：App 内输入 2–6 个汉字切换（带声调拼音与词元校验，多音字可选）；内置「你好小助手」，预置常用词
- **离线方言整句识别**：FireRedASR2 CTC int8（`model.onnx` 约 740MB + `tokens.txt`，官方压缩包约 520MB），支持**普通话与四川话**（模型同时支持其他方言/英语但不在验收范围）；整句非流式：说完后约 0.5–2 秒出结果，没有实时字幕；旧版识别模型会提示过期
- **连续对话**：回答播报结束后自动继续聆听，默认等待 10 秒（5–30 秒可调）；句末静音约 1.2s 或单句最长 30s；沉默超时/「退出」「再见」等回到待唤醒
- **唤醒应答**：只说唤醒词时，约 0.8 秒宽限后按当前人设播报回应（温柔「我在呢，请说」/活泼「我在呀，怎么啦？」/沉稳「我在，请说」），随后进入聆听；可在设置关闭。唤醒词+问题一口气说时不播回应，直接识别（唤醒前 2s 预卷 + 剥离唤醒词前缀）
- **全双工语音打断**：AI 思考或播报时可直接开口打断；依赖本机硬件 AEC（设置显示是否可用），可关闭改回点按打断；误打断（空文本/残余回声）时自动续播被打断的当前句及剩余句子；通知栏/界面按钮打断始终保留
- **系统顶部浮窗**：设置 → 语音助手「顶部浮窗」（默认开启）；授权「显示在其他应用上层」后，唤醒会话期间在状态栏下方显示深色圆角浮窗（状态色点 + 状态文字 + 你说 + 助手流式回答/回应/确认语），回到待唤醒自动隐藏；点击浮窗打开 App 语音页，其他区域触摸穿透。语音页/设置页在未授权时给出提示与「去授权」
- **聆听可靠性**：等待说话前的静音不会写入 ASR 缓冲（仅保留约 320ms 预卷）；VAD 阈值 0.4 + 保守能量回退；无语音/追问超时遇仍在说话的活动会延后最多 2 次；进入「正在识别…」后若停顿后继续说，会取消本次识别并把音频并入同一句继续聆听
- **系统 TTS 播报**：按句流式播报（首句到达即开口），跳过代码块/Markdown 标记；语速 0.8–1.3x；支持按句语速/音高参数；单句播报失败自动跳过、继续后续句子
- **压低其他媒体音量（duck）**：唤醒后到会话结束持续申请 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`（`setWillPauseWhenDucked(false)`），覆盖聆听、识别、思考、播报、早退提示语；设置里的「测试播报」和语音自检播报同样请求 duck 焦点，结束后释放让媒体恢复。压低幅度由系统媒体 duck 策略与播放 App 是否响应 `CAN_DUCK` 决定，不直接修改系统音量设置
- **其他音频播放时也可唤醒**：待唤醒时每秒检测 `AudioManager.isMusicActive`；检测到其他音频播放时：
  - 切换到更灵敏的 KWS 参数（阈值 0.25→0.15、score 1.5→2.0、maxActivePaths 4→8）；
  - KWS 命中后不立即唤醒，而是用已加载的 FireRed 模型对「2s 预卷 + 触发帧 + 确认期间音频」独立解码一次，转写包含唤醒词（或去掉「你好」的核心词）才进入会话；不通过则丢弃候选、冷却 1.5s，不播报不打断音乐；
  - 安静环境保持原单段 KWS 低延迟
- **音频路由**：会话期间 `MODE_IN_COMMUNICATION` + `setCommunicationDevice(TYPE_BUILTIN_SPEAKER)` 强制扬声器外放（AEC 参考外放回声，避免路由到听筒）；结束后恢复原 mode/设备
- **锁屏 / 后台常驻**：麦克风前台服务 + 常驻通知；授予精确位置权限后同时带 `location` 类型

### 语音设备指令（仅语音助手生效，文字聊天不触发）

- **识别流程**：明确媒体控制词（暂停/继续播放/下一首/上一首/停止播放等）本地直达不请求模型；其余候选（点歌、导航）先用当前 AI 模型抽取严格 JSON 指令（6s 超时），模型不可用/超时/输出无效时回退本地规则；模型判断「不是指令」则走普通聊天
- **确认与执行**：执行前把用户指令与本地确认/引导语写入当前会话（「查看完整对话」可见）；先用 TTS 播报确认语，播完后再调起外部 App，随后结束本次语音会话释放音频焦点；提示语同样压低媒体音量
- **语音点歌**（设置 → 音乐与导航 → 音乐 App：自动/QQ音乐/网易云音乐/汽水音乐；自动按列表选第一个已安装的）：
  - 支持「播放周杰伦的歌」「来一首七里香」「播放音乐」「暂停」「继续播放」「下一首」「上一首」「停止播放」等
  - 点歌尝试 App 深链搜索：QQ音乐 `qqmusic://qq.com/ui/search?p={"keyword":"..."}`、网易云 `orpheus://search?keyword=...` 及网页搜索回退；汽水音乐暂无公开搜索深链（尝试 `luna://search` / 网页后回退打开主界面并如实说明「请在 App 内搜索」）；所有深链失败都会回退打开 App 主界面
  - 媒体控制用 `AudioManager.dispatchMediaKeyEvent` 发送系统媒体键（影响当前活跃媒体会话）
- **高德导航（多途经点）**（设置 → 音乐与导航 → 高德 Web 服务 Key，Keystore 加密保存）：
  - 支持「导航去宽窄巷子，途经天府广场和春熙路」「先去A再去B最后到C」「从X出发途经B、C到D」「步行/骑车/坐地铁去D」等；最多 5 个途经点
  - 地点解析：`/v3/ip` 获取当前所在城市（直辖市空 city 回退 province，按 key 缓存 30 分钟，失败不阻塞）；目的地/途经点/起点**并行**调用高德 Web 服务 `v3/place/text`（优先 adcode/城市名 `city` 偏置、不设 `citylimit`）→ 无结果回退 `v3/geocode/geo`（同样带 city）；单次请求超时 10s
  - 调起高德 App URI：`amapuri://route/plan/?sourceApplication=AiVoiceAssistant&dev=0&t=<0驾车/1公交/2步行/3骑行>&dlat..&dlon..&dname..&vian=n&vialons=..|..&vialats=..|..&vianames=..|..`（有起点时加 slat/slon/sname；多途经点按驾车规划）
  - 缺少 Key / Key 无效 / 配额 / 地点未找到 / 未安装高德 / 网络异常均有明确语音引导

### 人设与情感

- 三套人设：**温柔贴心**（默认）、**活泼元气**、**沉稳可靠**，设置 → 语音助手切换；每套含提示词、口头禅示例与唤醒回应
- 文本情绪识别（`UserEmotionDetector`，仅根据说话文字/转写，不做声音情绪识别）：HAPPY/SAD/ANXIOUS/ANGRY/TIRED/NEUTRAL，另识别自伤/轻生类 CRISIS 关键词并走安全引导；处理「不开心」「不难过」等否定；可能判断不准，可关闭「共情与情绪识别」
- 每轮临时 system 提示按顺序拼装：基础提示（语音风格+全局提示）→ 人设提示 → 本轮情绪提示（共情/安全引导）→ 天气上下文；不写入会话历史
- 播报韵律：`SpeechStylePolicy` 按用户情绪/回复线索选 WARM/CHEERFUL/GENTLE/CALM/ENCOURAGING，按句传入语速/音高倍率（`KEY_PARAM_RATE`/`KEY_PARAM_PITCH`，系统引擎不支持时退回基础语速）；`VoiceOverlayPolicy` 浮窗实时展示
- 浮窗显示情绪标签（如「听起来有些难过 · 温柔语气」）；CRISIS 仅做共情与鼓励联系信任的人/急救/心理援助，不提供诊断或危险建议

### 实时天气（1.0.2 起）

- 问法：当前位置/城市（「北京天气」「上海明天会下雨吗」「未来三天」「周末天气」等）；天气追问（「那明天呢」）仅当上一轮是天气时生效
- 数据：只用 Open-Meteo（geocoding + forecast，current + daily 7 天）；GPS 精确定位（仅 `ACCESS_FINE_LOCATION`，10 分钟 last-known → 单次 15s GPS → 60 分钟 last-known 标注可能不新鲜；室内超时由模型自然引导）；坐标不保存、不发大模型
- 回答由大模型结合天气上下文生成，不提供本地固定播报模板

### 单会话、不落库

- 全 App 同时最多一个当前会话（文字与语音共用）；每次语音唤醒/new 对话替换；整次唤醒无消息则丢弃空会话；本轮设备指令的本地一问一答写入内存会话；App 重启聊天为空；仅导出当前会话 Markdown；旧版 Room 数据库与图片在启动时清理

### 文字聊天与其他

- OpenAI 兼容流式回复、停止/重新生成/复制；Markdown 渲染与 reasoning 折叠；多模型配置（Keystore 加密 API Key、测试连接、默认模型、对话内切换）；图片理解（视觉模型）；提示词模板；主题
- 设置：配置文件（全部模型 + 高德 Key 的 JSON 导出/导入）、连续聆听、全双工、顶部浮窗、播报语速、人设与情感、语音回答风格、唤醒词、ASR 模型（下载/导入/删除）、自检、音乐与导航（音乐 App、高德 Key）、全局提示词、模板、天气与位置、电池优化

---

## 2. 安装与首次使用

```bash
adb install -r dist/ai-voice-assistant-debug.apk
```

或把 APK 复制到手机后点击安装。需要 Android 8.0+ 的 64 位 ARM 手机。

1. **配置 AI 模型**：设置 → AI 模型 → 添加模型 → 测试连接 → 保存并设为默认；也可以设置 → 配置文件 → 导入文件（导入外部编辑好的多套模型与高德 Key JSON），或先导出 JSON 编辑后再导入
2. **准备离线识别模型**：语音页/设置页「下载模型」（sherpa-onnx 官方 Release 的 `sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2`，约 520MB，安装后约 740MB；校验 SHA-256、断点续传）；或从本地导入该压缩包/解压后的 zip。旧版 2023 模型会提示过期。建议 Wi-Fi、预留 ≥1.5GB 空间。没有系统文件选择器的车机请用「内置选择」：把压缩包放到 App 专属导入目录或授权后从下载目录/U 盘选择
3. **授权顶部浮窗（可选，默认开启）**：设置 → 语音助手 → 顶部浮窗「去系统授权」或语音页提示条 → 系统「悬浮窗」页面选择「AI 语音助手」并打开（ColorOS 在悬浮窗列表里搜索/找到本应用）
4. **配置音乐/导航（可选）**：设置 → 音乐与导航：选择音乐 App（自动/QQ音乐/网易云音乐/汽水音乐）；填写高德开放平台「Web 服务」Key（lbs.amap.com → 创建应用 → 添加 Key → 服务平台选 Web 服务）
5. **GPS（可选）**：设置 → 天气与位置 授权精确位置
6. **开启语音唤醒**：允许麦克风/通知；按提示开启后台电池白名单/自启动；重启后先打开一次 App

---

## 3. AI 服务配置示例

| 服务 | Base URL | 模型名示例 |
| --- | --- | --- |
| OpenCode Go | `https://opencode.ai/inference/go/openai/v1`（填 `https://opencode.ai/inference/go` 自动补全） | 以控制台为准（实测 `deepseek-v4.1-flash`） |
| DeepSeek | `https://api.deepseek.com/v1` | `deepseek-chat`、`deepseek-reasoner` |
| 通义千问（兼容） | `https://dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-plus`；图片 `qwen-vl-plus` |
| Kimi | `https://api.moonshot.cn/v1` | 以文档为准 |
| OpenAI | `https://api.openai.com/v1` | `gpt-4o-mini`、`gpt-4o` |

- 必须 HTTPS；仅 localhost/127.0.0.1/10.0.2.2 允许 HTTP
- **OpenCode Go**：自动带 `x-opencode-session`（按会话稳定）与 `User-Agent: AiVoiceAssistant/1.0 (Android)`；网关转发需保留该头
- API Key 与高德 Key 使用 Android Keystore AES-GCM 加密存本机，不写日志；不会自动上传或导出，仅在你主动执行「导出文件」时以明文写入该 JSON 中；不内置任何 Key

### 配置文件（多模型 + 高德 Key，JSON 导入 / 导出）

位置：设置 → 配置文件。导出文件默认名为 `ai-assistant-config.json`（运行时由系统文件选择器决定保存位置）；「导入文件」选择本地 JSON。App 内不提供 JSON 编辑，可在导出后用电脑/手机文本编辑器修改 `models`、`defaultModel`、`amapWebKey` 再导入。导入为**全量替换全部模型配置并设置默认模型**，不追加合并，其他设置不受影响。

```json
{
  "version": 1,
  "defaultModel": "go",
  "models": [
    {
      "id": "a1b2c3d4-...",
      "name": "go",
      "baseUrl": "https://opencode.ai/inference/go/openai/v1",
      "apiKey": "sk-...",
      "modelId": "deepseek-v4.1-flash",
      "supportsVision": true
    },
    {
      "name": "DeepSeek",
      "baseUrl": "https://api.deepseek.com/v1",
      "apiKey": "sk-...",
      "modelId": "deepseek-chat",
      "supportsVision": false
    }
  ],
  "amapWebKey": "你的高德 Web 服务 Key"
}
```

- `version`：格式版本，当前为 1（可省略；高于 1 会提示升级 App）。
- `defaultModel`：默认模型引用，可填某个模型的 `name`（配置名称）或 `id`；省略/空则取数组第一个；填写后匹配不到任何模型会报错。
- `models`：至少 1 个，可增删多套：
  - `id`（可选）：本机已有模型的 id；保留它可在编辑/重新导入后继续匹配同一配置（当前会话/设置引用不失效）。省略时按 `name` 匹配已有配置，匹配不到则生成新 UUID；导出时会写出 `id`。
  - `name`：配置名称/显示名；省略或留空时回退为 `modelId`。同名时 `defaultModel` 建议用 `id` 或按顺序匹配第一个。
  - `baseUrl`（必填）：OpenAI 兼容接口地址，自动规范化；远程地址必须 HTTPS（仅 localhost / 127.0.0.1 / 10.0.2.2 允许 HTTP）。
  - `apiKey`：可留空（本地无鉴权服务）；导入时去除首尾空白。
  - `modelId`（必填）：模型名，如 `deepseek-chat`。
  - `supportsVision`：是否支持图片输入，默认 `false`。
- `amapWebKey`：高德 Web 服务 Key。字段**缺失或为 null** → 导入时保留本机原 Key；`""` → 清除本机 Key；非空 → 更新。
- 校验错误会标明第几个模型和字段（例如「第 2 个模型：Base URL 远程地址必须使用 HTTPS…」），校验失败不会改动现有配置。
- 安全：导出的 JSON **包含明文 API Key 与高德 Key**，请勿分享或提交到公开位置；导入文件读取上限 64KB。

---

## 4. 语音交互与设备指令

### 一次典型对话

1. 说「你好小助手」→ 轻提示音；浮窗出现「正在聆听…」
2. 若 0.8s 内没有继续说话 → 播报人设唤醒回应（「我在呢，请说」）→ 继续聆听；若一口气说「你好小助手，北京明天天气怎么样」→ 预卷回填、剥离唤醒词前缀，直接识别提问
3. 停顿约 1.2s 后进入「正在识别…」（整句离线解码，约 0.5–2s）→「正在思考…」→「正在回答…」逐句播报（浮窗显示你说/助手流式文本）
4. 播报结束自动进入连续聆听（默认 10s）；沉默超时或「退出/再见」回到待唤醒，浮窗隐藏

### 设备指令示例

- 「你好小助手，来一首周杰伦的歌」「暂停」「下一首」「停止播放」
- 「你好小助手，导航去宽窄巷子，途经天府广场和春熙路」
- 「你好小助手，先去天府广场，再去春熙路，最后到宽窄巷子」
- 「你好小助手，导航去人民公园」（优先当前所在城市）

### 唤醒词更换

语音页「唤醒词：xxx」胶囊或 设置 → 语音助手 → 管理唤醒词：2–6 个汉字 → 校验拼音词元（多音字可切换）→ 保存并设为当前，立即生效。

---

## 5. 技术架构

```
UI (Compose Material 3) ── VoiceViewModel / ChatViewModel / SettingsViewModel
      │
      ├── VoiceAssistantService（麦克风+可选 location 前台服务；常驻通知；WakeLock；VoiceOverlayController）
      │        └── VoiceSessionController（audioExecutor 单线程状态机 + 后台 ASR 解码/唤醒确认）
      │               ├── AudioCapture（VOICE_COMMUNICATION + AEC）/ AudioFocusHelper（MAY_DUCK）
      │               ├── SherpaWakeWordEngine（离线 KWS；正常/媒体两档灵敏度）
      │               ├── VadSegmenter（Silero VAD 0.4/0.68 + 能量门限）+ SherpaAsrEngine（FireRed 离线整句，snapshot/decodeSamples）
      │               ├── SentenceChunker + SpeechTextCleaner + SpeechSynthesizer（系统 TTS，逐句韵律、单句容错、句序号回调）
      │               ├── WakeMediaPolicy（唤醒确认/参数）
      │               └── ChatRepository.startNewSession()（每次唤醒替换唯一会话）
      │
      ├── ChatRepository（单会话、纯内存）
      │        ├── ChatSessionStore / OpenAiClient / WeatherService / PersonaPromptComposer / recordLocalExchange
      │        └── extractDeviceCommand()：语音设备指令 JSON 抽取（临时消息，不写入历史）
      │
      ├── device/
      │        ├── DeviceCommand / DeviceCommandParser（本地规则/候选门控/简单控制直达）
      │        ├── DeviceCommandJson（提示词与解析）
      │        ├── DeviceActionService（执行与确认语/延后调起）
      │        ├── MusicAppController + MusicDeepLink（三款音乐 App）
      │        └── AmapNavigator（/v3/ip 城市解析缓存、place/text + geocode/geo、URI 构造）
      │
      ├── voice/wake/WakeMediaPolicy、voice/overlay/VoiceOverlayPolicy + VoiceOverlayController
      └── ui/components/OverlayPermission（浮窗权限状态/跳转）
```

### 关键行为

- **单会话并发**：`ChatRepository` 只允许一个活动生成；新会话取消旧生成并清空 activeStreams；迟到回调按会话 id 丢弃
- **全双工打断**：`BargeInGate` 维护 256ms 预卷与候选帧；THINKING 连续人声约 224ms 触发，SPEAKING 约 500ms 并叠加能量门限（0.006）；触发时保存「当前句及之后句子 + endAfterSpeech/postSpeechAction + 唤醒回应/提示标志」，取消 LLM/TTS、写入候选音频并进入聆听；解码为空或 `EchoTextGuard` 判为回声 → 续播剩余句子；真实新问题进入新一轮
- **识别期间续说**：`finalizeUtterance` 用 `engine.snapshot()` 取音频快照并后台 `decodeSamples`；RECOGNIZING 期间仍喂 VAD/能量检测，连续 3 帧人声则失效旧解码、把快照+新帧重新作为同一句继续聆听
- **媒体唤醒确认**：IDLE 检测 `isMusicActive` 切 KWS 灵敏度；命中后快照候选用 `decodeSamples`（独立解码锁）确认，成功才回填整段音频唤醒，失败冷却 1.5s
- **流式 SSE / 历史窗口 / 天气失败 / FGS**：沿用 1.0.2 行为（最近 20 条、不发送 reasoning、天气失败交给模型引导、location FGS 回退 mic-only）

---

## 6. 工程结构

```
app/src/main/java/com/example/aiassistant/
  App.kt / AppContainer.kt / MainActivity.kt
  data/remote/       OpenAiClient、SseParser、ChatRequestBuilder
  data/settings/     SettingsRepository（DataStore + Keystore）
  data/repository/   ChatSessionStore、ChatRepository、AttachmentStore、ExportFormatter/ExportManager
  domain/model/      AppSettings/ChatMessage/ModelProfile/PromptTemplate/WakeWord 等
  weather/           WeatherModels、WeatherIntentParser、OpenMeteoClient、LocationProvider、
                     WeatherContextFormatter、WeatherService
  device/            DeviceCommand、DeviceCommandParser、DeviceCommandJson、DeviceActionService、
                     MusicAppController、AmapNavigator
  voice/             VoiceSessionController、VoiceSessionRules、VoiceSelfCheck、VoiceAssistantService
    asr/ audio/ kws/ tts/ model/ wake/ overlay/
  ui/                VoiceViewModel / ChatViewModel / SettingsViewModel / AppViewModelFactory / AppRoot
    voice/ chat/ settings/ components/ theme/
app/src/main/assets/speech/   内置 KWS、VAD、自检 WAV（四川话样例）、NOTICE
app/libs/sherpa-onnx-2.0.4.aar
app/src/test/                 JVM 单元/集成测试（191 项）
```

不再包含 Room。依赖：Kotlin 2.0.21、AGP 8.7.3、Compose BOM 2024.12.01、OkHttp 4.12.0、DataStore 1.1.1、Coil 2.7.0、Markwon 4.6.2、pinyin4j 2.5.1、sherpa-onnx 2.0.4。

---

## 7. 从源码构建

环境：JDK 17、Android SDK（platforms;android-35、build-tools;35.0.0、platform-tools）；自带 Gradle Wrapper 8.9。

```bash
set JAVA_HOME=D:\devtools\jdk17\jdk-17.0.21.1+2
gradlew.bat testDebugUnitTest lintDebug assembleDebug
```

`local.properties`：`sdk.dir=D\:\\devtools\\android-sdk`。中文路径下可编译，但测试工作进程可能 `ClassNotFoundException`，建议同步到纯英文路径（如 `D:\test\ai-assistant-build`）运行测试/打包。

---

## 8. 测试与验证结果

### 8.1 JVM 单元/集成测试（全部通过，共 218 项）

在 `gradlew.bat testDebugUnitTest` 下通过；`lintDebug` 0 errors（9 条非阻断警告，含 Android 11+ 所有文件访问权限的 ScopedStorage 提示）。

| 测试类 | 覆盖内容 |
| --- | --- |
| `AppConfigFileTest` | 多模型配置文件导出/解析往返、默认模型按 name/id 匹配与歧义回退、空模板、BOM/未知字段、HTTP 仅 localhost、逐项校验错误定位（第 N 个模型/字段）、`amapWebKey` 缺失/空/有值语义、`buildProfiles` 保留 id 与去重、密钥掩码 |
| `ImportFileFilterTest` | 配置/模型扩展名过滤（大小写、隐藏/非法名）、压缩包后缀归一化、文件头识别（bz2/zip/gzip）、file:// 路径文件名回退、内置目录浏览器排序/过滤/错误处理 |
| `ArchiveExtractorTest` | zip/tar.bz2 路径穿越拦截、`extractSelected` 只保留接受的文件并扁平化/去重/防穿越、压缩格式名/文件头识别；设置 `ASR_MODEL_ARCHIVE` 时用真实 FireRed 520MB 压缩包验证选择性解压（模型 >500MB、tokens ≥10KB、无 test_wavs） |
| `VoiceSessionRulesTest` | 退出指令（含语气词）、端点静音 1.2s、最长 30s、能量/峰值/RMS、超时延后规则、识别期间续说阈值、状态文案（含 RECOGNIZING/SPEAKING notice/唤醒宽限） |
| `BargeInGateTest` | THINKING 224ms 触发、SPEAKING 500ms、静音 TTS 回退、pre-roll 完整、抖动容错、重置 |
| `EmotionSupportTest` | 六类情绪与 CRISIS、否定处理、标点强度、共情/安全提示、三套人设与唤醒回应、提示词拼装顺序、韵律倍率与 clamp、回声校验 |
| `DeviceCommandParserTest` | 指令候选门控、简单控制直达、本地点歌/单目的地/多途经点（途经/先…再…最后/从…经…到…/和平路不被误拆）、出行方式 |
| `DeviceCommandJsonTest` | 模型 JSON 解析（代码块、none、字段缺失/非法→Unavailable、途经点去重/上限 5、mode 映射）、提示词 schema |
| `AmapUriBuilderTest` | 单目的地/多途经点 `vian/vialons/vialats/vianames` 顺序、起点、`|` 分隔、URL 编码、出行方式 `t` |
| `AmapGeocoderTest` / `AmapCityResolverTest`（MockWebServer） | place/text 命中、geocode 回退、无效 Key 不重试、配额/无结果/网络错误、Key 空白；`/v3/ip` 城市/直辖市回退/缓存 30 分钟/换 key、`city` 参数仅传给 place/text 与 geocode（不传 citylimit，无 city 时不带） |
| `MusicDeepLinkTest` | 三款 App 包名/搜索 URI 编码、QQ JSON 转义、网易云/汽水候选、媒体键映射 |
| `WakeMediaPolicyTest` | 正常/媒体 tuning、唤醒词确认（完整/去「你好」核心词/归一化/否定例）、缓冲/冷却常量 |
| `VoiceOverlayPolicyTest` | 各阶段显隐、开关/权限/服务门控、通知回退、Markdown 清理与末尾截断、空文本隐藏 |
| 其余（Weather/OpenMeteo/OpenAiClient/SSE/SentenceChunker/WakeWord/ArchiveExtractor/Export/SessionStore/WavFile） | 同 1.0.2，全部通过 |

### 8.2 桌面 sherpa-onnx 验证（与 App 相同配置）

- KWS：合成「你好小助手」/「你好小助手，打开…」正确触发
- FireRedASR2 CTC：`3-sichuan.wav`、`0.wav`、`4-tianjin.wav`、`5-henan.wav` 及合成普通话点歌/提问 WAV 均正确转写；`ProbeFireRed` 加载约 1.2s、解码 7.8s 四川话约 1.4s
- VAD：静音/长静音不误报，语音帧正常检出

### 8.3 真机验证（OPPO PHV110，Android 15，arm64-v8a）

已实测：
- **解压失败修复（1.0.6）**：JVM 实测真实 `sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2`（520MB）经 `extractSelected` 直接流式解压到 staging 成功，只得到 `model.int8.onnx`/`model.onnx`（>500MB）与 `tokens.txt`，不产生 test_wavs 等多余文件；staging 位于 `filesDir/speech/` 同文件系统内替换；OPPO 手机与银河 OS 真机上的完整大模型解压在本次修改后未重新点选实测（用户如仍失败可根据 Snackbar 中的具体错误定位）
- **车机导入修复（1.0.5）**：代码审查确认配置导入/模型导入/导出/图片选择全部 SAF 启动点均已捕获异常；OPPO 手机实测「内置选择」打开内置文件选择器（未授予所有文件访问权限时提示授权、仍可读取 App 专属导入目录），列出测试配置 `test-config.json` / `not-config.txt`，点选后通过 `file://` 成功读取并弹出「确认导入配置」；原有系统选择器入口未改动。模型「内置选择」的同一对话框与 `file://` 模型导入、导出本地回退由单测/代码路径覆盖，未逐一真机点选；银河 OS 真机待用户安装 1.0.5 验证（本机无车机）
- **配置文件（1.0.4）**：设置页顶部「配置文件」卡片（仅导出文件/导入文件，无 App 内编辑）；导出 `ai-assistant-config.json`（400 字节，含全部模型 id/名称/Base URL/明文 API Key/模型名/视觉、`defaultModel`、`amapWebKey`）；导入 3 模型测试文件（其中 2 套新增、本地 http://localhost 允许、不含 `amapWebKey`）→ 确认对话框逐个展示模型、默认/视觉标记、掩码 Key、高德 Key「保持不变」→ 确认后替换为 3 个模型、默认模型切换为文件指定项、高德 Key 保留；导入非法文件（第 2 个模型 http 远程地址）→ Snackbar 精确提示「导入失败：第 2 个模型：Base URL 远程地址必须使用 HTTPS（仅 localhost / 10.0.2.2 允许 HTTP）」且现有配置不变；导入导出备份 → 恢复为原始 1 个模型与原始高德 Key；真机导出配置已存桌面
- **Snackbar 修复**：消息置空不再取消正在显示的 Snackbar，导入错误/成功等提示正常可见
- **模型升级**：安装 1.0.3 后旧 2023 模型提示「检测到旧版识别模型（不兼容）」；推入 FireRed 模型后设置显示已加载；语音自检用四川话样例识别出「自己就是在那个在那个就是在情节里面就是感觉演的特别好就是好像很真实一样你知道吧」，唤醒词与 TTS 自检通过；加载后进程 PSS 约 1.0GB
- **唤醒应答/一句式**：仅唤醒时日志/状态显示进入「我在呢，请说」并在播报结束后聆听；一口气提问时跳过回应直接识别（预卷+剥离唤醒词前缀）；静音 1.2s 端点实测生效
- **顶部浮窗**：ColorOS 授权流程（设置 → 语音助手 → 顶部浮窗 → 去系统授权 → 系统悬浮窗页搜索「AI 语音助手」并允许）；在桌面唤醒时顶部状态栏下方显示深色圆角浮窗（状态色点 +「正在思考…」+「你说 / 北天天气怎么样」），不遮挡状态栏、外部触摸穿透；会话超时回待唤醒后浮窗自动消失
- **全双工打断**：播报中点歌/提问外部音频注入，约 0.8s 触发打断（`bargeIn phase=SPEAKING`），停播并识别新问题（9 字完整转写）进入新一轮；此前误打断时回声校验/续播逻辑已加入
- **语音点歌**：语音「来首周杰伦的歌」→ 模型解析为 `MusicPlay(周杰伦)` → 设备执行；本机最初未安装三款音乐 App 时播报安装引导并记录本地对话；安装 QQ音乐后触发系统「想要打开 QQ音乐」确认弹窗（ColorOS 首次跨应用启动询问，可勾选始终允许），确认后成功打开 QQ音乐
- **高德多途经点 + 优先所在城市**：语音「导航去宽窄巷子，途经天府广场和春熙路」→ 模型抽取 Navigate → 经用户已配置的高德 Web 服务 Key 并行解析地点（4 个地点约 3.9s，含 `/v3/ip` 城市缓存）→ 播报确认后调起高德，高德路线页显示「我的位置 → 经2地：天府广场、… → 宽窄巷子景区」；「导航去人民公园」→ 解析为当前城市（成都）本地人民公园并生成路线，验证城市优先生效
- **其他音频下唤醒**：手机扬声器播放 60s 音乐测试音频时，`wakeTuning media=true`，电脑扬声器注入唤醒词 → KWS 命中 → `wakeVerify` 离线确认通过（len=5 confirmed=true）→ 进入会话并识别；安静环境仍走单段 KWS
- **压低媒体音量（duck）**：`dumpsys audio` 焦点栈显示本应用 `GAIN_TRANSIENT_MAY_DUCK`（USAGE_ASSISTANT），QQ音乐焦点 `GAIN` 收到 `LOSS_TRANSIENT_CAN_DUCK`（`Notify on duck: true`），声音路由 `Active communication device: speaker`；测试播报/自检也请求 duck 焦点
- **扬声器路由**：连接 `MODE_IN_COMMUNICATION` 时 `Active communication device` 为 speaker，解决“不是扬声器播放”问题
- 单会话不落库、OpenCode Go 会话头、天气（北京明天天气）与旧版一致

尚未真机人工验收 / 受限项：
- 三款音乐 App 的深链搜索在本机只验证了 QQ音乐安装后的跨应用启动（首次进入 QQ音乐隐私页），网易云/汽水未安装未实测；汽水音乐无公开搜索深链时回退主界面
- 真正“AI 播报中外部人声打断 + 误打断续播（回声/空文本路径）”：真机已验证播报中打断成功；误打断续播路径主要由逻辑/回声校验覆盖，未构造真实回声复现
- 30s 超长连续说话、1.2s 停顿/续说、单句 TTS 失败跳过等边界主要靠规则/单测与日志覆盖，未逐一人工实测
- 锁屏悬浮窗：依赖系统对 `FLAG_SHOW_WHEN_LOCKED` 悬浮窗的支持，ColorOS 可能受「锁屏显示/悬浮窗」额外开关限制
- 其他音频下唤醒在超大音量/强噪声/歌词与唤醒词重合时可能漏唤醒或误唤醒；本机测试音乐为非标准播放器（不响应 duck），实际音乐 App 会响应焦点回调降低自身音量

---

## 9. 已知限制

- **其他音频下唤醒**：依赖设备 AEC + 灵敏 KWS + ASR 确认；超大音量/强噪声/歌词重合仍可能失败；不做云端唤醒。IDLE 普通模式下若个别机型硬件 AEC 对其他 App 外放抑制不足，识别准确率会下降（当前真机对测试音频可正常唤醒与识别）
- **压低媒体音量**：使用 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，由系统与播放 App 决定实际压低幅度；不响应 `CAN_DUCK` 的播放器或自带音量管理的 App 可能压低不明显；不直接修改系统音量设置（因系统 TTS 与媒体共用 STREAM_MUSIC，直接调低会同时压低助手播报）
- **顶部浮窗**：需 `SYSTEM_ALERT_WINDOW` 特殊权限；部分 ROM 可能还需允许悬浮窗/锁屏显示；只展示当前会话文本，回待唤醒即隐藏；不显示历史长对话
- **离线识别模型**：FireRedASR2 CTC int8 约 740MB、加载约数秒、需较高内存（实测 PSS 约 1GB），低内存机型可能被系统回收；整句识别说完后 0.5–2s 出结果且无实时字幕；只验收普通话与四川话，其他方言/英语不保证
- **模型导入解压（1.0.6）**：解压安装至少需要约 850MB 可用空间（只解出 model+tokens 到 App 数据目录）；压缩包本身仍保留在原位置，需要车机/U 盘能放下约 520MB 压缩包；纯 Java BZip2 解压较慢（PC 上真实 520MB FireRed 包选择性解压约 1 分 19 秒，车机可能数分钟），导入期间请保持 App 在前台/屏幕常亮避免系统杀进程；若可用空间不足会明确提示当前剩余 MB
- **车机/无系统文件选择器**：系统选择器启动失败会自动切换内置文件选择；Android 11+ 读取公共下载目录/U 盘需授予「所有文件访问权限」，若车机设置页无法授权，可把文件放入 App 专属导入目录（`Android/data/com.example.aiassistant/files/Download`，无需权限）；Android 10 及以下使用 `READ_EXTERNAL_STORAGE`；`ACTION_GET_CONTENT` 回退仅对实现了对应 Intent 的文件管理器有效；内置选择器不支持搜索/排序/多选
- **聆听时长**：单句最长 30s（防无限占用）；超过 30s 连续独白仍会截断；短暂停顿 ≤1.2s 不会结束，识别期间继续说话会合并
- **音乐 App 深链**：随版本可能变化，失败回退打开主界面并提示手动搜索；媒体按键控制当前活跃媒体会话，部分 App 后台可能不响应；汽水音乐无公开搜索深链时仅打开主界面
- **高德导航**：仅调起高德地图 App 路线规划/导航（不自带地图/应用内导航 SDK）；依赖高德 Web 服务 Key 与已安装高德地图；`/v3/ip` 城市判断受网络出口影响（失败退回无偏置解析）；多途经点仅按驾车规划，最多 5 个
- **情感对话**：情绪判断仅基于文字关键词+规则，不做声音情绪识别，可能不准；共情/安全提示不构成心理诊断或治疗建议；语音感情仅通过系统 TTS 语速/音高变化，效果取决于手机语音引擎；CRISIS 仅做安全引导
- **实时天气 / GPS / 单会话 / 后台常驻 / 发布级别**：同 1.0.2（天气需联网和模型；Open-Meteo 网格精度有限；室内 GPS 易超时；App 重启清空聊天；debug 签名仅自用；仅 arm64-v8a）
- **配置文件**：只包含全部模型配置与高德 Key（JSON 明文，含密钥）；不含聊天记录/其他设置；导入为全量替换模型配置，不追加合并；不提供云同步/二维码；文件读取上限 64KB
- **不包含**：云端实时语音/情感 TTS、多说话人分离、应用内音乐播放器、高德内置导航界面

---

## 10. 隐私与安全

- 无自建后端、无统计/广告 SDK、无内置 API Key
- **聊天内容不落库**：当前会话仅内存；App 重启/新对话即清空；升级清理旧 Room 库与图片；仅设置、模型配置、唤醒词、ASR 模型、音乐/高德配置持久化
- 原始音频仅在内存处理，不保存、不上传；唤醒词与 ASR 完全离线
- **其他音频唤醒确认**：候选音频仅在本机用离线 FireRed 模型解码确认，不上传
- 设备指令：语音指令与本地确认语写入内存会话；模型抽取设备指令使用临时 system/user 消息（不写入历史）；点歌/导航地点名会发送给所选高德 Web 服务（restapi.amap.com）解析坐标，坐标仅用于构造高德 App URI，不保存；不向大模型发送坐标
- 天气：仅获取 GPS 坐标发送 Open-Meteo（不发给大模型）；坐标不保存；不持续定位/后台定位
- 高德 Key 与 API Key 使用 Android Keystore AES-GCM 加密；界面不显示明文（高德 Key 弹窗可编辑）；日志不打印 Key/Authorization/用户文本（VoiceCtrl 调试日志仅 BuildConfig.DEBUG 输出阶段/长度/原因，不含文本内容）
- **配置文件的明文密钥**：仅在用户主动执行「导出文件」时，全部模型 API Key 与高德 Key 会以明文写入该 JSON；请求导入确认时密钥以掩码展示；请妥善保管导出的文件，使用后可在系统文件管理器中删除
- 权限：`INTERNET`、`RECORD_AUDIO`、`MODIFY_AUDIO_SETTINGS`、`ACCESS_FINE_LOCATION`、`ACCESS_COARSE_LOCATION`、`POST_NOTIFICATIONS`、`FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_MICROPHONE`、`FOREGROUND_SERVICE_LOCATION`、`WAKE_LOCK`、`SYSTEM_ALERT_WINDOW`（特殊权限，可在设置关闭浮窗）；`<queries>` 声明高德与三款音乐 App 用于检测/调起
- 悬浮窗权限通过系统「显示在其他应用上层」授予，可随时在系统设置撤销；关闭浮窗开关后不显示

---

## 11. 第三方组件与许可

| 组件 | 用途 | 许可 |
| --- | --- | --- |
| sherpa-onnx 2.0.4 | 本地 KWS / VAD / 离线 ASR 引擎与 Kotlin API | Apache-2.0 |
| sherpa-onnx-kws-zipformer-wenetspeech-3.3M-2024-01-01 | 随 APK 打包的中文离线唤醒模型 | Apache-2.0 |
| silero_vad.onnx | 随 APK 打包的 VAD | MIT |
| sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25 | 按需下载/导入的普通话+四川话离线识别模型（520MB 包 / 740MB 模型，SHA-256 `1da8b737…c83274`） | Apache-2.0（模型 README 标注） |
| 高德 Web 服务 / 高德地图 URI API | 地点解析与多途经点导航调起 | 高德开放平台服务条款（用户自备 Key） |
| QQ音乐 / 网易云音乐 / 汽水音乐 Deep Link | 语音点歌调起 | 各 App 自有条款（非官方公开接口，随版本可能变化） |
| Open-Meteo | 实时天气与 7 天预报 | 数据 CC BY 4.0 |
| pinyin4j 2.5.1 / Markwon 4.6.2 / OkHttp 4.12.0 / kotlinx.serialization / coroutines / Coil / AndroidX / Compose / DataStore / Commons Compress 1.27.1 / XZ 1.10 | 拼音、Markdown、网络、序列化、UI、存储、解压 | 各自开源许可 |

模型来源：KWS <https://github.com/k2-fsa/sherpa-onnx/releases/tag/kws-models>；ASR <https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models>；VAD 同 sherpa-onnx assets；天气 <https://open-meteo.com/>。公开或商业分发前请复核各模型、数据源、App 深链与服务条款。

---

## 12. 交付物与排错

- 完整工程源码（本目录）
- `dist/ai-voice-assistant-debug.apk` — 可安装 debug APK（`arm64-v8a`，版本 1.0.6）；桌面同步 `ai-voice-assistant-1.0.6-debug.apk`
- 本 README 与 `app/src/main/assets/speech/NOTICE.txt`

| 现象 | 处理 |
| --- | --- |
| 车机（吉利银河 OS 等）点导入/导出/图片选择闪退 | 1.0.5 已修复：不再因缺少系统文件选择器闪退，自动回退内置选择器；配置/模型卡片可直接点「内置选择」。Android 11+ 点「授予所有文件访问」读取下载目录/U 盘；无法授权时把文件放到 `Android/data/com.example.aiassistant/files/Download` 后在「App 导入目录」选择 |
| 车机模型导入提示压缩包格式错误 | 确认选择的是 `.zip/.tar.bz2/.tar.gz` 压缩包；1.0.5+ 支持无文件名/无扩展名的文件按文件头识别格式 |
| 模型导入提示「解压失败 / 存储空间不足 / 模型文件不完整」 | 确认安装的是 1.0.6+（设置 → 数据与关于查看版本）；1.0.6 只需约 850MB 可用空间且直接报告具体原因/可用空间/实际模型大小；清理空间、确认压缩包完整未截断（官方包 520,516,278 字节）后重试；解压需数分钟，请保持 App 前台 |
| 提示「旧版识别模型」 | 设置/语音页重新下载约 740MB 新模型，或电脑下载 `sherpa-onnx-fire-red-asr2-ctc-zh_en-int8-2026-02-25.tar.bz2` 用「从本地导入」 |
| 唤醒没反应 | 确认常驻通知仍在、电池白名单/自启动；重启后先打开一次 App；正在播放音乐时确认设置中唤醒词清晰；换更清晰的 2–5 字唤醒词 |
| 说话中提前结束 | 已放宽为 1.2s 停顿/30s 上限并支持识别期间续说；若仍提前，可在设置调大连续聆听等待或检查环境噪声 |
| 播报不完整 | 误打断时已自动续播；可关闭全双工确认是否环境噪声触发；单句 TTS 失败会自动跳过继续 |
| 其他音频播放时唤醒不到 | 减小音乐音量/靠近手机；确认媒体音量未静音；本机硬件 AEC 与系统版本相关 |
| 媒体音量没有明显降低 | duck 取决于系统与播放 App；部分 App 不响应 `CAN_DUCK`；本应用不直接改系统音量 |
| 唤醒后浮窗不显示 | 设置 → 语音助手 → 顶部浮窗确认开关开启并点「去系统授权」允许「显示在其他应用上层」（ColorOS 悬浮窗列表搜索本应用）；锁屏显示还受系统锁屏悬浮窗策略限制 |
| 点歌没有打开对应 App | 安装对应音乐 App 并在 设置 → 音乐与导航 选择；首次跨应用启动按提示允许；深链失效时会打开主界面请手动搜索 |
| 导航提示要 Key / Key 无效 / 找不到地点 | 设置 → 音乐与导航 填写高德开放平台 **Web 服务** Key；说完整地名或加城市名；确认已安装高德地图 |
| 查天气提示要精确位置/城市名 | 设置 → 天气与位置 授权精确位置（系统弹窗选精确），或直接说「北京天气」 |
| 测试连接 401 / 404 / `missing_session_id` | 检查 Key/Base URL/模型名；OpenCode Go 用 `https://opencode.ai/inference/go/openai/v1` 且需 1.0.1+ |
| 找不到历史聊天 | 设计如此：每次唤醒/新对话/重启清空，仅可导出当前会话 Markdown |
| 想临时省电 | 语音页关闭「语音唤醒」停止前台服务；关闭顶部浮窗开关 |
