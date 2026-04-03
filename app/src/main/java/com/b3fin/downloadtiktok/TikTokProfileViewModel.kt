package com.b3fin.downloadtiktok

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch

class TikTokProfileViewModel : ViewModel() {

    var state by mutableStateOf(TikTokProfileUiState())
        private set

    fun onUsernameChange(value: String) {
        state = state.copy(username = value)
    }

    fun fetchVideos(context: Context) {
        val username = state.username.trim()
        if (username.isBlank()) {
            state = state.copy(error = "Please enter TikTok username")
            return
        }

        viewModelScope.launch {
            state = state.copy(
                isLoading = true,
                error = null,
                links = emptyList(),
                profileUrl = null
            )

            runCatching {
                TikTokProfileScraper.getAllVideoUrlsByUsername(context, username)
            }.onSuccess { result ->
                state = state.copy(
                    isLoading = false,
                    error = null,
                    profileUrl = result.profileUrl,
                    links = result.videoUrls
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
}