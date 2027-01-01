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

test("cutting: ranges, joining and text units", async () => {
  const { removeRange, addRange, onlyRange, keptSeconds, applyKeep, textUnits } = await import("../src/kit/audio/trim.ts");
  assert.deepEqual(removeRange([[0, 10]], 2, 3), [[0, 2], [3, 10]]);
  assert.deepEqual(addRange([[0, 2], [3, 10]], 2, 3), [[0, 10]]);
  assert.deepEqual(onlyRange([[0, 2], [3, 10]], 1, 5), [[1, 2], [3, 5]]);
  assert.equal(keptSeconds([[0, 2], [3, 10]]), 9);
  const rate = 1000;
  const audio = new Float32Array(3000).fill(0.5);
  audio.fill(0, 900, 1000); // the pause between the two words
  assert.equal(applyKeep(audio, rate, [[0, 1], [2, 3]]).length, 2000);
  const units = textUnits([{ text: "▁안", time: 0.1 }, { text: "녕", time: 0.3 }, { text: "▁하", time: 1.2 }, { text: "세", time: 1.4 }, { text: ".", time: 1.6 }], audio, rate);
  assert.deepEqual(units.map((u) => u.text), ["안녕", "하세."]);
  assert.equal(units[0].start, 0);
  assert.ok(units[0].end > 0.9 && units[0].end < 1.0, `cut in the pause, got ${units[0].end}`);
  assert.equal(units[1].start, units[0].end);
  assert.equal(units[1].end, 3);
});
