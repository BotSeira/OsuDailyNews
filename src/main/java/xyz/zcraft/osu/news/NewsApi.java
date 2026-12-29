package xyz.zcraft.osu.news;

import com.google.gson.*;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import xyz.zcraft.osu.news.config.AppConfig;
import xyz.zcraft.osu.news.config.ProxyConfig;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

class NewsApi {
    private static final Logger LOG = LogManager.getLogger(NewsApi.class);
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final HttpClient DEFAULT_HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final HttpClient osuHttp;
    private final HttpClient llmHttp;
    private final HttpClient braveHttp;
    private final AppConfig config;
    private final String base;
    private final String token;

    NewsApi(AppConfig config) throws IOException, InterruptedException {
        this.config = config;
        osuHttp = client(config.proxy().osu());
        llmHttp = client(config.proxy().llm());
        braveHttp = client(config.proxy().braveSearch());
        LOG.info("独立代理启用情况，osu! {}，LLM {}，Brave Search {}",
                osuHttp != DEFAULT_HTTP, llmHttp != DEFAULT_HTTP, braveHttp != DEFAULT_HTTP);
        base = Objects.requireNonNullElse(config.osuBaseUrl(), "https://osu.ppy.sh").replaceFirst("/+$", "");
        var osu = config.osu();
        LOG.info("正在获取 osu! OAuth token");
        var response = send("osu! OAuth", osuHttp, post(base + "/oauth/token", Map.of(
                "client_id", osu.clientId(), "client_secret", osu.clientSecret(),
                "grant_type", "client_credentials", "scope", "public")));
        token = required(response, "access_token");
    }

