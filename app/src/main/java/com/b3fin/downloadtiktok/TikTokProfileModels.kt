package com.b3fin.downloadtiktok

data class TikTokProfileVideosResult(
    val username: String,
    val profileUrl: String,
    val videoUrls: List<String>
)