package xyz.zcraft.osu.news.config;

public record AppConfig(
        LlmConfig llm,
        TargetConfig target,
        OsuConfig osu,
        String bridgePath,
        String braveSearchApiKey,
        String osuBaseUrl,
        String braveSearchUrl,
        String timeZone,
        ProxyConfig proxy
) {
    public AppConfig {
        if (proxy == null) proxy = new ProxyConfig(null, null, null);
    }
}
