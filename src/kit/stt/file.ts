// Transcribes a recording (any format the browser can decode) with any SttEngine, reporting progress.
import { SAMPLE_RATE } from "../audio/mic.ts";
import type { SttEngine, SttOptions } from "../core/types.ts";

export interface FileProgress {
  /** Seconds of the recording. */
  done: number;
  total: number;
  text: string;
}

export async function decodeMono16k(file: Blob): Promise<Float32Array> {
  const context = new AudioContext();
  let decoded: AudioBuffer;
  try {
    decoded = await context.decodeAudioData(await file.arrayBuffer());
  } catch {
    throw new Error("이 파일은 브라우저가 읽지 못하는 형식입니다. wav, mp3, m4a를 써 보세요.");
  } finally {
    void context.close();
  }
  // The offline context resamples and mixes down to mono.
  const offline = new OfflineAudioContext(1, Math.max(1, Math.ceil(decoded.duration * SAMPLE_RATE)), SAMPLE_RATE);
  const source = offline.createBufferSource();
  source.buffer = decoded;
  source.connect(offline.destination);
  source.start();
  return (await offline.startRendering()).getChannelData(0);
}

export async function transcribeFile(
  stt: SttEngine,
  file: Blob,
  options: SttOptions,
  onProgress: (p: FileProgress) => void,
  signal?: AbortSignal,
): Promise<string> {
  const samples = await decodeMono16k(file);
  const total = samples.length / SAMPLE_RATE;
  const session = stt.start(options);
  let text = "";
  session.onPartial = (t) => (text = t);
  try {
    for (let at = 0; at < samples.length; at += SAMPLE_RATE) {
      signal?.throwIfAborted();
      await session.push(samples.slice(at, at + SAMPLE_RATE));
      onProgress({ done: Math.min(total, at / SAMPLE_RATE + 1), total, text });
    }
    text = await session.finish();
    onProgress({ done: total, total, text });
    return text;
  } catch (error) {
    session.cancel();
    throw error;
  }
}
