package com.b3fin.downloadtiktok

data class TikTokProfileUiState(
    val username: String = "",
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val error: String? = null,
    val profileUrl: String? = null,
    val links: List<VideoItem> = emptyList()
)