    private static HttpClient client(ProxyConfig.Server proxy) {
        if (proxy == null || !proxy.enabled()) return DEFAULT_HTTP;
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                .proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())))
                .build();
    }

    private static String required(JsonObject object, String field) throws IOException {
        var value = object.get(field);
        if (!(value instanceof JsonPrimitive p) || !p.isString() || p.getAsString().isBlank()) {
            throw new IOException("响应缺少有效的 " + field);
        }
        return value.getAsString();
    }

    private static HttpRequest.Builder post(String url, Object body) {
        return HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body)));
    }

    private static JsonObject send(String operation, HttpClient client, HttpRequest.Builder builder)
            throws IOException, InterruptedException {
        var request = builder.timeout(Duration.ofMinutes(3)).header("Accept", "application/json").build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() / 100 != 2) {
            throw new IOException(operation + " 返回 HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String chatText(JsonObject response) throws IOException {
        var choice = response.getAsJsonArray("choices").get(0).getAsJsonObject();
        if (choice.has("finish_reason") && !"stop".equals(choice.get("finish_reason").getAsString())) {
            throw new IOException("模型未正常完成正文");
        }
        return required(choice.getAsJsonObject("message"), "content");
    }

    private static String responseText(JsonObject response) throws IOException {
        if (!"completed".equals(required(response, "status"))) throw new IOException("模型未正常完成正文");
        if (!(response.get("output") instanceof JsonArray output)) throw new IOException("响应缺少 output");
        var text = new StringBuilder();
        for (var item : output) {
            var message = item.getAsJsonObject();
            if (!"message".equals(required(message, "type"))) continue;
            for (var part : message.getAsJsonArray("content")) {
                var content = part.getAsJsonObject();
                String type = required(content, "type");
                if ("refusal".equals(type)) throw new IOException("模型拒绝生成正文");
                if ("output_text".equals(type)) text.append(required(content, "text"));
            }
        }
        return text.toString();
    }

    private JsonObject get(String operation, String path) throws IOException, InterruptedException {
        return send(operation, osuHttp, HttpRequest.newBuilder(URI.create(base + "/api/v2/" + path))
                .header("Authorization", "Bearer " + token));
    }

    List<JsonObject> news(Set<Long> seen, Instant since)
            throws IOException, InterruptedException {
        List<JsonObject> articles = new ArrayList<>();
        String path = "news?limit=50";
        Set<String> pages = new HashSet<>();
        while (pages.add(path)) {
            var page = get("新闻列表第 " + pages.size() + " 页", path);
            var posts = page.getAsJsonArray("news_posts");
            int before = articles.size();
            boolean reachedPrevious = false;
            for (var item : posts) {
                var post = item.getAsJsonObject();
                long id = post.get("id").getAsLong();
                if (Instant.parse(required(post, "published_at")).isBefore(since) || !seen.add(id)) {
                    reachedPrevious = true;
                    continue;
                }
                String slug = required(post, "slug");
                var detail = get("新闻正文 ID " + id, "news/" + encode(slug));
                String body = detail.has("content_markdown") && !detail.get("content_markdown").isJsonNull()
                        ? required(detail, "content_markdown") : required(detail, "content");
                post.remove("preview");
                post.addProperty("content", body);
                post.addProperty("url", "https://osu.ppy.sh/home/news/" + slug);
                articles.add(post);
                LOG.debug("新闻 ID {}，发布时间 {}，正文长度 {} 字符", id, post.get("published_at"), body.length());
            }
            LOG.info("新闻第 {} 页共 {} 篇，新增 {} 篇", pages.size(), posts.size(), articles.size() - before);
            var cursor = page.get("cursor_string");
            if (reachedPrevious || cursor == null || cursor.isJsonNull()) return articles;
            path = "news?limit=50&cursor_string=" + encode(required(page, "cursor_string"));
        }
        throw new IOException("新闻分页游标重复");
    }

    List<JsonObject> builds(long previous, Instant since) throws IOException, InterruptedException {
        List<JsonObject> result = new ArrayList<>();
        long maxId = Long.MAX_VALUE;
        int page = 0;
        while (maxId > previous) {
            String query = "changelog?message_formats%5B%5D=markdown";
            if (maxId != Long.MAX_VALUE) query += "&max_id=" + maxId;
            var items = get("更新日志第 " + (++page) + " 页", query).getAsJsonArray("builds");
            LOG.debug("更新日志第 {} 页共 {} 个版本", page, items.size());
            for (var item : items) {
                var build = item.getAsJsonObject();
                long id = build.get("id").getAsLong();
                if (id <= previous || Instant.parse(required(build, "created_at")).isBefore(since)) return result;
                if (id > maxId) throw new IOException("更新日志分页顺序异常");
                maxId = id - 1;
                if (!(build.get("changelog_entries") instanceof JsonArray)) {
                    throw new IOException("缺少完整更新日志 " + id);
                }
                String stream = required(build.getAsJsonObject("update_stream"), "name");
                build.addProperty("url", "https://osu.ppy.sh/home/changelog/" + stream + "/" + required(build, "version"));
                result.add(build);
                LOG.debug("新增版本 {} {}，ID {}，更新条目 {} 条", stream, build.get("version"), id,
                        build.getAsJsonArray("changelog_entries").size());
            }
            if (items.size() < 21) break;
        }
        return result;
    }

    JsonArray search(LocalDate day) throws IOException, InterruptedException {
        String endpoint = Objects.requireNonNullElse(config.braveSearchUrl(), "https://api.search.brave.com/res/v1/web/search");
        String query = day.format(DateTimeFormatter.ofPattern("yyyy年M月d日")) + " 中国 节日 节气 纪念日";
        LOG.info("正在搜索今日节日节气...");
        var response = send("Brave Search", braveHttp, HttpRequest.newBuilder(URI.create(endpoint + "?count=10&q=" + encode(query)))
                .header("X-Subscription-Token", config.braveSearchApiKey()));
        JsonArray snippets = new JsonArray();
        if (response.has("web")) {
            for (var item : response.getAsJsonObject("web").getAsJsonArray("results")) {
                var entry = item.getAsJsonObject();
                var snippet = new JsonObject();
                for (String key : List.of("title", "url", "description")) snippet.add(key, entry.get(key));
                snippets.add(snippet);
            }
        }
        LOG.info("{} 节日与节气搜索获得 {} 条摘要", day, snippets.size());
        return snippets;
    }

    String generate(String prompt, Object material) throws IOException, InterruptedException {
        var llm = config.llm();
        boolean responses = llm.route().equals("/responses");
        String input = JSON.toJson(material);
        var payload = responses
                ? Map.of("model", llm.model(), "instructions", prompt, "input", input)
                : Map.of("model", llm.model(), "messages", List.of(
                Map.of("role", "system", "content", prompt),
                Map.of("role", "user", "content", input)));
        LOG.info("使用模型 {}，素材长度 {} 字符", llm.model(), input.length());
        var response = send("LLM", llmHttp, post(llm.requestUrl(), payload)
                .header("Authorization", "Bearer " + llm.apiKey()));
        if (response.get("usage") instanceof JsonObject usage) {
            LOG.info("模型用量，输入 {}，输出 {}，共 {}", usage.get(responses ? "input_tokens" : "prompt_tokens"),
                    usage.get(responses ? "output_tokens" : "completion_tokens"), usage.get("total_tokens"));
        }
        String body = (responses ? responseText(response) : chatText(response)).strip();
        if (body.isEmpty()) throw new IOException("模型返回空正文");
        if (body.codePointCount(0, body.length()) > 10000) throw new IOException("正文超过长帖限制");
        return body;
    }
}
