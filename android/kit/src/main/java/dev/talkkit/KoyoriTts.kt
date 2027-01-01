package dev.talkkit

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * Koyori-TTS Nano. Its build is WebAssembly plus a JavaScript kanji reader, so it runs in a WebView that
 * never loads anything from the network. There is no NPU build of it; it uses the CPU.
 */
class KoyoriTts(private val context: Context) : TtsEngine {
    override val backend = "CPU (WASM)"
    override var onStep: (String) -> Unit = {}
    private var view: WebView? = null

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    override suspend fun load() = withContext(Dispatchers.Main) {
        val ready = CompletableDeferred<String>()
        val web = WebView(context)
        view = web
        web.settings.javaScriptEnabled = true
        web.settings.blockNetworkLoads = true
        web.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun ready(error: String) {
                    ready.complete(error)
                }
            },
            "host",
        )
        val core = context.assets.open("koyori-core.js").bufferedReader().use { it.readText() }
        web.loadDataWithBaseURL("https://koyori.invalid/", "<script>$core</script><script>$GLUE</script>", "text/html", "utf-8", null)
        val error = withTimeout(30_000) { ready.await() }
        check(error.isEmpty()) { "Koyori: $error" }
    }

    override suspend fun synthesize(text: String): Speech = withContext(Dispatchers.Main) {
        val done = CompletableDeferred<String>()
        checkNotNull(view) { "TTS is not loaded" }
            .evaluateJavascript("speak(${JSONObject.quote(text)})") { done.complete(it) }
        val encoded = withTimeout(30_000) { done.await() }.trim('"')
        check(!encoded.startsWith("!")) { "Koyori: ${encoded.drop(1)}" }
        val pcm = ByteBuffer.wrap(Base64.decode(encoded.replace("\\/", "/"), Base64.DEFAULT))
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        Speech(FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }, 24000)
    }

    override fun close() {
        view?.destroy()
        view = null
    }

    private companion object {
        // The same steps as the web app's worker (src/kit/tts/koyori.worker.ts).
        const val GLUE = """
let engine;
const deny = () => 8;
WebAssembly.instantiate(Uint8Array.from(atob(nanoWasm), c => c.charCodeAt(0)), { wasi_snapshot_preview1: {
  proc_exit() { throw new Error("stopped") }, fd_close: deny, fd_seek: deny, fd_write: deny, fd_fdstat_get: deny } })
  .then(r => { engine = r.instance.exports; engine._initialize(); host.ready("") })
  .catch(e => host.ready(String(e)));
function render(text) {
  const reading = text.split(/([、。？！?!,，\n]+)/)
    .map(s => /\p{Script=Han}/u.test(s) ? self.toKana(s).replace(/\?/g, "") : s).join("");
  const input = new TextEncoder().encode(reading + "\0");
  if (input.length > 1025) throw new Error("too long");
  new Uint8Array(engine.memory.buffer, engine.text(), input.length).set(input);
  const n = engine.render();
  if (n > 0) return new Int16Array(engine.memory.buffer, engine.pcm(), n).slice();
  const detail = new TextDecoder().decode(new Uint8Array(engine.memory.buffer, engine.detail(), 256)).split("\0")[0];
  if (n === -2 || /exceeds|too long/.test(detail)) throw new Error("too long");
  return new Int16Array(0);
}
function renderAll(text) {
  try { return [render(text)] } catch (e) {
    if (e.message !== "too long" || text.length < 2) throw e;
    const middle = text.length / 2;
    const commas = [...text.matchAll(/[、,，\s]/g)].map(m => m.index + 1).filter(i => i < text.length);
    const cut = commas.sort((a, b) => Math.abs(a - middle) - Math.abs(b - middle))[0] ?? Math.ceil(middle);
    return [...renderAll(text.slice(0, cut)), ...renderAll(text.slice(cut))];
  }
}
function speak(text) {
  try {
    let binary = "";
    for (const part of renderAll(text.normalize("NFKC").replace(/°C/g, "℃"))) {
      const bytes = new Uint8Array(part.buffer);
      for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
    }
    return btoa(binary);
  } catch (e) { return "!" + e.message }
}
"""
    }
}
