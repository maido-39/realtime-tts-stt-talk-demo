import { defineConfig } from "vite";

// Relative base so the same build works on GitHub Pages (/repo/), a tunnel, or localhost.
export default defineConfig({
  base: "./",
  preview: { allowedHosts: [".trycloudflare.com"] },
  worker: { format: "es" },
  build: { target: "es2022" },
  optimizeDeps: { exclude: ["chibi-runtime", "@huggingface/transformers"] },
});
