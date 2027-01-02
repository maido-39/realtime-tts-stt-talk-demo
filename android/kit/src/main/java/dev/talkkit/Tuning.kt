package dev.talkkit

/** A way of running the voice model: where, and with which decoder. */
data class VoiceSetting(val device: String, val decoder: String) {
    val label get() = (if (device == "cpu") "CPU" else "GPU") + " · " + DECODER_NAMES.getValue(decoder)
}

/** Best sound first. */
val DECODERS = listOf("original", "w768-48k", "w384-48k")
private val DECODER_NAMES = mapOf("original" to "원본", "w768-48k" to "중간(768)", "w384-48k" to "가벼움(384)")

/** Seconds of speech made per second of work that counts as keeping up, with a little room to spare. */
const val REAL_TIME = 1.1

data class Measured(val setting: VoiceSetting, val speed: Double)

/**
 * The best-sounding setting that keeps up with playback; among equals the faster. Without one that keeps up,
 * the fastest. On each device the decoders are timed from the best one down, only as far as could still win.
 * [measure] gives seconds of speech per second of work, or null when the setting does not work at all.
 */
fun tune(devices: List<String>, measure: (VoiceSetting) -> Double?): Pair<Measured, List<Measured>> {
    val all = ArrayList<Measured>()
    var best: Measured? = null
    fun rank(m: Measured) = DECODERS.indexOf(m.setting.decoder)
    for (device in devices) {
        for ((i, decoder) in DECODERS.withIndex()) {
            val found = best
            if (found != null && i > rank(found)) break
            val setting = VoiceSetting(device, decoder)
            val speed = measure(setting) ?: break // the device failed: leave it
            val measured = Measured(setting, speed)
            all += measured
            if (speed >= REAL_TIME) {
                if (found == null || i < rank(found) || speed > found.speed) best = measured
                break
            }
        }
    }
    val chosen = best ?: checkNotNull(all.maxByOrNull { it.speed }) { "음성 모델을 실행할 수 없습니다." }
    return chosen to all
}
