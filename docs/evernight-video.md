# evernight-video 接入指南

`evernight-video` 提供配音后端、时间轴和视频封装。应用传入最终朗读文本、音色和画面，决定哪些音频可复用，以及怎样将字幕或标记叠到成片。Maven 坐标和构建步骤见[仓库首页](../README.md)。

## Java 与浏览器接口

| 任务 | 接口与用法 |
| --- | --- |
| 合成 WAV | 在 `moe.pentyum.evernight.agent.media` 包中，`SpeechSynthesizer<R>.synthesize(request)` 返回 RIFF/WAVE 字节。`synthesizeAndStore(request, target)` 可交给应用保存。离线 MeloTTS 使用 `MeloSpeech`。 |
| 接入远程引擎 | `media.tts.SpeechBackends` 根据应用提供的 `TtsConfig`、JSON 映射器、音色和密钥配置创建后端。`provider(id)` 可选择 IndexTTS、Qwen3-TTS、CosyVoice、Breeze-TTS 或火山语音。`TtsProvider.Request` 携带服务地址、音色、朗读文本、时长倍率、配音角色及语言。 |
| 探测服务与管理音色 | `backends.gradio.probe(endpoint)` 按已注册引擎的 `detectionOrder()` 从小到大探测，同优先级按引擎 ID 排序。所有引擎均未识别时，返回 IndexTTS 的探测结果。`backends.voices` 提供 `VoiceLibrary`，可管理参考录音、参考原文和 Qwen3 克隆音色。目录与账号隔离由宿主应用配置。 |
| 浏览器字幕和标记 | Spring Boot 默认静态资源映射下可载入 `/evernight-video/speech-timeline.js`。`SpeechTimeline.wavCues(arrayBuffer, text, offsets)` 返回下文定义的标记时间。`words(buffer)` 读取 WAV 词时间戳，`cuts(...)` 将词与分句对齐，`splitAtPauses(...)` 按停顿估算采样切点。 |
| 拼接成片 | `ReplayEncoder.joinEmbeddedAudio(...)` 拼接自带音轨的片段。`joinNarratedScenes(...)` 为预编码的画面合入单声道 PCM 旁白。两者接收 `BooleanSupplier` 判断任务是否继续。可先写同一文件系统内的临时 MP4，完成后调用 `publish(partial, movie)` 原子替换成品。 |

## 媒体命令

以下示例使用构建产物 `evernight-video/target/evernight-video-0.2.7.jar`。命令中的 `JAR` 代表该文件路径。JSON 清单均为 UTF-8 数组。

| 命令参数 | 输入和用途 |
| --- | --- |
| `narrate MODEL_HOME --manifest speech.json [--speed 1.0]` | 在同一 MeloTTS 模型会话内生成多段 WAV。也可用 `narrate MODEL_HOME TEXT_FILE OUTPUT_WAV` 合成一段。 |
| `tts-manifest ENGINE PRESET ENDPOINT SPEED speech.json` | 调用指定的远程配音后端，用 FFmpeg 把每条结果转为 44.1 kHz、单声道 PCM16 WAV。需要 Maven 运行时依赖。 |
| `speech-cues cues.json times.json` | 通过 PATH 中的 Node.js 读取每段 WAV，计算文本标记出现的时间。 |
| `mux scenes.ffconcat speech.pcm SAMPLE_RATE output.mp4` | 调用 FFmpeg 拼接画面并编码 AAC 音轨。`speech.pcm` 为裸的单声道有符号 16 位小端 PCM，`SAMPLE_RATE` 以 Hz 计。清单可用 `file 'scene-01.mp4'` 引用清单目录下的片段。 |

### 离线旁白

`MODEL_HOME` 应含可运行的 `venv` 和 `vits-melo-tts-zh_en/` 模型目录。使用 `java -jar JAR narrate MODEL_HOME --manifest speech.json`。每条记录在 `text` 与 `text_file` 中选择一个，并指定唯一的输出路径。`text_file` 和 `output` 的相对路径均以清单目录为基准。语速取值为 0.5 至 2，1 为原速。

```json
[
  {"text": "第一段旁白。", "output": "audio/01.wav"},
  {"text_file": "chapter-02.txt", "output": "audio/02.wav"}
]
```

### 预设与缓存

已注册后端可通过 `ownsPreset` 声明专属音色，通用名称回退到 IndexTTS。远程 IndexTTS 的同名预设沿用跨服务共享缓存的约定。相同文本、时长倍率、语言和情感策略可以复用音频，切换服务地址不会强制重新合成。具有不同声音的远程预设请使用不同名称。火山引擎官方预设使用 `volcengine:<voice_id>`，自定义上游预设使用 `volcengine@<endpointId>:<voice_id>`，按上游与模型版本隔离缓存。默认模型立绘按 WebP 文件名发现，厂商名和文件名不一致时用 `evernight-video/portrait-aliases.properties` 指定别名。

### 远程配音清单

`tts-manifest` 接受 `index-tts`、`qwen3-tts`、`cosyvoice`、`breeze-tts` 和 `volcengine`。将 `EVERNIGHT_TTS_DIRECTORY` 设为本次使用的音色与配置目录。火山引擎可通过 `VOLCENGINE_TTS_API_KEY` 传入密钥。`SPEED` 为 0.5 至 2 的语速倍率，传给 Java 后端的时长倍率为其倒数。每项包含 `text` 和 `output`。建议使用绝对输出路径，或先按**进程工作目录**建立输出目录。

```json
[
  {"text": "第一段旁白。", "output": "audio/01.wav"}
]
```

