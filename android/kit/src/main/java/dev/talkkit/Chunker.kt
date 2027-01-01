package dev.talkkit

/** Cuts a streamed reply into pieces worth speaking: sentences, and the first clause early. */
class Chunker(private val emit: (String) -> Unit) {
    private val buffer = StringBuilder()
    private var first = true

    fun push(piece: String) {
        for (c in piece) {
            buffer.append(c)
            if (c in "。！？!?\n" || (first && c in "、," && buffer.length >= 6)) flush()
        }
    }

    fun flush() {
        // Symbols and emoji have no reading.
        val text = buffer.toString().replace(Regex("[*#`_\\p{So}\\p{Cs}]"), "").trim()
        buffer.clear()
        if (text.any { it.isLetterOrDigit() }) {
            first = false
            emit(text)
        }
    }
}
