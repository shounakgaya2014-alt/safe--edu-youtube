package com.example.safeyoutube

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

class SafeYouTubeAccessibilityService : AccessibilityService() {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decisionCache = ConcurrentHashMap<String, Boolean>()
    private val pendingChecks = ConcurrentHashMap.newKeySet<String>()
    private var lastBackPressTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != "com.google.android.youtube" &&
            pkg != "com.google.android.apps.youtube.kids"
        ) {
            return
        }

        val root = rootInActiveWindow ?: return
        if (isShortsPlaying(root)) {
            kickBack("Shorts are blocked!")
            return
        }
        if (pkg == "com.google.android.youtube") {
            checkOpenVideo(root)
        }
    }

    private fun isShortsPlaying(root: AccessibilityNodeInfo): Boolean {
        val shortsViewIds = listOf(
            "com.google.android.youtube:id/reel_watch_fragment_root",
            "com.google.android.youtube:id/reel_recycler",
            "com.google.android.youtube:id/reel_player_page_container"
        )
        return shortsViewIds.any {
            root.findAccessibilityNodeInfosByViewId(it).isNotEmpty()
        }
    }

    private fun checkOpenVideo(root: AccessibilityNodeInfo) {
        if (root.findAccessibilityNodeInfosByViewId(
                "com.google.android.youtube:id/watch_player"
            ).isEmpty()
        ) {
            return
        }

        val texts = mutableListOf<String>()
        collectVisibleTexts(root, texts, 35)
        if (texts.isEmpty()) return
        if (texts.any { it.equals("Subscribed", ignoreCase = true) }) return

        val prefs = getSharedPreferences("safe_edu_prefs", Context.MODE_PRIVATE)
        val approvedChannels = prefs.getString("approved_channels", "")
            ?.split(",")
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        if (texts.any { approvedChannels.contains(it.lowercase().trim()) }) return

        val candidateTitle = texts.firstOrNull {
            it.length in 10..150 &&
                !it.contains("views", ignoreCase = true) &&
                !it.equals("Subscribe", ignoreCase = true)
        } ?: return

        val apiKey = prefs.getString("gemini_api_key", "")?.trim().orEmpty()
        if (apiKey.isEmpty()) return

        val cacheKey = "$apiKey|$candidateTitle"
        decisionCache[cacheKey]?.let { allowed ->
            if (!allowed) kickBack("Blocked: Not educational or subscribed")
            return
        }
        if (!pendingChecks.add(cacheKey)) return

        val contextSnippet = texts.take(8).joinToString(" | ")
        executor.execute {
            val allowed = askGeminiIfEducational(apiKey, candidateTitle, contextSnippet)
            decisionCache[cacheKey] = allowed
            pendingChecks.remove(cacheKey)
            if (!allowed) {
                mainHandler.post {
                    kickBack("Blocked by SafeEdu: Non-educational content")
                }
            }
        }
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        maxItems: Int
    ) {
        if (node == null || out.size >= maxItems) return
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
        for (i in 0 until node.childCount) {
            collectVisibleTexts(node.getChild(i), out, maxItems)
        }
    }

    private fun askGeminiIfEducational(
        apiKey: String,
        title: String,
        context: String
    ): Boolean {
        return try {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "gemini-2.5-flash:generateContent?key=$apiKey"
            )
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 5000
                readTimeout = 5000
            }
            val prompt = """
                You are a strict parental filter for YouTube.
                Is this video genuinely EDUCATIONAL (science, math, coding, history,
                language learning, tutorials, documentaries)?
                Reject gaming drama, pranks, brainrot, clickbait, or pure entertainment.
                Title: "$title"
                Screen text: "$context"
                Reply strictly in JSON: {"educational": true} or {"educational": false}
            """.trimIndent()
            val body = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", prompt))
                        )
                    )
                )
                .put(
                    "generationConfig",
                    JSONObject().put("responseMimeType", "application/json")
                )
            connection.outputStream.bufferedWriter().use { it.write(body.toString()) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return false

            val replyText = JSONObject(
                connection.inputStream.bufferedReader().use { it.readText() }
            )
                .getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .replace("```json", "")
                .replace("```", "")
                .trim()
            JSONObject(replyText).optBoolean("educational", false)
        } catch (_: Exception) {
            false
        }
    }

    private fun kickBack(message: String) {
        val now = System.currentTimeMillis()
        if (now - lastBackPressTime < 900) return
        lastBackPressTime = now
        performGlobalAction(GLOBAL_ACTION_BACK)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    override fun onInterrupt() = Unit
}
