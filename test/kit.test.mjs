import test from "node:test";
import assert from "node:assert/strict";
import { SentenceChunker, speakable } from "../src/kit/pipeline/chunker.ts";
import { EnergyVad } from "../src/kit/audio/vad.ts";

const chunks = (pieces) => {
  const out = [];
  const chunker = new SentenceChunker((c) => out.push(c));
  pieces.forEach((p) => chunker.push(p));
  chunker.flush();
  return out;
};

test("splits on sentence ends and an early first comma", () => {
  assert.deepEqual(chunks(["そうですね、今日は", "暑いです。お水を", "飲んで"]),
    ["そうですね、", "今日は暑いです。", "お水を飲んで"]);
});

test("skips what cannot be spoken", () => {
  assert.equal(speakable("**はい**😊<|im_end|>"), "はい");
  assert.deepEqual(chunks(["。", "！"]), []);
});

test("VAD opens with pre-roll and ends after silence", () => {
  const vad = new EnergyVad({ silenceMs: 320 });
  const quiet = new Float32Array(512);
  const loud = new Float32Array(512).fill(0.2);
  const events = [...Array(5).fill(quiet), ...Array(8).fill(loud), ...Array(12).fill(quiet)]
    .map((f) => vad.push(f)).filter(Boolean);
  assert.equal(events[0].type, "start");
  assert.equal(events[0].frames.length, 8);
  assert.equal(events.filter((e) => e.type === "end").length, 1);
});

test("cutting: speech is split at pauses, used parts joined, short lines capped", async () => {
  const { speechSegments, applyKeep } = await import("../src/kit/audio/trim.ts");
  const rate = 1000;
  const audio = new Float32Array(16000);
  for (const [a, b] of [[500, 1500], [1600, 2000], [3000, 4000], [5000, 15000]]) audio.fill(0.5, a, b);
  const found = speechSegments(audio, rate);
  assert.equal(found.length, 4, JSON.stringify(found));
  assert.ok(Math.abs(found[0][0] - 0.42) < 0.03 && Math.abs(found[0][1] - 2.08) < 0.03);
  assert.ok(found.every(([a, b]) => b - a <= 8.3));
  assert.equal(applyKeep(audio, rate, [[0, 1], [2, 3]]).length, 2000);
});
