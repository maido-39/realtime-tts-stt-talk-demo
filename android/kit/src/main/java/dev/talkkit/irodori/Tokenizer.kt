package dev.talkkit.irodori

import org.json.JSONArray
import org.json.JSONObject

/**
 * The SentencePiece unigram tokenizer of sbintuitions/modernbert-ja-310m, as Hugging Face `tokenizers`
 * runs it (no normalizer, byte fallback), plus Irodori's token splits.
 */
class Tokenizer(tokenizerJson: String, forcedSplitsJson: String) {
    private class Piece(val id: Int, val score: Double)

    private val pieces = HashMap<String, Piece>()
    private val splits = HashMap<Int, IntArray>()
    private var longest = 1
    private val unknownScore: Double
    private val bos: Int
    private val unk: Int

    init {
        val json = JSONObject(tokenizerJson)
        val model = json.getJSONObject("model")
        val vocab: JSONArray = model.getJSONArray("vocab")
        val added = json.getJSONArray("added_tokens").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("content") }.toSet() }
        var lowest = 0.0
        var start = -1
        for (id in 0 until vocab.length()) {
            val entry = vocab.getJSONArray(id)
            val text = entry.getString(0)
            val score = entry.getDouble(1)
            lowest = minOf(lowest, score)
            if (text == "<s>") start = id
            if (text in added) continue
            pieces[text] = Piece(id, score)
            longest = maxOf(longest, text.length)
        }
        unknownScore = lowest - 10
        bos = start
        unk = model.getInt("unk_id")
        val forced = JSONObject(forcedSplitsJson)
        for (key in forced.keys()) {
            val ids = forced.getJSONArray(key)
            splits[key.toInt()] = IntArray(ids.length()) { ids.getInt(it) }
        }
    }

    /** `<s>` followed by the tokens of [text], at most [max] of them. */
    fun encode(text: String, max: Int = 256): LongArray {
        val ids = ArrayList<Long>()
        ids.add(bos.toLong())
        // Metaspace with prepend_scheme "never": spaces become the marker, nothing is added.
        for (id in viterbi(text.replace(' ', '▁'))) {
            val split = splits[id]
            if (split == null) ids.add(id.toLong()) else for (s in split) ids.add(s.toLong())
        }
        return ids.take(max).toLongArray()
    }

    private fun viterbi(s: String): List<Int> {
        val n = s.length
        val best = DoubleArray(n + 1) { Double.NEGATIVE_INFINITY }
        val from = IntArray(n + 1)
        val token = IntArray(n + 1) { -1 }
        best[0] = 0.0
        var i = 0
        while (i < n) {
            val charEnd = i + Character.charCount(s.codePointAt(i))
            if (best[i] > Double.NEGATIVE_INFINITY) {
                var single = false
                var end = charEnd
                while (end <= n && end - i <= longest) {
                    val piece = pieces[s.substring(i, end)]
                    if (piece != null) {
                        if (end == charEnd) single = true
                        if (best[i] + piece.score > best[end]) {
                            best[end] = best[i] + piece.score
                            from[end] = i
                            token[end] = piece.id
                        }
                    }
                    if (end == n) break
                    end += Character.charCount(s.codePointAt(end))
                }
                if (!single && best[i] + unknownScore > best[charEnd]) {
                    best[charEnd] = best[i] + unknownScore
                    from[charEnd] = i
                    token[charEnd] = unk
                }
            }
            i = charEnd
        }
        val out = ArrayList<Int>()
        var at = n
        while (at > 0) {
            val start = from[at]
            if (token[at] == unk) {
                // Byte fallback: an unknown character is spelled out as its UTF-8 bytes.
                val bytes = s.substring(start, at).toByteArray(Charsets.UTF_8)
                for (b in bytes.reversed()) out.add(pieces["<0x%02X>".format(b.toInt() and 0xff)]?.id ?: unk)
            } else {
                out.add(token[at])
            }
            at = start
        }
        out.reverse()
        return out
    }
}
