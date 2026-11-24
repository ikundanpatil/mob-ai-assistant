import crypto from "node:crypto";
import { readFile } from "node:fs/promises";

const METADATA_TOKEN_URL =
  "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token";
const OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const DATASTORE_SCOPE = "https://www.googleapis.com/auth/datastore";

/**
 * Production-ready shared voice-ownership adapter backed by Cloud Firestore REST API v1.
 * Enables horizontal multi-instance Cloud Run scaling without shared local disk.
 *
 * Authentication precedence:
 * 1. Injected `tokenProvider` (useful for tests or custom credentials)
 * 2. Service account key JSON pointed to by `serviceAccountPath` / `GOOGLE_APPLICATION_CREDENTIALS`
 * 3. Cloud Run / GCE Workload Identity metadata server
 */
export class FirestoreOwnershipStore {
  constructor(options = {}) {
    this.projectId = String(options.projectId || "").trim();
    this.databaseId = String(options.databaseId || "(default)").trim() || "(default)";
    this.collection = String(options.collection || "voice_ownership").trim() || "voice_ownership";
    this.serviceAccountPath = String(options.serviceAccountPath || "").trim();
    this.fetchImpl = options.fetchImpl || fetch;
    this.tokenProvider = options.tokenProvider || null;
    this.nowMs = options.nowMs || (() => Date.now());
    this.timeoutMs = Number.isFinite(options.timeoutMs) && options.timeoutMs > 0 ? options.timeoutMs : 10_000;

    if (!this.projectId) {
      throw new Error("FirestoreOwnershipStore requires a non-empty projectId.");
    }
    this._cachedToken = { value: "", expiresAtMs: 0 };
    this._serviceAccountCache = null;
  }

  get _documentsRootPath() {
    return `projects/${encodeURIComponent(this.projectId)}/databases/${encodeURIComponent(this.databaseId)}/documents`;
  }

  get _baseUrl() {
    return `https://firestore.googleapis.com/v1/${this._documentsRootPath}`;
  }

  _sanitizeVoiceDocId(voiceId) {
    const clean = String(voiceId || "").trim();
    if (!clean || clean === "." || clean === ".." || clean.includes("/") || /^__.*__$/.test(clean)) {
      return "";
    }
    return clean;
  }

  async _getAccessToken() {
    if (this.tokenProvider) {
      const provided = await this.tokenProvider();
      if (!provided || !String(provided).trim()) {
        throw new Error("Firestore tokenProvider returned an empty access token.");
      }
      return String(provided).trim();
    }

    const now = this.nowMs();
    if (this._cachedToken.value && this._cachedToken.expiresAtMs - 60_000 > now) {
      return this._cachedToken.value;
    }

    if (this.serviceAccountPath) {
      const tokenResult = await this._fetchServiceAccountToken();
      this._cachedToken = {
        value: tokenResult.accessToken,
        expiresAtMs: now + tokenResult.expiresInSec * 1000
      };
      return this._cachedToken.value;
    }

    const res = await this.fetchImpl(METADATA_TOKEN_URL, {
      method: "GET",
      headers: { "Metadata-Flavor": "Google" },
      redirect: "error",
      signal: AbortSignal.timeout(this.timeoutMs)
    });
    if (!res.ok) {
      throw new Error(`Unable to obtain Google Cloud access token from metadata server (HTTP ${res.status}).`);
    }
    const body = await res.json();
    const accessToken = typeof body?.access_token === "string" ? body.access_token.trim() : "";
    const expiresInSec = Number.isFinite(body?.expires_in) ? body.expires_in : 300;
    if (!accessToken) {
      throw new Error("Metadata server returned an empty Google Cloud access token.");
    }
    this._cachedToken = {
      value: accessToken,
      expiresAtMs: now + expiresInSec * 1000
    };
    return accessToken;
  }

