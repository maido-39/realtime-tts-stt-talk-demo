// Cuts a token stream into pieces worth speaking, so TTS can start before the LLM has finished.

/** Removes what a voice should not read: markdown marks, emoji, special tokens. */
export function speakable(text: string): string {
  return text
    .replace(/<\|[^>]*\|>/g, "")
    .replace(/[*_#`>|~]/g, "")
    .replace(/\p{Extended_Pictographic}/gu, "")
    .replace(/\s+/g, " ")
    .trim();
}

export class SentenceChunker {
  private buffer = "";
  private first = true;
  private emit: (chunk: string) => void;

  constructor(emit: (chunk: string) => void) {
    this.emit = emit;
  }

  push(piece: string) {
    for (const ch of piece) {
      this.buffer += ch;
      const length = this.buffer.length;
      // The first piece breaks at a comma sooner: time to first sound matters most there.
      if (/[。！？!?\n]/.test(ch) || (/[、,]/.test(ch) && length >= (this.first ? 6 : 16)) || length >= 40) {
        this.flush();
      }
    }
  }

  flush() {
    const chunk = speakable(this.buffer);
    this.buffer = "";
    if (!/[\p{L}\p{N}]/u.test(chunk)) return;
    this.first = false;
    this.emit(chunk);
  }
}
