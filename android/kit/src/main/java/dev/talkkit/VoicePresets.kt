package dev.talkkit

import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Voice presets on the device: reference recordings kept together under a name, and the encoded voice
 * made from them, so they are picked and analysed only once. One folder per preset.
 */
class VoicePresets(private val root: File) {
    class Preset(val dir: File) {
        val id: String get() = dir.name
        val name: String get() = File(dir, "name").readText()
        /** The recordings, in the order they were added. */
        val files: List<File> get() = File(dir, "files").listFiles().orEmpty().sorted()
        /** The encoded voice, once analysed; removed when the files change. */
        val voice: File get() = File(dir, "voice.bin")
    }

    fun list(): List<Preset> = root.listFiles().orEmpty().filter { File(it, "name").exists() }.map(::Preset).sortedBy { it.name }

    fun find(id: String): Preset? = list().firstOrNull { it.id == id }

    /** [recordings] are (file name, contents). A blank [name] becomes the first file's name. */
    fun create(name: String, recordings: List<Pair<String, () -> InputStream>>): Preset {
        require(recordings.isNotEmpty()) { "파일을 하나 이상 골라 주세요." }
        val preset = Preset(File(root, UUID.randomUUID().toString()))
        File(preset.dir, "files").mkdirs()
        try {
            copy(preset, recordings)
            // Written last: a folder without a name is not a preset.
            File(preset.dir, "name").writeText(name.trim().ifEmpty { recordings[0].first.substringBeforeLast('.') })
        } catch (e: Throwable) {
            preset.dir.deleteRecursively()
            throw e
        }
        return preset
    }

    fun add(preset: Preset, recordings: List<Pair<String, () -> InputStream>>) {
        preset.voice.delete()
        copy(preset, recordings)
    }

    fun delete(preset: Preset) {
        preset.dir.deleteRecursively()
    }

    private fun copy(preset: Preset, recordings: List<Pair<String, () -> InputStream>>) {
        var number = preset.files.size
        for ((name, open) in recordings) {
            val safe = name.replace(Regex("[/\\\\\\u0000]"), "_").takeLast(80)
            val target = File(preset.dir, "files/%03d-%s".format(number++, safe))
            open().use { input -> target.outputStream().use { input.copyTo(it) } }
        }
    }
}
