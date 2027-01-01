// Microphone capture as fixed 32 ms frames of 16 kHz mono.
export const SAMPLE_RATE = 16000;
export const FRAME = 512;

const worklet = `
registerProcessor("frames", class extends AudioWorkletProcessor {
  frame = new Float32Array(${FRAME});
  n = 0;
  process([input]) {
    for (const s of input[0] ?? []) {
      this.frame[this.n++] = s;
      if (this.n === ${FRAME}) {
        this.port.postMessage(this.frame.slice());
        this.n = 0;
      }
    }
    return true;
  }
});`;

export class Mic {
  private context?: AudioContext;
  private stream?: MediaStream;

  /** Call from a user gesture. */
  async start(onFrame: (frame: Float32Array) => void) {
    this.stream = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true },
    });
    // The browser resamples the microphone to the context's rate.
    this.context = new AudioContext({ sampleRate: SAMPLE_RATE });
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
  }

  stop() {
    this.stream?.getTracks().forEach((t) => t.stop());
    void this.context?.close();
    this.context = undefined;
    this.stream = undefined;
  }
}
