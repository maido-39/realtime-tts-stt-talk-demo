// A very small request/response layer over Web Workers, shared by all engines.

type Reply =
  | { id: number; ok: true; value: unknown }
  | { id: number; ok: false; error: string }
  | { id: number; event: string; data: unknown };

export class WorkerClient {
  private next = 1;
  private pending = new Map<
    number,
    { resolve: (v: any) => void; reject: (e: Error) => void; onEvent?: (name: string, data: any) => void }
  >();

  private worker: Worker;

  constructor(worker: Worker) {
    this.worker = worker;
    worker.onmessage = ({ data }: MessageEvent<Reply>) => {
      const call = this.pending.get(data.id);
      if (!call) return;
      if ("event" in data) return call.onEvent?.(data.event, data.data);
      this.pending.delete(data.id);
      if (data.ok) call.resolve(data.value);
      else call.reject(new Error(data.error));
    };
    worker.onerror = (e) => this.fail(new Error(e.message || "worker failed to start"));
  }

  call<T = void>(
    method: string,
    args?: unknown,
    options: { onEvent?: (name: string, data: any) => void; transfer?: Transferable[] } = {},
  ): Promise<T> {
    const id = this.next++;
    return new Promise<T>((resolve, reject) => {
      this.pending.set(id, { resolve, reject, onEvent: options.onEvent });
      this.worker.postMessage({ id, method, args }, options.transfer ?? []);
    });
  }

  terminate() {
    this.worker.terminate();
    this.fail(new Error("worker terminated"));
  }

  private fail(error: Error) {
    for (const call of this.pending.values()) call.reject(error);
    this.pending.clear();
  }
}

export type Handler = (
  args: any,
  emit: (event: string, data: unknown) => void,
) => unknown | Promise<unknown>;

/** Worker side: expose handlers to a WorkerClient. A returned Float32Array `audio` is transferred. */
export function serve(handlers: Record<string, Handler>) {
  const scope = self as unknown as DedicatedWorkerGlobalScope;
  scope.onmessage = async ({ data: { id, method, args } }) => {
    try {
      const value: any = await handlers[method](args, (event, data) => scope.postMessage({ id, event, data }));
      const transfer = value?.audio instanceof Float32Array ? [value.audio.buffer] : [];
      scope.postMessage({ id, ok: true, value }, transfer);
    } catch (error) {
      scope.postMessage({ id, ok: false, error: error instanceof Error ? error.message : String(error) });
    }
  };
}