  async _fetchServiceAccountToken() {
    if (!this._serviceAccountCache) {
      const raw = await readFile(this.serviceAccountPath, "utf8");
      this._serviceAccountCache = JSON.parse(raw);
    }
    const { client_email: clientEmail, private_key: privateKey } = this._serviceAccountCache || {};
    if (!clientEmail || !privateKey) {
      throw new Error("Service account JSON is missing client_email or private_key.");
    }

    const iat = Math.floor(this.nowMs() / 1000);
    const exp = iat + 3600;
    const header = base64UrlJson({ alg: "RS256", typ: "JWT" });
    const claimSet = base64UrlJson({
      iss: clientEmail,
      scope: DATASTORE_SCOPE,
      aud: OAUTH_TOKEN_URL,
      iat,
      exp
    });
    const signingInput = `${header}.${claimSet}`;
    const signer = crypto.createSign("RSA-SHA256");
    signer.update(signingInput);
    signer.end();
    const signature = base64UrlEncode(signer.sign(privateKey));
    const assertion = `${signingInput}.${signature}`;

    const form = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion
    });
    const res = await this.fetchImpl(OAUTH_TOKEN_URL, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: form.toString(),
      redirect: "error",
      signal: AbortSignal.timeout(this.timeoutMs)
    });
    if (!res.ok) {
      throw new Error(`Google OAuth token exchange failed (HTTP ${res.status}).`);
    }
    const body = await res.json();
    const accessToken = typeof body?.access_token === "string" ? body.access_token.trim() : "";
    const expiresInSec = Number.isFinite(body?.expires_in) ? body.expires_in : 3600;
    if (!accessToken) {
      throw new Error("Google OAuth token exchange returned an empty access_token.");
    }
    return { accessToken, expiresInSec };
  }

  async _firestoreFetch(url, init = {}) {
    const token = await this._getAccessToken();
    return this.fetchImpl(url, {
      ...init,
      redirect: "error",
      signal: AbortSignal.timeout(this.timeoutMs),
      headers: {
        Authorization: `Bearer ${token}`,
        Accept: "application/json",
        ...(init.headers || {})
      }
    });
  }

  async getRecord(voiceId) {
    const cleanVoiceId = this._sanitizeVoiceDocId(voiceId);
    if (!cleanVoiceId) return null;
    const url = `${this._baseUrl}/${encodeURIComponent(this.collection)}/${encodeURIComponent(cleanVoiceId)}`;
    const res = await this._firestoreFetch(url, { method: "GET" });
    if (res.status === 404) {
      return null;
    }
    if (!res.ok) {
      throw new Error(`Firestore getRecord failed (HTTP ${res.status}).`);
    }
    const doc = await res.json();
    return parseFirestoreDocument(doc, cleanVoiceId);
  }

  async getOwnerUid(voiceId) {
    const rec = await this.getRecord(voiceId);
    return rec ? rec.ownerUid : null;
  }

  async getOwnerMap(voiceIds) {
    const cleanIds = Array.from(
      new Set(
        (Array.isArray(voiceIds) ? voiceIds : [])
          .map((id) => this._sanitizeVoiceDocId(id))
          .filter(Boolean)
      )
    );
    const result = new Map();
    if (cleanIds.length === 0) return result;

    const batchUrl = `${this._baseUrl}:batchGet`;
    for (let i = 0; i < cleanIds.length; i += 100) {
      const chunk = cleanIds.slice(i, i + 100);
      const documents = chunk.map(
        (id) => `${this._documentsRootPath}/${this.collection}/${id}`
      );
      const res = await this._firestoreFetch(batchUrl, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ documents })
      });
      if (!res.ok) {
        throw new Error(`Firestore batchGet failed (HTTP ${res.status}).`);
      }
      const rows = await res.json();
      if (Array.isArray(rows)) {
        for (const item of rows) {
          if (item && item.found) {
            const parsed = parseFirestoreDocument(item.found);
            if (parsed) {
              result.set(parsed.voiceId, parsed.ownerUid);
            }
          }
        }
      }
    }
    return result;
  }

  async setOwner(voiceId, ownerUid, metadata = {}) {
    const cleanVoiceId = this._sanitizeVoiceDocId(voiceId);
    const cleanOwnerUid = String(ownerUid || "").trim();
    if (!cleanVoiceId || !cleanOwnerUid) {
      throw new Error("Both voiceId and ownerUid are required to record voice ownership.");
    }
    const createdAtMs = Number.isFinite(metadata.createdAtMs) ? metadata.createdAtMs : this.nowMs();
    const cleanName = typeof metadata.name === "string" ? metadata.name.trim() : "";

    const docUrl = `${this._baseUrl}/${encodeURIComponent(this.collection)}/${encodeURIComponent(cleanVoiceId)}`;
    const res = await this._firestoreFetch(docUrl, {
      method: "PATCH",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        fields: {
          voiceId: { stringValue: cleanVoiceId },
          ownerUid: { stringValue: cleanOwnerUid },
          name: { stringValue: cleanName },
          createdAtMs: { integerValue: String(Math.trunc(createdAtMs)) }
        }
      })
    });
    if (!res.ok) {
      throw new Error(`Firestore setOwner failed (HTTP ${res.status}).`);
    }
    return {
      voiceId: cleanVoiceId,
      ownerUid: cleanOwnerUid,
      name: cleanName,
      createdAtMs
    };
  }

  async deleteVoice(voiceId) {
    const cleanVoiceId = this._sanitizeVoiceDocId(voiceId);
    if (!cleanVoiceId) return false;
    const docUrl = `${this._baseUrl}/${encodeURIComponent(this.collection)}/${encodeURIComponent(cleanVoiceId)}`;
    const res = await this._firestoreFetch(docUrl, { method: "DELETE" });
    if (res.status === 404) return false;
    if (!res.ok) {
      throw new Error(`Firestore deleteVoice failed (HTTP ${res.status}).`);
    }
    return true;
  }

  async listOwnedVoiceIds(ownerUid) {
    const cleanUid = String(ownerUid || "").trim();
    const result = new Set();
    if (!cleanUid) return result;

    const queryUrl = `${this._baseUrl}:runQuery`;
    const res = await this._firestoreFetch(queryUrl, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        structuredQuery: {
          from: [{ collectionId: this.collection }],
          where: {
            fieldFilter: {
              field: { fieldPath: "ownerUid" },
              op: "EQUAL",
              value: { stringValue: cleanUid }
            }
          }
        }
      })
    });
    if (!res.ok) {
      throw new Error(`Firestore listOwnedVoiceIds failed (HTTP ${res.status}).`);
    }
    const rows = await res.json();
    if (Array.isArray(rows)) {
      for (const row of rows) {
        if (row && row.document) {
          const parsed = parseFirestoreDocument(row.document);
          if (parsed && parsed.ownerUid === cleanUid) {
            result.add(parsed.voiceId);
          }
        }
      }
    }
    return result;
  }

  async isKnownCustomVoice(voiceId) {
    return (await this.getOwnerUid(voiceId)) !== null;
  }
}

