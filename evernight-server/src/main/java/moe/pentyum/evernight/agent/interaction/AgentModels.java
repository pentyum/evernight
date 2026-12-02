package moe.pentyum.evernight.agent.interaction;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Match a reported model or a provider-qualified model ID to its family. */
public final class AgentModels {

    public record Vendor(String key, String label) {
    }

    private record Rule(Vendor vendor, Pattern pattern) {
    }

    private static Rule rule(String key, String label, String regex) {
        return new Rule(new Vendor(key, label), Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    private static final List<Rule> RULES = List.of(
            rule("claude", "Claude", "claude|anthropic|\\bopus\\b|\\bsonnet\\b|\\bhaiku\\b|\\bfable\\b"),
            rule("openai", "OpenAI", "\\bgpt|chatgpt|openai|codex|^o[1-9](\\b|-|$)"),
            rule("gemma", "Gemma", "gemma"),
            rule("gemini", "Gemini", "gemini|\\bbard\\b"),
            rule("deepseek", "DeepSeek", "deepseek|深度求索"),
            rule("qwen", "通义千问", "qwen|qvq|\\bqwq\\b|通义|千问|tongyi"),
            rule("kimi", "Kimi", "kimi|moonshot|月之暗面"),
            rule("doubao", "豆包", "doubao|豆包|\\bseed[-\\s]?(\\d|oss)|skylark|bytedance|字节"),
            rule("stepfun", "阶跃星辰", "stepfun|阶跃|\\bstep[-\\s]?\\d"),
            rule("mimo", "Xiaomi MiMo", "mimo|xiaomi|小米"),
            rule("glm", "智谱 GLM", "glm|zhipu|智谱|\\bz\\.ai\\b|codegeex"),
            rule("mistral", "Mistral", "mistral|mixtral|codestral|magistral|devstral|ministral|pixtral"),
            rule("grok", "Grok", "grok|\\bxai\\b|x\\.ai"),
            rule("hunyuan", "腾讯混元", "hunyuan|混元|tencent|腾讯|\\bhy\\d+(?:\\b|_)"),
            rule("minimax", "MiniMax", "minimax|\\babab|海螺|hailuo"),
            rule("meta", "Meta", "\\bmuse\\b|muse[-\\s]|llama|\\bmeta\\b"));

    private AgentModels() {
    }

    /** 识别不出返回 null。 */
    public static Vendor identify(String model) {
        if (model == null || model.isBlank()) {
            return null;
        }
        String[] parts = model.strip().toLowerCase(Locale.ROOT).split("/");
        for (int i = parts.length - 1; i >= 0; i--) {
            for (Rule rule : RULES) {
                if (rule.pattern().matcher(parts[i]).find()) return rule.vendor();
            }
        }
        return null;
    }
}
