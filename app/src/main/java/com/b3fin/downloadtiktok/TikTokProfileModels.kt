package com.b3fin.downloadtiktok

data class TikTokProfileVideosResult(
    val username: String,
    val profileUrl: String,
    val videoUrls: List<VideoItem>,
    val canLoadMore: Boolean = false
)

data class VideoItem(
    val title: String,
    val channel: String,
    val viewCount: String,
    val thumbnailUrl: String,
    val downloadUrl: String
)