package com.b3fin.downloadtiktok

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TikTokProfileScraperSession(context: Context) {

    private val appContext = context.applicationContext
    private var webView: WebView? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isFetching = false
    private var lastUsername = ""

    private val bridge = object {
        @JavascriptInterface
        fun onResult(json: String) {
            try {
                Log.d(TAG, "jsResult=$json")
                val obj = JSONObject(json)

                val arr = obj.optJSONArray("links") ?: JSONArray()
                val links = mutableListOf<VideoItem>()
                for (i in 0 until arr.length()) {
                    val videoObj = arr.optJSONObject(i)
                    if (videoObj != null) {
                        links.add(
                            VideoItem(
                                title = videoObj.optString("title"),
                                channel = videoObj.optString("channel"),
                                viewCount = videoObj.optString("viewCount"),
                                thumbnailUrl = videoObj.optString("thumbnailUrl"),
                                downloadUrl = videoObj.optString("downloadUrl")
                            )
                        )
                    }
                }

                val error = obj.optString("error").takeIf { it.isNotBlank() }
                val canLoadMore = obj.optBoolean("canLoadMore", false)

                resumeContinuation(
                    Result.success(
                        TikTokProfileVideosResult(
                            username = lastUsername,
                            profileUrl = "https://www.tiktok.com/@$lastUsername",
                            videoUrls = links.distinctBy { it.downloadUrl },
                            canLoadMore = canLoadMore
                        )
                    )
                )
            } catch (e: Exception) {
                resumeContinuation(Result.failure(e))
            }
        }
    }

    private var currentContinuation: kotlinx.coroutines.CancellableContinuation<TikTokProfileVideosResult>? = null

    private fun resumeContinuation(result: Result<TikTokProfileVideosResult>) {
        isFetching = false
        currentContinuation?.takeIf { it.isActive }?.let { cont ->
            currentContinuation = null
            result.onSuccess { cont.resume(it) }
            result.onFailure { cont.resumeWithException(it) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun getInitialVideos(usernameInput: String): TikTokProfileVideosResult = withContext(Dispatchers.Main) {
        val username = normalizeUsername(usernameInput)
        require(username.isNotBlank()) { "Username is empty" }
        require(!isFetching) { "Already fetching" }
        lastUsername = username
        isFetching = true

        suspendCancellableCoroutine { cont ->
            currentContinuation = cont
            cont.invokeOnCancellation {
                isFetching = false
                currentContinuation = null
                cleanup()
            }

            if (webView == null) {
                webView = WebView(appContext).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        cacheMode = WebSettings.LOAD_DEFAULT
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        userAgentString =
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                                    "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    }
                    webChromeClient = WebChromeClient()
                    addJavascriptInterface(bridge, "AndroidBridge")

                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            injectMainScript(username)
                        }
                    }
                }
            }

            webView?.loadUrl(PAGE_URL)

            mainHandler.postDelayed({
                if (cont.isActive && isFetching) {
                    resumeContinuation(Result.failure(IllegalStateException("Timeout")))
                }
            }, 60000)
        }
    }

    suspend fun getMoreVideos(): TikTokProfileVideosResult = withContext(Dispatchers.Main) {
        require(!isFetching) { "Already fetching" }
        require(webView != null) { "Session not initialized" }
        isFetching = true

        suspendCancellableCoroutine { cont ->
            currentContinuation = cont
            cont.invokeOnCancellation {
                isFetching = false
                currentContinuation = null
            }

            val js = """
                (function() {
                    window.fetchNextPageIfPossible();
                })();
            """.trimIndent()
            webView?.evaluateJavascript(js, null)

            mainHandler.postDelayed({
                if (cont.isActive && isFetching) {
                    resumeContinuation(Result.failure(IllegalStateException("Timeout loading more")))
                }
            }, 60000)
        }
    }

    private fun injectMainScript(username: String) {
        val escaped = "@$username".replace("\\", "\\\\").replace("'", "\\'")
        val js = """
            (function() {
                var globalLinksMap = {};
                var tries = 0;
                var maxTries = 60;
                
                function send(payload) {
                    AndroidBridge.onResult(JSON.stringify(payload));
                }

                function textOf(el) {
                    return el ? (el.innerText || el.textContent || '') : '';
                }

                function collectDownloadLinks() {
                    var nodes = document.querySelectorAll('.grid-download .video-item');
                    var results = [];
                    for (var i = 0; i < nodes.length; i++) {
                        var item = nodes[i];
                        var linkEl = item.querySelector('.pro-dl-link[href]');
                        var href = linkEl ? linkEl.getAttribute('href') : '';
                        if (!href) continue;
                        if (
                            href.indexOf('pro.snapcdn.app/dl?token=') >= 0 ||
                            href.indexOf('download') >= 0 ||
                            href.indexOf('.mp4') >= 0
                        ) {
                            var imgEl = item.querySelector('.pro-thumbnail img');
                            var thumb = imgEl ? (imgEl.getAttribute('src') || '') : '';
                            var viewEl = item.querySelector('.view-text span');
                            var viewCount = viewEl ? textOf(viewEl) : '';
                            var titleEl = item.querySelector('.text-title');
                            var title = titleEl ? textOf(titleEl) : '';
                            var channelEl = item.querySelector('.text-channel span');
                            var channelName = channelEl ? textOf(channelEl) : '';
                            
                            results.push({
                                title: title.trim(),
                                channel: channelName.trim(),
                                viewCount: viewCount.trim(),
                                thumbnailUrl: thumb,
                                downloadUrl: href
                            });
                        }
                    }
                    return results;
                }

                function currentErrorText() {
                    var a = textOf(document.getElementById('search-result'));
                    var b = textOf(document.getElementById('download-result'));
                    var c = textOf(document.body);
                    var full = [a,b,c].join('\n').toLowerCase();
                    if (full.indexOf('invalid link') >= 0) return 'Invalid link';
                    if (full.indexOf('no data found') >= 0) return 'No data found';
                    if (full.indexOf('please slow down') >= 0) return 'Too many requests';
                    return '';
                }

                function getNextButton() {
                    var btn = document.querySelector('.pro-pagination .next a');
                    if (!btn) return null;
                    if (btn.classList.contains('disabled')) return null;
                    return btn;
                }

                function getNewItemsAndSend(isNextPage) {
                    var currentVideos = collectDownloadLinks();
                    var newFound = 0;
                    for (var i = 0; i < currentVideos.length; i++) {
                        var v = currentVideos[i];
                        if (!globalLinksMap[v.downloadUrl]) {
                            globalLinksMap[v.downloadUrl] = v;
                            newFound++;
                        }
                    }
                    
                    var error = currentErrorText();
                    var nextBtn = getNextButton();
                    var canLoadMore = nextBtn != null;

                    if (error) {
                        send({ links: Object.values(globalLinksMap), error: error, canLoadMore: canLoadMore });
                        return true; // stop polling
                    }

                    if (Object.keys(globalLinksMap).length > 0 && (newFound > 0 || !isNextPage)) {
                        send({
                            links: Object.values(globalLinksMap),
                            error: '',
                            canLoadMore: canLoadMore
                        });
                        return true; 
                    }
                    return false;
                }

                function pollInitial() {
                    tries++;
                    if (getNewItemsAndSend(false)) return;
                    if (tries >= maxTries) {
                        send({
                            links: Object.values(globalLinksMap),
                            error: Object.keys(globalLinksMap).length > 0 ? '' : 'Timed out',
                            canLoadMore: getNextButton() != null
                        });
                        return;
                    }
                    setTimeout(pollInitial, 1500);
                }

                window.fetchNextPageIfPossible = function() {
                    var btn = getNextButton();
                    if (btn) {
                        btn.click();
                        tries = 0;
                        setTimeout(pollNextPage, 2000);
                    } else {
                        send({
                            links: Object.values(globalLinksMap),
                            error: '',
                            canLoadMore: false
                        });
                    }
                };

                function pollNextPage() {
                    tries++;
                    if (getNewItemsAndSend(true)) return;
                    if (tries >= maxTries) {
                        send({
                            links: Object.values(globalLinksMap),
                            error: Object.keys(globalLinksMap).length > 0 ? '' : 'Timed out loading more',
                            canLoadMore: getNextButton() != null
                        });
                        return;
                    }
                    setTimeout(pollNextPage, 1500);
                }

                try {
                    var input = document.getElementById('s_input');
                    if (!input) {
                        send({ links: [], error: 'Input not found', canLoadMore: false });
                        return;
                    }
                    input.value = '$escaped';
                    input.dispatchEvent(new Event('input', { bubbles: true }));
                    input.dispatchEvent(new Event('keyup', { bubbles: true }));
                    input.dispatchEvent(new Event('change', { bubbles: true }));
                    if (typeof ksearchvideo === 'function') ksearchvideo('new');
                    
                    setTimeout(pollInitial, 2000);
                } catch (e) {
                    send({ links: [], error: String(e.message||e), canLoadMore: false });
                }
            })();
        """.trimIndent()
        webView?.evaluateJavascript(js, null)
    }

    fun cleanup() {
        runCatching {
            isFetching = false
            currentContinuation?.takeIf { it.isActive }?.cancel()
            currentContinuation = null

            webView?.removeJavascriptInterface("AndroidBridge")
            webView?.stopLoading()
            webView?.loadUrl("about:blank")
            webView?.clearHistory()
            webView?.removeAllViews()
            webView?.destroy()
            webView = null
        }
    }

    private fun normalizeUsername(raw: String): String {
        return raw.trim().removePrefix("@").substringBefore("?").substringBefore("/")
    }

    companion object {
        private const val TAG = "ScraperSession"
        private const val PAGE_URL = "https://ssstiktok.dev"
    }
}