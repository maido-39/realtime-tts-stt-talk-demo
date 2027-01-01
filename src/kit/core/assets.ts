// One downloader for every model file: exact byte progress, fetched in pieces so that a dropped
// connection costs one piece, and resumed where it stopped (also after a reload).

export interface Asset {
  name: string;
  url: string;
  /** Exact size in bytes. */
  size: number;
  sha256?: string;
}

export interface DownloadProgress {
  loaded: number;
  total: number;
  /** Bytes already on this device when the call started. */
  cached: number;
  bytesPerSecond: number;
  file: string;
  /** Set while a piece is being retried. */
  retry?: string;
}

const CACHE = "talk-models";
const PIECE = 8 * 1024 * 1024;
const ATTEMPTS = 6;

const pieceKey = (a: { url: string; size: number }, i: number) =>
  `https://talk.invalid/${encodeURIComponent(a.url)}/${a.size}/${i}`;
const pieces = (size: number) => Math.max(1, Math.ceil(size / PIECE));

function openCache() {
  if (!globalThis.caches) throw new Error("이 브라우저(또는 http 주소)에서는 모델을 저장할 수 없습니다. https 주소로 여세요.");
  return caches.open(CACHE);
}

/** How many of the asset's bytes are stored already. */
export async function storedBytes(asset: Asset): Promise<number> {
  const cache = await openCache();
  let have = 0;
  for (let i = 0; i < pieces(asset.size); i++) {
    if (await cache.match(pieceKey(asset, i))) have += Math.min(PIECE, asset.size - i * PIECE);
  }
  return have;
}

/** The stored file, or an error if it is not complete. */
export async function storedBlob(asset: Asset): Promise<Blob> {
  const cache = await openCache();
  const parts: Blob[] = [];
  for (let i = 0; i < pieces(asset.size); i++) {
    const hit = await cache.match(pieceKey(asset, i));
    if (!hit) throw new Error(`${asset.name}: 저장된 조각이 없습니다 (${i + 1}/${pieces(asset.size)})`);
    parts.push(await hit.blob());
  }
  return new Blob(parts);
}

export async function storedBytesChecked(asset: Asset): Promise<Uint8Array> {
  const bytes = new Uint8Array(await (await storedBlob(asset)).arrayBuffer());
  if (bytes.length !== asset.size) throw new Error(`${asset.name}: 크기가 다릅니다`);
  if (asset.sha256) {
    const hash = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
    const hex = Array.from(hash, (b) => b.toString(16).padStart(2, "0")).join("");
    if (hex !== asset.sha256) {
      await removeAsset(asset);
      throw new Error(`${asset.name}: 파일이 손상되어 지웠습니다. 다시 불러오세요.`);
    }
  }
  return bytes;
}

async function removeAsset(asset: Asset) {
  const cache = await openCache();
  for (let i = 0; i < pieces(asset.size); i++) await cache.delete(pieceKey(asset, i));
}

/** Bytes [from, to] of the file; retries resume inside the piece. */
async function fetchPiece(
  asset: Asset,
  from: number,
  to: number,
  onBytes: (n: number) => void,
  onRetry: (message: string | undefined) => void,
  signal?: AbortSignal,
): Promise<Blob> {
  const length = to - from + 1;
  let parts: Uint8Array<ArrayBuffer>[] = [];
  let have = 0;
  for (let attempt = 1; ; attempt++) {
    try {
      const whole = length === asset.size && have === 0;
      const res = await fetch(asset.url, {
        headers: whole ? {} : { Range: `bytes=${from + have}-${to}` },
        cache: "no-store",
        signal,
      });
      if (!res.ok || !res.body) throw new Error(`HTTP ${res.status}`);
      // A server may ignore Range and send the whole file: skip to where this piece starts.
      let skip = res.status === 200 ? from + have : 0;
      const reader = res.body.getReader();
      while (have < length) {
        const { done, value } = await reader.read();
        if (done) break;
        let chunk = value;
        if (skip) {
          const cut = Math.min(skip, chunk.length);
          skip -= cut;
          chunk = chunk.subarray(cut);
        }
        if (!chunk.length) continue;
        chunk = chunk.slice(0, length - have);
        parts.push(chunk as Uint8Array<ArrayBuffer>);
        have += chunk.length;
        onBytes(chunk.length);
      }
      void reader.cancel().catch(() => {});
      if (have < length) throw new Error("연결이 중간에 끊겼습니다");
      onRetry(undefined);
      return new Blob(parts);
    } catch (error) {
      if (signal?.aborted) throw signal.reason;
      const message = error instanceof Error ? error.message : String(error);
      if (attempt >= ATTEMPTS) throw new Error(`${asset.name} 다운로드 실패 (${ATTEMPTS}회 시도): ${message}`);
      onRetry(`${message} — ${attempt}/${ATTEMPTS - 1}번째 재시도`);
      await new Promise((r) => setTimeout(r, 500 * 2 ** attempt));
    }
  }
}

export async function download(assets: Asset[], onProgress?: (p: DownloadProgress) => void, signal?: AbortSignal) {
  const cache = await openCache();
  const total = assets.reduce((n, a) => n + a.size, 0);
  let cached = 0;
  for (const asset of assets) cached += await storedBytes(asset);
  let loaded = cached;
  let retry: string | undefined;
  let file = "";
  const recent: [number, number][] = [[performance.now(), loaded]];
  let last = 0;
  const report = (force = false) => {
    const now = performance.now();
    if (!force && now - last < 100) return;
    last = now;
    recent.push([now, loaded]);
    while (recent.length > 2 && now - recent[0][0] > 4000) recent.shift();
    const [t0, b0] = recent[0];
    const bytesPerSecond = now > t0 ? Math.max(0, ((loaded - b0) * 1000) / (now - t0)) : 0;
    onProgress?.({ loaded, total, cached, bytesPerSecond, file, retry });
  };
  report(true);
  for (const asset of assets) {
    file = asset.name;
    for (let i = 0; i < pieces(asset.size); i++) {
      signal?.throwIfAborted();
      const key = pieceKey(asset, i);
      if (await cache.match(key)) continue;
      const from = i * PIECE;
      const blob = await fetchPiece(
        asset,
        from,
        Math.min(asset.size, from + PIECE) - 1,
        (n) => ((loaded += n), report()),
        (message) => ((retry = message), report(true)),
        signal,
      );
      try {
        await cache.put(key, new Response(blob));
      } catch (error) {
        throw new Error(`기기에 저장하지 못했습니다. 저장 공간을 확인하세요. (${(error as Error).message})`);
      }
    }
  }
  report(true);
}

/** Deletes every downloaded model, including the caches of earlier versions of this demo. */
export async function clearStored() {
  for (const name of [CACHE, "transformers-cache", "chibi-runtime"]) await caches.delete(name);
}
