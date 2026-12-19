package com.ice.streamerspeech

import android.content.Context
import kotlin.math.ln

object NameSplitter {
    @Volatile private var loaded = false
    private val dict = HashSet<String>(2500)
    private var maxWordLen = 14

    fun init(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            try {
                context.assets.open("name_words.txt").bufferedReader().useLines { lines ->
                    var longest = 0
                    lines.forEach { raw ->
                        val w = raw.trim().lowercase()
                        if (w.length >= 2) {
                            dict.add(w)
                            if (w.length > longest) longest = w.length
                        }
                    }
                    if (longest > 0) maxWordLen = longest.coerceAtMost(18)
                }
            } catch (_: Exception) {
            }
            loaded = true
        }
    }

    fun cleanForSpeech(author: String, customNames: Map<String, String> = emptyMap()): String {
        val rawTrim = author.trim()
        if (rawTrim.isEmpty()) return "Viewer"

        // Check user-defined custom pronunciation first (case-insensitive)
        customNames.entries.firstOrNull {
            it.key.equals(rawTrim, ignoreCase = true) ||
                it.key.removePrefix("@").equals(rawTrim.removePrefix("@"), ignoreCase = true)
        }?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }

        var name = rawTrim.removePrefix("@")
        // Replace common separators with spaces
        name = name.replace(Regex("[_\\.#\\-@]+"), " ")
        // Split CamelCase / acronyms: VultureZoneGaming -> Vulture Zone Gaming, RahulYT -> Rahul YT
        name = name.replace(Regex("([a-z])([A-Z])"), "$1 $2")
        name = name.replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")

        // Strip trailing digits only when letters precede them (e.g. Rahul9876 -> Rahul)
        val noTrailDigits = name.replace(Regex("([A-Za-z])\\s*\\d+$"), "$1").trim()
        if (noTrailDigits.isNotEmpty()) {
            name = noTrailDigits
        }
        // Space around remaining digit boundaries
        name = name.replace(Regex("([A-Za-z])(\\d)"), "$1 $2")
        name = name.replace(Regex("(\\d)([A-Za-z])"), "$1 $2")

        val tokens = name.split(Regex("\\s+")).filter { it.isNotBlank() }
        val result = tokens.flatMap { token ->
            val lettersOnly = token.all { it in 'a'..'z' || it in 'A'..'Z' }
            if (loaded && lettersOnly && token.length >= 7) {
                segmentWord(token.lowercase())
            } else {
                listOf(token)
            }
        }
        val normalized = result.map { tok ->
            if (tok.length >= 3 && tok.all { it in 'A'..'Z' }) {
                tok.lowercase().replaceFirstChar { it.uppercaseChar() }
            } else {
                tok
            }
        }
        return normalized.joinToString(" ").trim().ifEmpty { rawTrim }
    }

    /**
     * Minimum-cost Dynamic Programming word splitter.
     * Prefers longer dictionary words; falls back to the original token
     * if splitting would mostly create tiny/unknown fragments.
     */
    private fun segmentWord(word: String): List<String> {
        val n = word.length
        if (dict.isEmpty() || n < 7) return listOf(word)
        if (dict.contains(word)) return listOf(word)

        val inf = 1e9
        val dp = DoubleArray(n + 1) { inf }
        val prev = IntArray(n + 1) { -1 }
        dp[0] = 0.0

        for (i in 1..n) {
            val startMin = (i - maxWordLen).coerceAtLeast(0)
            for (j in startMin until i) {
                if (dp[j] >= inf) continue
                val sub = word.substring(j, i)
                val len = i - j
                val cost = when {
                    dict.contains(sub) -> {
                        // Prefer longer known words strongly (e.g. "gaming" > "gam"+"ing")
                        when {
                            len >= 6 -> 1.0 - (len * 0.08)
                            len >= 4 -> 1.2 - (len * 0.05)
                            len == 3 -> 1.6
                            else -> 2.3 // 2-letter words like yt, op, ff, gg, mr
                        }
                    }
                    len >= 3 -> 3.8 + ln(len.toDouble()) // unknown chunk fallback
                    else -> 5.5 // heavily penalize stray 1-2 char unknown chunks
                }
                val cand = dp[j] + cost
                if (cand < dp[i]) {
                    dp[i] = cand
                    prev[i] = j
                }
            }
        }

        val out = mutableListOf<String>()
        var cur = n
        while (cur > 0) {
            val p = prev[cur]
            if (p < 0) return listOf(word)
            out.add(word.substring(p, cur))
            cur = p
        }
        out.reverse()

        // Guardrail: if > half the chunks are unknown 1-2 char noise or almost nothing is known, keep original
        val knownCount = out.count { dict.contains(it) }
        val tinyUnknown = out.count { it.length <= 2 && !dict.contains(it) }
        if (knownCount == 0 || (knownCount == 1 && out.size >= 3) || tinyUnknown > 1) {
            return listOf(word)
        }
        return out
    }
}
