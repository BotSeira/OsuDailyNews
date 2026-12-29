package xyz.zcraft.osu.news.data;

import com.google.gson.annotations.SerializedName;

/*
"content_mode" : "Markdown",
    "content_preview" : "大家早呀，今天小星最想聊的是 KEL LAN……",
    "create_time_raw" : 1798555440,
    "feed_id" : "B_30c7336bc7f605001441152210771038180X60",
    "share_url" : "https://pd.qq.com/s/fo47gtvmem"
 */
public record FeedResult(
        @SerializedName("content_mode") String contentMode,
        @SerializedName("content_preview") String contentPreview,
        @SerializedName("create_time_raw") long createTimeRaw,
        @SerializedName("feed_id") String feedId,
        @SerializedName("share_url") String shareUrl
) {
}
