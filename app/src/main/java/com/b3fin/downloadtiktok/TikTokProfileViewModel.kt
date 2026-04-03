package com.b3fin.downloadtiktok

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class TikTokProfileViewModel : ViewModel() {

    private var scraperSession: TikTokProfileScraperSession? = null

    var state by mutableStateOf(TikTokProfileUiState())
        private set

    fun onUsernameChange(value: String) {
        state = state.copy(username = value)
    }

    override fun onCleared() {
        super.onCleared()
        scraperSession?.cleanup()
    }

    fun fetchVideos(context: Context) {
        val username = state.username.trim()
        if (username.isBlank()) {
            state = state.copy(error = "Please enter TikTok username")
            return
        }

        scraperSession?.cleanup()
        scraperSession = TikTokProfileScraperSession(context)

        viewModelScope.launch {
            state = state.copy(
                isLoading = true,
                error = null,
                links = emptyList(),
                profileUrl = null,
                canLoadMore = false
            )

            runCatching {
                scraperSession!!.getInitialVideos(username)
            }.onSuccess { result ->
                state = state.copy(
                    isLoading = false,
                    error = null,
                    profileUrl = result.profileUrl,
                    links = result.videoUrls,
                    canLoadMore = result.canLoadMore
                )
            }.onFailure { e ->
                state = state.copy(
                    isLoading = false,
                    error = e.message ?: "Fetch failed",
                    links = emptyList(),
                    profileUrl = null
                )
            }
        }
    }

    fun loadMoreVideos() {
        if (state.isLoadingMore || !state.canLoadMore) return

        viewModelScope.launch {
            state = state.copy(isLoadingMore = true, error = null)

            runCatching {
                scraperSession?.getMoreVideos() ?: throw IllegalStateException("Session not initialized")
            }.onSuccess { result ->
                state = state.copy(
                    isLoadingMore = false,
                    error = null,
                    links = result.videoUrls,
                    canLoadMore = result.canLoadMore
                )
            }.onFailure { e ->
                state = state.copy(
                    isLoadingMore = false,
                    error = e.message ?: "Load more failed"
                )
            }
        }
    }
}