独立运行此命令时需要 Jackson 等运行时依赖。在仓库根目录运行以下命令可准备类路径。执行示例前，把 `PRESET` 和服务地址换成所选服务的值。

```sh
mvn -f evernight-video/pom.xml package dependency:copy-dependencies "-DincludeScope=runtime"
java -cp "evernight-video/target/*:evernight-video/target/dependency/*" moe.pentyum.evernight.agent.media.MediaTool tts-manifest index-tts PRESET http://127.0.0.1:7860 1.0 speech.json
```

Windows 使用相同的参数，将 `-cp` 的值写为 `"evernight-video/target/*;evernight-video/target/dependency/*"`。

### 从朗读文本定位标记

`java -jar JAR speech-cues cues.json times.json` 读取单声道 PCM16 WAV。`wav` 的相对路径以**进程工作目录**为基准。`text` 填写实际送去合成的文本，`offsets` 按 **Unicode 码点**从 0 起计，须严格递增且小于文本长度。例如下列文本中的望远镜占一个码点，三个数字标记从 3、7、10 开始。

```json
[
  {"wav": "audio/01.wav", "text": "🔭看＃7，再看12和7。", "offsets": [3, 7, 10]}
]
```

输出和输入逐项对应。`seconds` 是相对于该段 WAV 开头的秒数，依次对应 `offsets`。下例展示了三个标记分别在第 1、2、3 秒出现时的结果。

```json
[
  {"source": "alignment", "seconds": [1, 2, 3]}
]
```

`alignment` 表示读到了 WAV 的 `LIST/INFO/ICMT` 注释，且其中的 `words` 与朗读文本对齐。每个词包含 `word`、`startTime`、`endTime`（秒）。词时间戳缺失或无法匹配时，结果标为 `estimate`，结合录音停顿和标记在分句内的位置估时。`tts-manifest` 重采样时保留这些注释，后续可以直接对缓存的 WAV 定位标记。[时间轴实现](../evernight-video/src/main/resources/static/evernight-video/speech-timeline.js)

## 模型视觉形象

`VisualIdentityLibrary` 接受应用的媒体数据根目录，在其 `visual-identities/<组 ID>/` 下保存自定义 PNG 和组名。随库提供的默认组包含 16 张全身 WebP。调用 `portraitModel(vendor, model)` 匹配形象，`resolve(group, model)` 选出实际可用的组，`image(ref)` 读取图片。缺少专属立绘时回退到默认组。未匹配的模型返回空值。

应用可通过 `VisualIdentityLibrary(output, additionalModels)` 注册没有内置图片的模型 ID。形象组可单独上传这些模型的 PNG。`catalog().models()` 包含所有可配置 ID，各组的 `models()` 列出该组已有图片的 ID。自定义组和默认组都缺图时，`image(ref).exists()` 返回 `false`。

管理端可通过 `catalog`、`create`、`upload` 和 `remove` 列表、建组、覆盖和恢复立绘。PNG 上限为 8 MB 和 2000 万像素。HTTP 权限、选择形象组的界面与画面排版由使用方提供。


## Qwen3 本地强制对齐

`QwenTtsProvider` 检查 Gradio 配置中是否声明了 `align_timeline`。支持该接口时，共享库先按用户选择的时长倍率调整 WAV，再将最终音频、合成原文和语言（`Chinese` 或 `English`）交给对齐器。接口的第一个返回值为 JSON 对象，`words` 中每项包含 `word`、`startTime` 和 `endTime`，时间单位为秒。共享库将这些标记写进原 WAV 的 `LIST/INFO/ICMT` 注释。转码、分句和引用定位与火山配音共用时间轴读取逻辑。

批量入口 `tts-manifest` 的每条清单记录可用 `"language":"en"` 指定英文朗读和对齐，省略时采用中文。

普通 Qwen3 服务仍可用于配音。对齐接口失败时保留已合成的音频并记录警告，缺少标记的录音走停顿估时。之前缓存的 WAV 保留原有时间信息。

## 火山引擎 3.0 多上游管理

`VolcengineEndpoints` 管理官方默认上游（`https://voice.cn-beijing.volces.com`，固定首位且不可删改）与自定义上游 Base URL 列表（持久化于 `{outputDir}/.settings/volcengine-endpoints.json`）。支持新增、删除、重命名与修改 Base URL，粘贴完整 `/api/v3/...` 路径时自动提取 Base URL。

- **独立凭据与音色目录**：官方默认沿用 `.credentials/volcengine.key`、`volcengine-hidden.txt` 与官方公开目录；自定义上游按 ID 独立存放 `.credentials/volcengine-<id>.key`、`.settings/volcengine-<id>-hidden.txt` 与 `{cacheDir}/volcengine-<id>-speakers.json`，删除上游时同步清理。
- **远端同步与模型探测**：自定义上游通过 `GET {baseUrl}/api/v3/tts/voices` 拉取音色列表，支持 Unicode 音色 ID 与跨语种标记（`*`），并尝试从 `/tts/health` 或 `/health` 自动识别兼容的 `model_id`。
- **鉴权验证与回退**：`VolcengineKeyVerifier` 对官方上游维持 WebSocket `init → ready` 鉴权；对自定义上游优先校验 `/api/v3/tts/voices` 并尝试 WebSocket，若上游仅实现 HTTP 流式接口则自动回退为 `http-voices`，也支持跳过验证保存或保存为免鉴权模式（合成时不发送 `X-Api-Key`）。
- **多上游路由与缓存隔离**：`VolcengineTtsProvider` 聚合所有已就绪上游的可见音色，按 `volcengine:` / `volcengine@<endpointId>:` 路由至对应上游与模型，缓存键按上游前缀、音色 ID、模型 ID 和语速隔离。
