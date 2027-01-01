// Microphone capture as fixed 32 ms frames of 16 kHz mono.
export const SAMPLE_RATE = 16000;
export const FRAME = 512;

// The context runs at the device's rate (Firefox cannot connect a microphone to a 16 kHz context), and the
// worklet averages it down to 16 kHz.
const worklet = `
registerProcessor("frames", class extends AudioWorkletProcessor {
  frame = new Float32Array(${FRAME});
  n = 0;
  step = sampleRate / ${SAMPLE_RATE};
  left = this.step;
  sum = 0;
  emit(value) {
    this.frame[this.n++] = value;
    if (this.n === ${FRAME}) {
      this.port.postMessage(this.frame.slice());
      this.n = 0;
    }
  }
  process([input]) {
    for (const s of input[0] ?? []) {
      let width = 1;
      while (width >= this.left) {
        this.sum += s * this.left;
        width -= this.left;
        this.emit(this.sum / this.step);
        this.sum = 0;
        this.left = this.step;
      }
      this.sum += s * width;
      this.left -= width;
    }
    return true;
  }
});`;

export type MicStep = "permission" | "device" | "ready";

export class Mic {
  private context?: AudioContext;
  private stream?: MediaStream;

  /** Call from a user gesture. */
  async start(onFrame: (frame: Float32Array) => void, onStep?: (step: MicStep) => void) {
    // Created before the first await, while the click still counts as a gesture.
    this.context = new AudioContext();
    onStep?.("permission");
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    });
    onStep?.("device");
    const url = URL.createObjectURL(new Blob([worklet], { type: "text/javascript" }));
    try {
      await this.context.audioWorklet.addModule(url);
    } finally {
      URL.revokeObjectURL(url);
    }
    const node = new AudioWorkletNode(this.context, "frames", { numberOfOutputs: 0 });
    node.port.onmessage = ({ data }) => onFrame(data);
    this.context.createMediaStreamSource(this.stream).connect(node);
    await this.context.resume();
    onStep?.("ready");
  }

  stop() {
    this.stream?.getTracks().forEach((t) => t.stop());
    void this.context?.close();
    this.context = undefined;
    this.stream = undefined;
  }
}
