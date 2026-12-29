package xyz.zcraft.osu.news.config;

public record LlmConfig(
        String endpoint,
        String apiKey,
        String model,
        String promptFile,
        String route
) {
    public LlmConfig {
        if (endpoint != null) endpoint = endpoint.replaceFirst("/+$", "");
        if (route == null || route.isBlank()) {
            route = endpoint != null && endpoint.endsWith("/responses") ? "/responses" : "/chat/completions";
        }
        if (!route.equals("/chat/completions") && !route.equals("/responses")) {
            throw new IllegalArgumentException("llm.route 仅支持 /chat/completions 或 /responses");
        }
    }

    public String requestUrl() {
        return endpoint.replaceFirst("/(chat/completions|responses)$", "") + route;
    }
}
