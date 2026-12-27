package com.example.safeyoutube

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class SafeYouTubeAccessibilityService : AccessibilityService() {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val decisionCache = ConcurrentHashMap<String, Boolean>()
    private val pendingChecks = ConcurrentHashMap.newKeySet<String>()

    private var lastBackPressTime = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != "com.google.android.youtube" && pkg != "com.google.android.apps.youtube.kids") {
            return
        }

        val root = rootInActiveWindow ?: return

        // 1. Instantly block Shorts
        if (isShortsPlaying(root)) {
            kickBack("Shorts are blocked!")
            return
        }

        // 2. Check current video on official YouTube watch page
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
        for (id in shortsViewIds) {
            if (root.findAccessibilityNodeInfosByViewId(id).isNotEmpty()) {
                return true
            }
        }
        return false
    }

    private fun checkOpenVideo(root: AccessibilityNodeInfo) {
        val playerNodes = root.findAccessibilityNodeInfosByViewId("com.google.android.youtube:id/watch_player")
        if (playerNodes.isEmpty()) return

        val texts = mutableListOf<String>()
        collectVisibleTexts(root, texts, maxItems = 35)
        if (texts.isEmpty()) return

        // Allow if Subscribed button is visible
        if (texts.any { it.equals("Subscribed", ignoreCase = true) }) {
            return
        }

        val prefs = getSharedPreferences("safe_edu_prefs", Context.MODE_PRIVATE)
        val approvedRaw = prefs.getString("approved_channels", "") ?: ""
        val approvedChannels = approvedRaw.split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

        if (texts.any { approvedChannels.contains(it.lowercase().trim()) }) {
            return
        }

        val candidateTitle = texts.firstOrNull {
            it.length in 10..150 &&
                !it.contains("views", ignoreCase = true) &&
                !it.equals("Subscribe", ignoreCase = true)
        } ?: return

        val apiKey = prefs.getString("gemini_api_key", "")?.trim() ?: ""
        if (apiKey.isEmpty()) return

        val cacheKey = "$apiKey|$candidateTitle"
        val cached = decisionCache[cacheKey]
        if (cached != null) {
            if (!cached) kickBack("Blocked: Not educational or subscribed")
            return
        }

        if (pendingChecks.contains(cacheKey)) return
        pendingChecks.add(cacheKey)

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
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            out.add(text)
        }
        for (i in 0 until node.childCount) {
            collectVisibleTexts(node.getChild(i), out, maxItems)
        }
    }

    private fun askGeminiIfEducational(apiKey: String, title: String, context: String): Boolean {
        return try {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
                connectTimeout = 5000
                readTimeout = 5000
            }

            val prompt = """
                You are a strict parental filter for YouTube.
                Is this video genuinely EDUCATIONAL (science, math, coding, history, language learning, tutorials, documentaries)?
                Reject gaming drama, pranks, brainrot, clickbait, or pure entertainment.
                Title: "$title"
                Screen text: "$context"
                Reply strictly in JSON: {"educational": true} or {"educational": false}
            """.trimIndent()

            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
                put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }

            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

            if (conn.responseCode != 200) return false
            val responseText = conn.inputStream.bufferedReader().readText()
            val json = JSONObject(responseText)
            val replyText = json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .replace("```json", "")
                .replace("```", "")
                .trim()

            JSONObject(replyText).optBoolean("educational", false)
        } catch (e: Exception) {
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

    override fun onInterrupt() {}
}
