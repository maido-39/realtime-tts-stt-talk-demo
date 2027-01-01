// Copies the files that must be served as-is into public/vendor.
//  - ONNX Runtime WASM (otherwise transformers.js fetches it from a CDN)
//  - Koyori-TTS Nano core, unpacked from the upstream browser build at a pinned commit
import { copyFile, mkdir, readFile, writeFile, access } from "node:fs/promises";

const KOYORI_COMMIT = "0566ff1cc0c8cd942f0d3f59c336371bf3045e62";
const root = new URL("../", import.meta.url);

await mkdir(new URL("public/vendor/ort/", root), { recursive: true });
for (const name of ["ort-wasm-simd-threaded.asyncify.mjs", "ort-wasm-simd-threaded.asyncify.wasm"]) {
  await copyFile(new URL(`node_modules/onnxruntime-web/dist/${name}`, root), new URL(`public/vendor/ort/${name}`, root));
}

const core = new URL("public/vendor/koyori/koyori-core.js", root);
try {
  await access(core);
} catch {
  const url = `https://raw.githubusercontent.com/yossy79/Koyori-TTS-Nano/${KOYORI_COMMIT}/docs/assets/nano.js`;
  const res = await fetch(url);
  if (!res.ok) throw new Error(`${url}: ${res.status}`);
  const packed = await res.text();
  await writeFile(core, JSON.parse(packed.slice(packed.indexOf("=") + 1).trim().replace(/;$/, "")));
}
