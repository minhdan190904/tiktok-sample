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

object TikTokProfileScraper {

    private const val TAG = "TikTokProfileScraper"
    private const val PAGE_URL = "https://ssstiktok.dev"

    suspend fun getAllVideoUrlsByUsername(
        context: Context,
        usernameInput: String
    ): TikTokProfileVideosResult {
        val username = normalizeUsername(usernameInput)
        require(username.isNotBlank()) { "Username is empty" }

        val result = fetchWithWebView(context.applicationContext, username)

        if (result.links.isEmpty()) {
            throw IllegalStateException(result.error ?: "No download links found")
        }

        return TikTokProfileVideosResult(
            username = username,
            profileUrl = "https://www.tiktok.com/@$username",
            videoUrls = result.links
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun fetchWithWebView(
        context: Context,
        username: String
    ): ScrapeResult = suspendCancellableCoroutine { cont ->

        val mainHandler = Handler(Looper.getMainLooper())
        val webView = WebView(context)

        val timeoutRunnable = Runnable {
            if (cont.isActive) {
                Log.e(TAG, "timeout username=$username")
                cleanup(webView)
                cont.resumeWithException(IllegalStateException("Timeout while fetching username"))
            }
        }

        val bridge = object {
            @JavascriptInterface
            fun onResult(json: String) {
                try {
                    Log.d(TAG, "jsResult=$json")
                    val obj = JSONObject(json)

                    val arr = obj.optJSONArray("links") ?: JSONArray()
                    val links = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        val value = arr.optString(i)
                        if (value.isNotBlank()) links.add(value)
                    }

                    val error = obj.optString("error").takeIf { it.isNotBlank() }
                    val detectedUsername = obj.optString("detectedUsername").takeIf { it.isNotBlank() }

                    Log.d(TAG, "detectedUsername=$detectedUsername")
                    Log.d(TAG, "linksCount=${links.size}")
                    if (links.isNotEmpty()) {
                        Log.d(TAG, "linksSample=${links.take(10)}")
                    }

                    if (cont.isActive) {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        cleanup(webView)
                        cont.resume(
                            ScrapeResult(
                                links = links.distinct(),
                                error = error
                            )
                        )
                    }
                } catch (e: Exception) {
                    if (cont.isActive) {
                        mainHandler.removeCallbacks(timeoutRunnable)
                        cleanup(webView)
                        cont.resumeWithException(e)
                    }
                }
            }
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString =
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        }

        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(bridge, "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.d(TAG, "pageFinished url=$url")

                val escaped = "@$username"
                    .replace("\\", "\\\\")
                    .replace("'", "\\'")

                val js = """
                    (function() {
                        function send(payload) {
                            AndroidBridge.onResult(JSON.stringify(payload));
                        }

                        function textOf(el) {
                            return el ? (el.innerText || el.textContent || '') : '';
                        }

                        function collectDownloadLinks() {
                            var nodes = document.querySelectorAll('#download-result a.pro-dl-link[href]');
                            var links = [];
                            for (var i = 0; i < nodes.length; i++) {
                                var href = nodes[i].getAttribute('href') || '';
                                if (!href) continue;
                                if (
                                    href.indexOf('pro.snapcdn.app/dl?token=') >= 0 ||
                                    href.indexOf('download') >= 0 ||
                                    href.indexOf('.mp4') >= 0
                                ) {
                                    links.push(href);
                                }
                            }
                            return Array.from(new Set(links));
                        }

                        function currentDetectedUsername() {
                            try {
                                if (typeof k_username !== 'undefined' && k_username) return String(k_username);
                            } catch (e) {}
                            var el = document.querySelector('#download-result script');
                            if (el) {
                                var m = (el.textContent || '').match(/k_username\\s*=\\s*"([^"]+)"/);
                                if (m) return m[1];
                            }
                            return '';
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

                        try {
                            var input = document.getElementById('s_input');
                            if (!input) {
                                send({ links: [], error: 'Input not found', detectedUsername: '' });
                                return;
                            }

                            input.value = '$escaped';
                            input.dispatchEvent(new Event('input', { bubbles: true }));
                            input.dispatchEvent(new Event('keyup', { bubbles: true }));
                            input.dispatchEvent(new Event('change', { bubbles: true }));

                            if (typeof ksearchvideo === 'function') {
                                ksearchvideo('new');
                            }

                            var tries = 0;
                            var maxTries = 140;
                            var maxPages = 10;
                            var pageIndex = 0;
                            var allLinks = new Set();

                            function poll() {
                                tries++;

                                var links = collectDownloadLinks();
                                for (var i = 0; i < links.length; i++) {
                                    allLinks.add(links[i]);
                                }

                                var detectedUsername = currentDetectedUsername();
                                var error = currentErrorText();

                                if (error) {
                                    send({
                                        links: Array.from(allLinks),
                                        error: error,
                                        detectedUsername: detectedUsername
                                    });
                                    return;
                                }

                                var nextBtn = getNextButton();
                                if (nextBtn && pageIndex < maxPages && allLinks.size > 0) {
                                    pageIndex++;
                                    nextBtn.click();
                                    setTimeout(poll, 1800);
                                    return;
                                }

                                if (!nextBtn && allLinks.size > 0) {
                                    send({
                                        links: Array.from(allLinks),
                                        error: '',
                                        detectedUsername: detectedUsername
                                    });
                                    return;
                                }

                                if (tries >= maxTries) {
                                    send({
                                        links: Array.from(allLinks),
                                        error: allLinks.size > 0 ? '' : 'Timed out waiting for results',
                                        detectedUsername: detectedUsername
                                    });
                                    return;
                                }

                                setTimeout(poll, 1000);
                            }

                            setTimeout(poll, 1500);
                        } catch (e) {
                            send({
                                links: [],
                                error: String(e && e.message ? e.message : e),
                                detectedUsername: ''
                            });
                        }
                    })();
                """.trimIndent()

                view?.evaluateJavascript(js, null)
            }
        }

        cont.invokeOnCancellation {
            mainHandler.removeCallbacks(timeoutRunnable)
            cleanup(webView)
        }

        mainHandler.postDelayed(timeoutRunnable, 100000)
        webView.loadUrl(PAGE_URL)
    }

    private fun cleanup(webView: WebView) {
        runCatching {
            webView.removeJavascriptInterface("AndroidBridge")
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    private fun normalizeUsername(raw: String): String {
        val normalized = raw.trim()
            .removePrefix("@")
            .substringBefore("?")
            .substringBefore("/")

        Log.d(TAG, "normalizeUsername raw=$raw normalized=$normalized")
        return normalized
    }

    private data class ScrapeResult(
        val links: List<String>,
        val error: String?
    )
}