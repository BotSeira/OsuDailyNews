package xyz.zcraft.osu.news.config;

public record ProxyConfig(Server osu, Server llm, Server braveSearch) {
    public record Server(boolean enabled, String host, Integer port) {
        public Server {
            if (enabled && (host == null || host.isBlank() || port == null || port < 1 || port > 65535)) {
                throw new IllegalArgumentException("启用代理时必须填写 host 和 1 至 65535 之间的 port");
            }
        }
    }
}
