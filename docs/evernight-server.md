# evernight-server 接入指南

`evernight-server` 提供对局生命周期、规则快照、观战流和客户端下载接口。Java 类型均在 `moe.pentyum.evernight.agent.interaction` 包中。依赖坐标与安装步骤见[仓库首页](../README.md)。

## 开局规则

在应用启动时建立 `RuleSchema`，开局时用 `snapshot(input)` 解析该局配置。示例中，回放功能关闭时，依赖它的提示开关也应停用。

```java
import java.util.List;
import java.util.Map;
import moe.pentyum.evernight.agent.interaction.RuleSchema;

class RulesExample {
    public static void main(String[] args) {
        var schema = new RuleSchema<Boolean>(List.of(
                RuleSchema.Field.flag("replay", true),
                RuleSchema.Field.flag("hints", true, "replay", "showHints")));
        var first = schema.snapshot(Map.of("showHints", true));
        var second = first.with("replay", false);
        System.out.println(first.enabled("hints"));  // true
        System.out.println(second.enabled("hints")); // false
    }
}
```

- `flag` 声明布尔开关，可附加上级开关和旧键名。`choice(key, defaultValue, choices)` 声明枚举选项。缺省值须在选项内。收到未列入选项的值时，`snapshot` 会抛出 `IllegalArgumentException`。
- `values()` 保留解析后的取值，包括当前受上级开关限制的值。`applicable(key)` 检查整条依赖链，`enabled(key)` 同时要求该字段值为 `true`。应用可据此决定是否显示或执行对应功能。
- `with(key, value)` 返回新快照。上例中的第一局继续使用 `first`，后续修改不会改变它的配置。

## 对局和观战

| 接口 | 应用如何接入 |
| --- | --- |
| `Match` | 实现 `id()` 和 `closed()`。在要求对局仍开放的入口调用 `requireOpen(...)`，由应用提供关闭时抛出的异常。 |
| `GodView<S,E>` | 在同一读事务或游戏锁内取得状态与有序事件，再构造 `GodView.Snapshot<>(state, events)`。快照复制事件列表，状态对象及事件内容的一致性由调用方保证。 |
| `SpectatorStream<K>` | 使用 Spring MVC 的应用提供 `SseEmitter` 工厂，构造时设置每连接的队列容量、总连接数和心跳间隔（毫秒，0 关闭心跳）。按对局或运行 ID 选择 `K`。 |

观战入口先校验观众身份并生成其有权查看的投影，再用 `connect(key, authorized, hello, greeting)` 建立订阅。`authorized` 会在发送期间再次检查。用 `send(key, name, data, last)` 向同一键的观众分发事件，`last=true` 在发出该事件后结束连接。队列填满时该慢连接会断开。应用结束时调用 `close()` 释放所有连接。使用 SSE 的应用需自行引入 Spring MVC。

## 客户端分发和身份工具

用 `ClientDistribution.Asset` 注册可下载的公开文件名、内容类型和字节读取函数。`manifest()` 按注册顺序返回文件名、字节数及 SHA-256。下载入口用 `find(name)` 查找相应文件。分语言手册或本地覆盖文件可使用 `readTemplate(override, anchor, resource)`，覆盖路径由服务端选择。

`SessionTokens.hex(bytes)` 和 `base64Url(bytes)` 生成随机凭据，应用负责凭据的作用域、有效期和持久化。`AgentModels.identify(model)` 可识别带供应商前缀的模型名，返回模型族的 `key` 和显示名 `label`，未知模型返回 `null`。[接口源码](../evernight-server/src/main/java/moe/pentyum/evernight/agent/interaction)
