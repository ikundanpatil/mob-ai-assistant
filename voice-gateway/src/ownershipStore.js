import { mkdir, readFile, rename, writeFile } from "node:fs/promises";
import path from "node:path";

/**
 * Serialized file-backed store tracking per-user ownership of cloned ElevenLabs voices.
 * For multi-instance Cloud Run deployments, replace this adapter with Firestore or Cloud SQL
 * while preserving the async interface (`getOwnerUid`, `setOwner`, `deleteVoice`, `listOwnedVoiceIds`).
 */
export class FileOwnershipStore {
  constructor(filePath) {
    this.filePath = path.resolve(filePath);
    this._loaded = false;
    this._voices = new Map();
    this._writeQueue = Promise.resolve();
  }

  async _ensureLoaded() {
    if (this._loaded) return;
    try {
      const raw = await readFile(this.filePath, "utf8");
      const parsed = JSON.parse(raw);
      const entries = parsed && typeof parsed.voices === "object" && parsed.voices !== null
        ? parsed.voices
        : {};
      for (const [voiceId, record] of Object.entries(entries)) {
        if (
          typeof voiceId === "string" &&
          voiceId.trim() &&
          record &&
          typeof record.ownerUid === "string" &&
          record.ownerUid.trim()
        ) {
          this._voices.set(voiceId.trim(), {
            voiceId: voiceId.trim(),
            ownerUid: record.ownerUid.trim(),
            name: typeof record.name === "string" ? record.name : "",
            createdAtMs: Number.isFinite(record.createdAtMs) ? record.createdAtMs : 0
          });
        }
      }
    } catch (err) {
      if (err && err.code !== "ENOENT") {
        throw err;
      }
    }
    this._loaded = true;
  }

  async _persist() {
    const dir = path.dirname(this.filePath);
    await mkdir(dir, { recursive: true });
    const serialized = JSON.stringify(
      {
        version: 1,
        voices: Object.fromEntries(this._voices.entries())
      },
      null,
      2
    );
    const tmpPath = `${this.filePath}.${process.pid}.${Date.now()}.tmp`;
    await writeFile(tmpPath, serialized, { encoding: "utf8", mode: 0o600 });
    await rename(tmpPath, this.filePath);
  }

  _enqueue(task) {
    const next = this._writeQueue.then(task, task);
    this._writeQueue = next.catch(() => {});
    return next;
  }

  async getOwnerUid(voiceId) {
    await this._ensureLoaded();
    const record = this._voices.get(String(voiceId || "").trim());
    return record ? record.ownerUid : null;
  }

  async getRecord(voiceId) {
    await this._ensureLoaded();
    return this._voices.get(String(voiceId || "").trim()) || null;
  }

  async setOwner(voiceId, ownerUid, metadata = {}) {
    const cleanVoiceId = String(voiceId || "").trim();
    const cleanOwnerUid = String(ownerUid || "").trim();
    if (!cleanVoiceId || !cleanOwnerUid) {
      throw new Error("Both voiceId and ownerUid are required to record voice ownership.");
    }
    return this._enqueue(async () => {
      await this._ensureLoaded();
      const record = {
        voiceId: cleanVoiceId,
        ownerUid: cleanOwnerUid,
        name: typeof metadata.name === "string" ? metadata.name.trim() : "",
        createdAtMs: Number.isFinite(metadata.createdAtMs) ? metadata.createdAtMs : Date.now()
      };
      this._voices.set(cleanVoiceId, record);
      await this._persist();
      return record;
    });
  }

  async deleteVoice(voiceId) {
    const cleanVoiceId = String(voiceId || "").trim();
    if (!cleanVoiceId) return false;
    return this._enqueue(async () => {
      await this._ensureLoaded();
      const existed = this._voices.delete(cleanVoiceId);
      if (existed) {
        await this._persist();
      }
      return existed;
    });
  }

  async listOwnedVoiceIds(ownerUid) {
    await this._ensureLoaded();
    const cleanUid = String(ownerUid || "").trim();
    if (!cleanUid) return new Set();
    const result = new Set();
    for (const [voiceId, rec] of this._voices.entries()) {
      if (rec.ownerUid === cleanUid) {
        result.add(voiceId);
      }
    }
    return result;
  }

  async getOwnerMap(voiceIds) {
    await this._ensureLoaded();
    const map = new Map();
    if (!Array.isArray(voiceIds)) return map;
    for (const rawId of voiceIds) {
      const cleanId = String(rawId || "").trim();
      if (!cleanId) continue;
      const rec = this._voices.get(cleanId);
      if (rec) {
        map.set(cleanId, rec.ownerUid);
      }
    }
    return map;
  }

  async isKnownCustomVoice(voiceId) {
    await this._ensureLoaded();
    return this._voices.has(String(voiceId || "").trim());
  }
}
