// Voice presets: reference recordings kept on the device under a name, together with the encoded voice,
// so they are uploaded and analysed only once.

export interface VoiceSet {
  id: string;
  name: string;
  files: { name: string; blob: Blob }[];
  /** The encoded voice; dropped when the files change. */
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
export const deleteVoiceSet = (id: string) => request("readwrite", (s) => s.delete(id));
