# Evernight

Evernight 为 AI 狼人杀和原星观测台提供 Java 共享库。两个模块独立版本化，可按需引入。Maven 的 groupId 为 `moe.pentyum.evernight.agent`。

| Maven 模块 | 当前版本 | 功能 |
| --- | --- | --- |
| [`evernight-server`](docs/evernight-server.md) | `0.2.0` | 对局与观战接口、SSE 事件、规则配置、客户端下载和模型识别 |
| [`evernight-video`](docs/evernight-video.md) | `0.2.4` | 语音合成、音色和模型视觉形象管理、媒体命令、JSON 清单和配音时间轴 |

## 本地构建

准备 JDK 21 或更高版本、Maven、Node.js 和 FFmpeg。媒体测试需要能从 PATH 执行 `node` 和 `ffmpeg`。下面两条命令在仓库根目录运行。

```sh
mvn clean verify
node --test evernight-video/src/test/js/speech-cues.test.cjs
```

两个 JAR 分别生成在 `evernight-server/target/` 和 `evernight-video/target/`。首次从源码接入时，克隆本仓库，在根目录运行 `mvn install`，再构建使用这两个库的应用。只需媒体库时，可运行 `mvn -pl evernight-video install`。升级时请核对应用 POM 指定的模块版本。

## 应用接入

在应用的 `pom.xml` 中声明所需依赖。

```xml
<dependency>
    <groupId>moe.pentyum.evernight.agent</groupId>
    <artifactId>evernight-server</artifactId>
    <version>0.2.0</version>
</dependency>
<dependency>
    <groupId>moe.pentyum.evernight.agent</groupId>
    <artifactId>evernight-video</artifactId>
    <version>0.2.4</version>
</dependency>
```

## 源码与许可证

两个模块从狼人杀仓库迁入。迁入的提交保留原作者、时间和 `Source-commit`，可据此追溯原始改动。项目采用 [GPL-3.0-only](LICENSE)。
