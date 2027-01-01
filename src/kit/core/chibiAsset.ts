// The files chibi-runtime would fetch, described as Assets (pinned revision, size and hash from its catalog).
import { resolve, urlOf } from "chibi-runtime";
import type { Asset } from "./assets.ts";

export function chibiAsset(name: string): Asset {
  const { file } = resolve(name);
  return { name: file.file.split("/").pop()!, url: urlOf(name)!, size: file.size, sha256: file.sha256 };
}
