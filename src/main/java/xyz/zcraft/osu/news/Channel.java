package xyz.zcraft.osu.news;

import com.google.gson.*;
import xyz.zcraft.osu.news.config.AppConfig;
import xyz.zcraft.osu.news.data.FeedResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

class Channel {
    private static final JsonPrimitive TRUE = new JsonPrimitive(true);
    private static final Gson GSON = new Gson();

    static boolean successful(JsonObject response) {
        if (!TRUE.equals(response.get("success"))) return false;
        JsonElement data = response;
        while (data instanceof JsonObject part) {
            if (part.has("success") && !TRUE.equals(part.get("success"))) return false;
            for (String field : List.of("retCode", "retcode", "ret_code")) {
                if (part.has(field) && !"0".equals(part.get(field).getAsString())) return false;
            }
            data = part.get("data");
        }
        return true;
    }

    static FeedResult publish(AppConfig config, LocalDate day, String body, boolean preview) throws Exception {
        var input = new JsonObject();
        input.addProperty("guild_id", config.target().guild());
        input.addProperty("channel_id", config.target().channel());
        input.addProperty("feed_type", 2);
        input.addProperty("title", "osu! 日报 · " + day);
        input.addProperty("markdown_content", body);
        var builder = new ProcessBuilder(config.bridgePath(), "feed", "publish-feed", "--json");
        if (preview) builder.command().add("--dry-run");
        Process process;
        try {
            process = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
        } catch (IOException e) {
            throw new Rejected("无法启动频道 CLI", e);
        }
        try {
            var output = new FutureTask<>(() -> process.getInputStream().readAllBytes());
            var write = new FutureTask<Void>(() -> {
                try (var stdin = process.getOutputStream()) {
                    stdin.write(input.toString().getBytes(StandardCharsets.UTF_8));
                }
                return null;
            });
            Thread.startVirtualThread(output);
            Thread.startVirtualThread(write);
            if (!process.waitFor(120, TimeUnit.SECONDS)) throw new IOException("频道 CLI 超时");
            write.get(20, TimeUnit.SECONDS);
            var response = JsonParser.parseString(new String(output.get(10, TimeUnit.SECONDS),
                    StandardCharsets.UTF_8)).getAsJsonObject();
            if (!(response.get("success") instanceof JsonPrimitive success) || !success.isBoolean()) {
                throw new IOException("频道 CLI 响应缺少成功标记");
            }
            if (!successful(response)) {
                throw new Rejected("频道 CLI 返回失败，退出码 " + process.exitValue() + "，" + response.get("message"), null);
            }
            if (process.exitValue() != 0) {
                throw new IOException("无法确认频道 CLI 发帖结果，退出码 " + process.exitValue());
            }
            var data = response.get("data");
            boolean dryRun = data instanceof JsonObject obj && obj.has("dry_run") && obj.get("dry_run").getAsBoolean();
            if (preview != dryRun) throw new IOException("频道 CLI 预演标记异常");
            return GSON.fromJson(data, FeedResult.class);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    static class Rejected extends IOException {
        Rejected(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
