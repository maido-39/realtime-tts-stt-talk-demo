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
