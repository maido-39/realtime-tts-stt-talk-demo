import { statSync } from "node:fs";
import { defineConfig } from "vite";

// Exact sizes of the files we serve ourselves, for the download progress.
const size = (path: string) => statSync(new URL(path, import.meta.url)).size;

// Relative base so the same build works on GitHub Pages (/repo/), a tunnel, or localhost.
export default defineConfig({
  base: "./",
  define: {
    __SIZES__: JSON.stringify({
      ortMjs: size("public/vendor/ort/ort-wasm-simd-threaded.asyncify.mjs"),
      ortWasm: size("public/vendor/ort/ort-wasm-simd-threaded.asyncify.wasm"),
      koyori: size("public/vendor/koyori/koyori-core.js"),
    }),
  },
  preview: { allowedHosts: [".trycloudflare.com"] },
  worker: { format: "es" },
  build: { target: "es2022" },
  optimizeDeps: { exclude: ["chibi-runtime", "@huggingface/transformers"] },
});