function parseFirestoreDocument(doc, fallbackVoiceId = "") {
  if (!doc || typeof doc !== "object") return null;
  const fields = doc.fields && typeof doc.fields === "object" ? doc.fields : {};
  const docIdFromName = typeof doc.name === "string"
    ? decodeURIComponent(doc.name.split("/").pop() || "")
    : "";
  const voiceId = readStringField(fields.voiceId) || docIdFromName || fallbackVoiceId;
  const ownerUid = readStringField(fields.ownerUid);
  if (!voiceId || !ownerUid) return null;

  const createdRaw = fields.createdAtMs?.integerValue;
  const createdAtMs = createdRaw !== undefined ? Number.parseInt(String(createdRaw), 10) : 0;
  return {
    voiceId: voiceId.trim(),
    ownerUid: ownerUid.trim(),
    name: readStringField(fields.name),
    createdAtMs: Number.isFinite(createdAtMs) ? createdAtMs : 0
  };
}

function readStringField(fieldObj) {
  return fieldObj && typeof fieldObj.stringValue === "string" ? fieldObj.stringValue.trim() : "";
}

function base64UrlJson(obj) {
  return base64UrlEncode(Buffer.from(JSON.stringify(obj), "utf8"));
}

function base64UrlEncode(buf) {
  return Buffer.from(buf)
    .toString("base64")
    .replace(/=/g, "")
    .replace(/\+/g, "-")
    .replace(/\//g, "_");
}
