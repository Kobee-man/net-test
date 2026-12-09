package edu.mailpractice;

import java.util.*;

/**
 * Fixed catalog of OpenAI-compatible chat providers.
 *
 * <p>Base URLs live on the server only: a user-supplied URL would turn the backend into an SSRF proxy.
 * Users choose a provider, optionally adjust the model name, and paste their own key. The key belongs to
 * the user, is stored encrypted, and is only decrypted for that user's own analysis call.
 */
public final class AiProviders {
    private AiProviders() {}

    public record Provider(String id, String label, String baseUrl, String defaultModel,
                           String keyUrl, String keySteps) {}

    private static final List<Provider> ALL = List.of(
        new Provider("deepseek", "DeepSeek 深度求索", "https://api.deepseek.com", "deepseek-chat",
            "https://platform.deepseek.com/api_keys",
            "登录 platform.deepseek.com，在 API Keys 页面创建密钥（sk- 开头），复制后粘贴到上方。"),
        new Provider("moonshot", "月之暗面 Kimi", "https://api.moonshot.cn/v1", "moonshot-v1-8k",
            "https://platform.moonshot.cn/console/api-keys",
            "登录 platform.moonshot.cn，进入 API Key 管理新建密钥；模型名可填 moonshot-v1-8k。"),
        new Provider("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash",
            "https://open.bigmodel.cn/usercenter/apikeys",
            "登录 open.bigmodel.cn，在 API Keys 页面创建密钥；模型名可填 glm-4-flash。"),
        new Provider("dashscope", "阿里云百炼 · 通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus",
            "https://bailian.console.aliyun.com/",
            "登录阿里云百炼控制台，在“API-KEY 管理”创建密钥；模型名可填 qwen-plus。"),
        new Provider("siliconflow", "硅基流动 SiliconFlow", "https://api.siliconflow.cn/v1", "deepseek-ai/DeepSeek-V3",
            "https://cloud.siliconflow.cn/account/ak",
            "注册 cloud.siliconflow.cn，在“API 密钥”页面新建；模型名可填 deepseek-ai/DeepSeek-V3。"),
        new Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini",
            "https://openrouter.ai/keys",
            "注册 openrouter.ai 并充值，在 Keys 页面创建密钥；模型名按平台模型目录填写。"),
        new Provider("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini",
            "https://platform.openai.com/api-keys",
            "登录 OpenAI 平台创建密钥；需要可访问 api.openai.com 的网络环境。")
    );

    public static List<Provider> all() { return ALL; }

    public static Provider byId(String id) {
        if (id == null) throw ApiError.bad("请选择 AI 平台");
        return ALL.stream().filter(provider -> provider.id().equals(id.strip().toLowerCase(Locale.ROOT)))
            .findFirst().orElseThrow(() -> ApiError.bad("不支持的 AI 平台，请从列表中选择"));
    }

    public static Provider byIdOrNull(String id) {
        return ALL.stream().filter(provider -> provider.id().equalsIgnoreCase(id)).findFirst().orElse(null);
    }

    /** Safe projection for the UI: no key material, base URL included for transparency. */
    public static List<Map<String, Object>> catalog() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Provider provider : ALL) {
            LinkedHashMap<String, Object> item = new LinkedHashMap<>();
            item.put("id", provider.id());
            item.put("label", provider.label());
            item.put("baseUrl", provider.baseUrl());
            item.put("defaultModel", provider.defaultModel());
            item.put("keyUrl", provider.keyUrl());
            item.put("keySteps", provider.keySteps());
            result.add(item);
        }
        return result;
    }
}
