// Voice presets: reference recordings kept on the device under a name, together with the encoded voice,
// so they are uploaded and analysed only once.

import type { Range, Segment } from "./trim.ts";

export interface VoiceFile {
  name: string;
  blob: Blob;
  /** The pieces the file was cut into, as last saved; all of the file is used when absent. */
  segments?: Segment[];
  /** Length in seconds, filled in when first looked at. */
  duration?: number;
}

/** The parts of a file to use, or undefined for all of it. */
export const keptParts = (file: VoiceFile): Range[] | undefined =>
  file.segments?.filter((s) => s.on).map((s) => [s.start, s.end]);

export interface VoiceSet {
  id: string;
  name: string;
  files: VoiceFile[];
  /** The encoded voice; dropped when the files or their kept parts change. */
  voice?: { state: Float32Array; length: number };
}

function request<T>(mode: IDBTransactionMode, run: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    const opening = indexedDB.open("talk-voices", 1);
    opening.onupgradeneeded = () => opening.result.createObjectStore("sets", { keyPath: "id" });
    opening.onerror = () => reject(opening.error);
    opening.onsuccess = () => {
      const db = opening.result;
      const transaction = db.transaction("sets", mode);
      const result = run(transaction.objectStore("sets"));
      transaction.oncomplete = () => (db.close(), resolve(result.result));
      transaction.onabort = () => (db.close(), reject(transaction.error));
    };
  });
}

export const listVoiceSets = () => request<VoiceSet[]>("readonly", (s) => s.getAll());
export const saveVoiceSet = (set: VoiceSet) => request("readwrite", (s) => s.put(set));

/**
 * Changes a saved preset: it is read and written back in one transaction, so that an object held by the
 * page since earlier is never written over newer data (Firefox refuses to store the blobs of such a one).
 */
export function updateVoiceSet(id: string, change: (set: VoiceSet) => void) {
  return request("readwrite", (store) => {
    const read = store.get(id);
    read.onsuccess = () => {
      if (!read.result) return;
      change(read.result);
      store.put(read.result);
    };
    return read;
  });
}
export const deleteVoiceSet = (id: string) => request("readwrite", (s) => s.delete(id));
