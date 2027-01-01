// Manual end-to-end check with the real model (1.8 GB, CPU, slow):
//   node test/irodori.e2e.mjs <model dir> <reference.wav[,more.wav]> <out dir>
// onnxruntime-node comes with @huggingface/transformers.
import { readFileSync, writeFileSync } from "node:fs";
import ort from "onnxruntime-node";
import { TextEncoderInput, encodeSpeaker, synthesize } from "../src/kit/tts/irodori/core.ts";

const [dir, refPath, out] = process.argv.slice(2);
const json = (p) => JSON.parse(readFileSync(`${dir}/tokenizer/${p}`, "utf8"));
const open = (p) => ort.InferenceSession.create(`${dir}/${p}.onnx`);

function readWav(path) {
  const b = readFileSync(path);
  const rate = b.readUInt32LE(24);
  const pcm = new Int16Array(b.buffer, b.byteOffset + 44, (b.length - 44) >> 1);
  const audio = new Float32Array(Math.floor((pcm.length * 48000) / rate));
  for (let i = 0; i < audio.length; i++) {
    const at = (i * rate) / 48000;
    const j = Math.floor(at);
    audio[i] = (pcm[j] + ((pcm[j + 1] ?? pcm[j]) - pcm[j]) * (at - j)) / 32768;
  }
  return audio;
}
export function writeWav(path, audio, rate) {
  const h = Buffer.alloc(44);
  h.write("RIFF", 0); h.writeUInt32LE(36 + audio.length * 2, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16);
  h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22); h.writeUInt32LE(rate, 24); h.writeUInt32LE(rate * 2, 28);
  h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write("data", 36); h.writeUInt32LE(audio.length * 2, 40);
  const pcm = Int16Array.from(audio, (s) => Math.max(-32768, Math.min(32767, Math.round(s * 32767))));
  writeFileSync(path, Buffer.concat([h, Buffer.from(pcm.buffer)]));
}

const tokenizer = new TextEncoderInput(json("tokenizer_text.json"), json("tokenizer_config.json"), json("forced_splits.json"));
let t = Date.now();
const speaker = await encodeSpeaker(ort, await open("shared/dac_encoder"), await open("shared/speaker"), refPath.split(",").map(readWav));
console.log("speaker", speaker.length, "tokens", Date.now() - t, "ms");
const sessions = {
  encoder: await open("shared/encoder"), duration: await open("shared/duration"),
  dit: await open("dit-meanflow/dit"), decoder: await open("shared/decoder"),
};
for (const [i, text] of ["こんにちは、今日はいい天気ですね。", "日本の首都は東京です。"].entries()) {
  t = Date.now();
  const audio = await synthesize(ort, sessions, tokenizer.encode(text), speaker);
  console.log(text, "->", (audio.length / 48000).toFixed(2), "s in", Date.now() - t, "ms");
  writeWav(`${out}/iro${i}.wav`, audio, 48000);
}
