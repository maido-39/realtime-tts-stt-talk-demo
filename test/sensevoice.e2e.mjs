// Manual check with the real model (240 MB): node test/sensevoice.e2e.mjs <model dir with test_wavs>
import { readFileSync } from "node:fs";
import ort from "onnxruntime-node";
import { parseTokens, recognize } from "../src/kit/stt/sensevoice/core.ts";

const dir = process.argv[2];
const session = await ort.InferenceSession.create(`${dir}/model.int8.onnx`);
const tokens = parseTokens(readFileSync(`${dir}/tokens.txt`, "utf8"));
for (const name of ["ko", "ja", "en"]) {
  const b = readFileSync(`${dir}/test_wavs/${name}.wav`);
  const pcm = new Int16Array(b.buffer, b.byteOffset + 44, (b.length - 44) >> 1);
  const samples = Float32Array.from(pcm, (s) => s / 32768);
  for (const language of ["auto", name]) {
    const started = Date.now();
    const text = await recognize(ort, session, tokens, samples, language);
    console.log(name, language, (samples.length / 16000).toFixed(1) + "s", Date.now() - started + "ms", "|", text);
  }
}
