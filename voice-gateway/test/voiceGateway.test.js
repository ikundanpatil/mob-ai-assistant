import test from "node:test";
import assert from "node:assert/strict";
import crypto from "node:crypto";
import { mkdtemp, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";

import { loadConfig } from "../src/config.js";
import { FileOwnershipStore } from "../src/ownershipStore.js";
import { FirestoreOwnershipStore } from "../src/firestoreOwnershipStore.js";
import { createFirebaseVerifier } from "../src/firebaseVerify.js";
import {
  assertSafeUpstreamAudioUrl,
  createVoiceProviderService
} from "../src/elevenLabsService.js";
import { createVoiceGatewayApp } from "../src/app.js";

function b64url(input) {
  return Buffer.from(input)
    .toString("base64")
    .replace(/=/g, "")
    .replace(/\+/g, "-")
    .replace(/\//g, "_");
}

function signRs256Jwt(privateKey, header, payload) {
  const head = b64url(JSON.stringify(header));
  const body = b64url(JSON.stringify(payload));
  const signingInput = `${head}.${body}`;
  const signer = crypto.createSign("RSA-SHA256");
  signer.update(signingInput);
  signer.end();
  const sig = signer.sign(privateKey);
  return `${signingInput}.${b64url(sig)}`;
}

async function createTestHarness(overrides = {}) {
  const tempDir = await mkdtemp(path.join(os.tmpdir(), "mob-vg-test-"));
  const storePath = path.join(tempDir, "ownership.json");

  const idKeyPair = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const appCheckKeyPair = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const idPubPem = idKeyPair.publicKey.export({ type: "spki", format: "pem" });
  const appCheckJwk = {
    ...appCheckKeyPair.publicKey.export({ format: "jwk" }),
    kid: "ac-kid-1",
    use: "sig",
    alg: "RS256"
  };

  let fixedNowMs = 1_760_000_000_000;
  const nowSeconds = () => Math.floor(fixedNowMs / 1000);

  const config = loadConfig({
    FIREBASE_PROJECT_ID: "gen-lang-client-0015993644",
    FIREBASE_PROJECT_NUMBER: "248228130777",
    FIREBASE_ALLOWED_APP_IDS: "1:248228130777:android:72a4ecbd7d473b44ac73c8",
    ELEVENLABS_API_KEY: "el-secret-test-key",
    FISH_AUDIO_API_KEY: "fish-secret-test-key",
    ELEVENLABS_DEFAULT_VOICE_ID: "voice_premade_1",
    ALLOW_INSECURE_LOCAL_HTTP: "false",
    TRUST_PROXY: "true",
    VOICE_OWNERSHIP_STORE_PATH: storePath,
    RATE_LIMIT_MAX_REQUESTS: String(overrides.rateLimitMax ?? 50),
    RATE_LIMIT_WINDOW_MS: "60000",
    MAX_CLONE_FILE_BYTES: String(overrides.maxCloneFileBytes ?? 10 * 1024 * 1024),
    ...(overrides.env || {})
  });

  const authFetchCalls = [];
  const authFetchImpl = async (url) => {
    authFetchCalls.push(url);
    if (url.includes("securetoken")) {
      return new Response(JSON.stringify({ "id-kid-1": idPubPem }), {
        status: 200,
        headers: { "content-type": "application/json", "cache-control": "max-age=3600" }
      });
    }
    if (url.includes("firebaseappcheck")) {
      return new Response(JSON.stringify({ keys: [appCheckJwk] }), {
        status: 200,
        headers: { "content-type": "application/json", "cache-control": "max-age=3600" }
      });
    }
    throw new Error(`Unexpected auth fetch URL: ${url}`);
  };

  const defaultProviderFetch = async (url, init) => {
    if (overrides.upstreamHandler) {
      return overrides.upstreamHandler(url, init);
    }
    if (url.endsWith("/v1/single-use-token/realtime_scribe")) {
      return new Response(JSON.stringify({ token: "scribe_single_tok_1" }), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
    if (url.endsWith("/v1/voices")) {
      return new Response(
        JSON.stringify({
          voices: [
            {
              voice_id: "voice_premade_1",
              name: "Aria",
              category: "premade",
              description: "Warm assistant voice",
              preview_url: "https://storage.googleapis.com/eleven-public-prod/premade/aria.mp3"
            },
            {
              voice_id: "voice_user_a",
              name: "Asha Custom",
              category: "cloned",
              description: "User A clone",
              preview_url: "https://api.elevenlabs.io/v1/previews/user_a.mp3"
            },
            {
              voice_id: "voice_user_b",
              name: "Ravi Custom",
              category: "cloned",
              description: "User B clone",
              preview_url: "https://api.elevenlabs.io/v1/previews/user_b.mp3"
            },
            {
              voice_id: "voice_unowned_clone",
              name: "Orphan Clone",
              category: "cloned",
              description: "Not owned by caller"
            }
          ]
        }),
        { status: 200, headers: { "content-type": "application/json" } }
      );
    }
    if (url.includes("/v1/voices/add")) {
      return new Response(JSON.stringify({ voice_id: "voice_new_cloned" }), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
    if (url.includes("/v1/text-to-speech/")) {
      return new Response(Buffer.from([0x49, 0x44, 0x33, 0x03]), {
        status: 200,
        headers: { "content-type": "audio/mpeg" }
      });
    }
    if (url === "https://api.fish.audio/v1/tts") {
      return new Response(Buffer.from([0x49, 0x44, 0x33, 0x09]), {
        status: 200,
        headers: { "content-type": "audio/mpeg" }
      });
    }
    if (url.startsWith("https://api.elevenlabs.io/v1/voices/")) {
      const id = decodeURIComponent(url.split("/v1/voices/")[1]);
      if ((init?.method || "GET") === "DELETE") {
        return new Response(null, { status: 200 });
      }
      return new Response(
        JSON.stringify({
          voice_id: id,
          category: id.includes("premade") ? "premade" : "cloned",
          preview_url: `https://storage.googleapis.com/eleven-public-prod/${id}.mp3`
        }),
        { status: 200, headers: { "content-type": "application/json" } }
      );
    }
    if (url.startsWith("https://storage.googleapis.com/eleven-public-prod/")) {
      return new Response(Buffer.from([0x49, 0x44, 0x33, 0x08]), {
        status: 200,
        headers: { "content-type": "audio/mpeg" }
      });
    }
    return new Response(JSON.stringify({ error: "unhandled_mock_url" }), { status: 404 });
  };

  const ownershipStore = overrides.ownershipStore || new FileOwnershipStore(storePath);
  const verifier = createFirebaseVerifier({
    projectId: config.projectId,
    projectNumber: config.projectNumber,
    allowedAppIds: config.allowedAppIds,
    fetchImpl: authFetchImpl,
    nowSeconds
  });
  const providerService = createVoiceProviderService({
    config,
    ownershipStore,
    fetchImpl: defaultProviderFetch,
    nowMs: () => fixedNowMs
  });
  const { createServer } = createVoiceGatewayApp({
    config,
    verifier,
    providerService,
    nowMs: () => fixedNowMs
  });

  const server = createServer();
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const addr = server.address();
  const baseUrl = `http://127.0.0.1:${addr.port}`;

  function mintIdToken(uid = "uid-A", extra = {}) {
    const now = nowSeconds();
    return signRs256Jwt(
      idKeyPair.privateKey,
      { alg: "RS256", kid: "id-kid-1", typ: "JWT" },
      {
        iss: `https://securetoken.google.com/${config.projectId}`,
        aud: config.projectId,
        sub: uid,
        user_id: uid,
        email: `${uid}@example.com`,
        email_verified: true,
        iat: now - 10,
        auth_time: now - 10,
        exp: now + 3600,
        ...extra
      }
    );
  }

  function mintAppCheckToken(appId = config.allowedAppIds[0], extra = {}) {
    const now = nowSeconds();
    return signRs256Jwt(
      appCheckKeyPair.privateKey,
      { alg: "RS256", kid: "ac-kid-1", typ: "JWT" },
      {
        iss: `https://firebaseappcheck.googleapis.com/${config.projectNumber}`,
        aud: [`projects/${config.projectNumber}`, `projects/${config.projectId}`],
        sub: appId,
        iat: now - 10,
        exp: now + 1800,
        ...extra
      }
    );
  }

  async function cleanup() {
    await new Promise((resolve) => server.close(resolve));
    await rm(tempDir, { recursive: true, force: true });
  }

  return {
    baseUrl,
    config,
    ownershipStore,
    authFetchCalls,
    mintIdToken,
    mintAppCheckToken,
    advanceMs: (delta) => {
      fixedNowMs += delta;
    },
    cleanup
  };
}

test("enforces HTTPS via proxy header and serves safe health check without secret leaks", async () => {
  const h = await createTestHarness();
  try {
    const plainHttp = await fetch(`${h.baseUrl}/health`);
    assert.equal(plainHttp.status, 426);

    const httpsRes = await fetch(`${h.baseUrl}/health`, {
      headers: { "x-forwarded-proto": "https" }
    });
    assert.equal(httpsRes.status, 200);
    const bodyText = await httpsRes.text();
    const json = JSON.parse(bodyText);
    assert.equal(json.status, "ok");
    assert.equal(json.elevenLabsConfigured, true);
    assert.equal(json.fishAudioConfigured, true);
    assert.equal(bodyText.includes("el-secret-test-key"), false);
    assert.equal(bodyText.includes("fish-secret-test-key"), false);
  } finally {
    await h.cleanup();
  }
});

test("verifies Firebase ID token and App Check RS256 signatures and rejects missing, expired, or disallowed tokens", async () => {
  const h = await createTestHarness();
  try {
    const headersBase = { "x-forwarded-proto": "https" };

    // Missing ID token -> 401
    const noAuth = await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersBase });
    assert.equal(noAuth.status, 401);

    // Expired ID token -> 401
    const expiredId = h.mintIdToken("uid-A", { exp: Math.floor(1_760_000_000_000 / 1000) - 300 });
    const expiredRes = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        ...headersBase,
        authorization: `Bearer ${expiredId}`,
        "x-firebase-appcheck": h.mintAppCheckToken()
      }
    });
    assert.equal(expiredRes.status, 401);

    // Valid ID token + missing App Check -> 403 with X-Mob-Auth-Reason: app_check
    const validId = h.mintIdToken("uid-A");
    const noAppCheck = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: { ...headersBase, authorization: `Bearer ${validId}` }
    });
    assert.equal(noAppCheck.status, 403);
    assert.equal(noAppCheck.headers.get("x-mob-auth-reason"), "app_check");

    // Wrong App ID in App Check -> 403
    const wrongAppCheck = h.mintAppCheckToken("1:999999:android:rogueapp");
    const wrongAppRes = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        ...headersBase,
        authorization: `Bearer ${validId}`,
        "x-firebase-appcheck": wrongAppCheck
      }
    });
    assert.equal(wrongAppRes.status, 403);
    assert.equal(wrongAppRes.headers.get("x-mob-auth-reason"), "app_check");

    // Valid ID token + Valid App Check -> 200 (and key caches are reused across calls)
    const ok1 = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        ...headersBase,
        authorization: `Bearer ${validId}`,
        "x-firebase-appcheck": h.mintAppCheckToken()
      }
    });
    assert.equal(ok1.status, 200);
    const fetchesAfterFirst = h.authFetchCalls.length;

    const ok2 = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        ...headersBase,
        authorization: `Bearer ${validId}`,
        "x-firebase-appcheck": h.mintAppCheckToken()
      }
    });
    assert.equal(ok2.status, 200);
    assert.equal(h.authFetchCalls.length, fetchesAfterFirst);
  } finally {
    await h.cleanup();
  }
});

test("STT token, voice catalog per-user isolation, preview proxy, TTS, cloning, and delete enforce ownership", async () => {
  let capturedUpstreamHeaders = null;
  let capturedFishHeaders = null;
  const h = await createTestHarness({
    upstreamHandler: async (url, init) => {
      if (url.endsWith("/v1/single-use-token/realtime_scribe")) {
        capturedUpstreamHeaders = init?.headers;
        return new Response(JSON.stringify({ token: "scribe_single_tok_1" }), {
          status: 200,
          headers: { "content-type": "application/json" }
        });
      }
      if (url === "https://api.fish.audio/v1/tts") {
        capturedFishHeaders = init?.headers;
        return new Response(Buffer.from([0x49, 0x44, 0x33, 0x05]), {
          status: 200,
          headers: { "content-type": "audio/mpeg" }
        });
      }
      if (url.endsWith("/v1/voices")) {
        return new Response(
          JSON.stringify({
            voices: [
              { voice_id: "voice_premade_1", name: "Aria", category: "premade", description: "Warm", preview_url: "https://storage.googleapis.com/eleven-public-prod/premade.mp3" },
              { voice_id: "voice_user_a", name: "Asha Custom", category: "cloned" },
              { voice_id: "voice_user_b", name: "Ravi Custom", category: "cloned" },
              { voice_id: "voice_unowned_clone", name: "Orphan", category: "cloned" }
            ]
          }),
          { status: 200, headers: { "content-type": "application/json" } }
        );
      }
      if (url.startsWith("https://api.elevenlabs.io/v1/voices/")) {
        const id = decodeURIComponent(url.split("/v1/voices/")[1]);
        if ((init?.method || "GET") === "DELETE") {
          return new Response(null, { status: 200 });
        }
        return new Response(
          JSON.stringify({
            voice_id: id,
            category: id === "voice_premade_1" ? "premade" : "cloned",
            preview_url: `https://storage.googleapis.com/eleven-public-prod/${id}.mp3`
          }),
          { status: 200, headers: { "content-type": "application/json" } }
        );
      }
      if (url.includes("/v1/text-to-speech/")) {
        return new Response(Buffer.from([0x49, 0x44, 0x33, 0x06]), {
          status: 200,
          headers: { "content-type": "audio/mpeg" }
        });
      }
      if (url.startsWith("https://storage.googleapis.com/eleven-public-prod/")) {
        return new Response(Buffer.from([0x49, 0x44, 0x33, 0x07]), {
          status: 200,
          headers: { "content-type": "audio/mpeg" }
        });
      }
      return new Response("not found", { status: 404 });
    }
  });

  try {
    await h.ownershipStore.setOwner("voice_user_a", "uid-A", { name: "Asha Custom" });
    await h.ownershipStore.setOwner("voice_user_b", "uid-B", { name: "Ravi Custom" });

    const headersA = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${h.mintIdToken("uid-A")}`,
      "x-firebase-appcheck": h.mintAppCheckToken()
    };
    const headersB = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${h.mintIdToken("uid-B")}`,
      "x-firebase-appcheck": h.mintAppCheckToken()
    };

    // 1. STT token injection stays server-side & returns wss://
    const sttRes = await fetch(`${h.baseUrl}/v1/voice/stt-token`, {
      method: "POST",
      headers: { ...headersA, "content-type": "application/json" },
      body: JSON.stringify({ provider: "elevenlabs", language: "en-IN" })
    });
    assert.equal(sttRes.status, 200);
    const sttJson = await sttRes.json();
    assert.equal(sttJson.token, "scribe_single_tok_1");
    assert.equal(sttJson.wsUrl.startsWith("wss://api.elevenlabs.io/"), true);
    assert.equal(capturedUpstreamHeaders["xi-api-key"], "el-secret-test-key");

    // 2. Catalog strictly filters custom voices per user
    const catA = await (await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersA })).json();
    assert.deepEqual(
      catA.voices.map((v) => v.voiceId),
      ["voice_premade_1", "voice_user_a"]
    );
    const catB = await (await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersB })).json();
    assert.deepEqual(
      catB.voices.map((v) => v.voiceId),
      ["voice_premade_1", "voice_user_b"]
    );

    // 3. User B cannot synthesize TTS, preview, or delete User A's voice (all 403 voice_forbidden)
    const forbiddenTts = await fetch(`${h.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...headersB, "content-type": "application/json" },
      body: JSON.stringify({ provider: "elevenlabs", text: "Hi", language: "en-US", speechRate: 1.0, voiceId: "voice_user_a" })
    });
    assert.equal(forbiddenTts.status, 403);
    assert.equal(forbiddenTts.headers.get("x-mob-auth-reason"), "voice_forbidden");

    const forbiddenPreview = await fetch(`${h.baseUrl}/v1/voice/previews/voice_user_a`, {
      headers: headersB
    });
    assert.equal(forbiddenPreview.status, 403);
    assert.equal(forbiddenPreview.headers.get("x-mob-auth-reason"), "voice_forbidden");

    const forbiddenDelete = await fetch(`${h.baseUrl}/v1/voice/voice_user_a`, {
      method: "DELETE",
      headers: headersB
    });
    assert.equal(forbiddenDelete.status, 403);
    assert.equal(forbiddenDelete.headers.get("x-mob-auth-reason"), "voice_forbidden");

    // 4. Premade deletion is also rejected (403) while User A's own TTS, preview & delete succeed
    const premadeDelete = await fetch(`${h.baseUrl}/v1/voice/voice_premade_1`, {
      method: "DELETE",
      headers: headersA
    });
    assert.equal(premadeDelete.status, 403);

    const ownTts = await fetch(`${h.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...headersA, "content-type": "application/json" },
      body: JSON.stringify({ provider: "elevenlabs", text: "Hello", language: "en-US", speechRate: 1.0, voiceId: "voice_user_a" })
    });
    assert.equal(ownTts.status, 200);
    assert.equal(ownTts.headers.get("content-type"), "audio/mpeg");

    const ownPreview = await fetch(`${h.baseUrl}/v1/voice/previews/voice_user_a`, { headers: headersA });
    assert.equal(ownPreview.status, 200);
    assert.equal(ownPreview.headers.get("content-type"), "audio/mpeg");

    const fishTts = await fetch(`${h.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...headersA, "content-type": "application/json" },
      body: JSON.stringify({ provider: "fish_audio", text: "Hello Fish", language: "en-US", speechRate: 1.0 })
    });
    assert.equal(fishTts.status, 200);
    assert.equal(capturedFishHeaders.authorization, "Bearer fish-secret-test-key");

    const ownDelete = await fetch(`${h.baseUrl}/v1/voice/voice_user_a`, {
      method: "DELETE",
      headers: headersA
    });
    assert.equal(ownDelete.status, 204);
    assert.equal(await h.ownershipStore.getOwnerUid("voice_user_a"), null);
  } finally {
    await h.cleanup();
  }
});

test("multipart cloning validates consent, size limits (413), MIME, and runs compensating delete if persistence fails", async () => {
  let deleteTriggeredFor = null;
  const failingStore = new FileOwnershipStore(path.join(os.tmpdir(), "ignored.json"));
  failingStore.setOwner = async () => {
    throw new Error("Simulated disk write failure");
  };

  const h = await createTestHarness({
    maxCloneFileBytes: 4096,
    ownershipStore: failingStore,
    upstreamHandler: async (url, init) => {
      if (url.endsWith("/v1/voices/add")) {
        return new Response(JSON.stringify({ voice_id: "voice_orphan_check" }), {
          status: 200,
          headers: { "content-type": "application/json" }
        });
      }
      if (url.startsWith("https://api.elevenlabs.io/v1/voices/") && init?.method === "DELETE") {
        deleteTriggeredFor = decodeURIComponent(url.split("/v1/voices/")[1]);
        return new Response(null, { status: 200 });
      }
      return new Response(null, { status: 404 });
    }
  });

  try {
    const headersA = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${h.mintIdToken("uid-A")}`,
      "x-firebase-appcheck": h.mintAppCheckToken()
    };

    // Oversized upload -> 413
    const hugeForm = new FormData();
    hugeForm.append("name", "TooBig");
    hugeForm.append("speakerConsentConfirmed", "true");
    hugeForm.append("file", new Blob([Buffer.alloc(5000, 0x41)], { type: "audio/mp4" }), "huge.m4a");
    const res413 = await fetch(`${h.baseUrl}/v1/voice/clone`, {
      method: "POST",
      headers: headersA,
      body: hugeForm
    });
    assert.equal(res413.status, 413);

    // Missing consent -> 400
    const noConsentForm = new FormData();
    noConsentForm.append("name", "NoConsent");
    noConsentForm.append("speakerConsentConfirmed", "false");
    noConsentForm.append("file", new Blob([Buffer.alloc(2048, 0x42)], { type: "audio/mp4" }), "ok.m4a");
    const res400 = await fetch(`${h.baseUrl}/v1/voice/clone`, {
      method: "POST",
      headers: headersA,
      body: noConsentForm
    });
    assert.equal(res400.status, 400);

    // Ownership store failure triggers compensating upstream DELETE
    const validForm = new FormData();
    validForm.append("name", "RollbackVoice");
    validForm.append("speakerConsentConfirmed", "true");
    validForm.append("file", new Blob([Buffer.alloc(2048, 0x43)], { type: "audio/mp4" }), "ok.m4a");
    const res500 = await fetch(`${h.baseUrl}/v1/voice/clone`, {
      method: "POST",
      headers: headersA,
      body: validForm
    });
    assert.equal(res500.status, 500);
    assert.equal(deleteTriggeredFor, "voice_orphan_check");
  } finally {
    await h.cleanup();
  }
});

test("successful clone persists ownership and survives fresh FileOwnershipStore reload; rate limit returns 429", async () => {
  const h = await createTestHarness({ rateLimitMax: 3 });
  try {
    const headersA = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${h.mintIdToken("uid-A")}`,
      "x-firebase-appcheck": h.mintAppCheckToken()
    };

    const form = new FormData();
    form.append("name", "Kundan Studio");
    form.append("description", "Clear voice");
    form.append("speakerConsentConfirmed", "true");
    form.append("file", new Blob([Buffer.alloc(2048, 0x55)], { type: "audio/mp4" }), "sample.m4a");

    const res1 = await fetch(`${h.baseUrl}/v1/voice/clone`, {
      method: "POST",
      headers: headersA,
      body: form
    });
    assert.equal(res1.status, 201);
    const created = await res1.json();
    assert.equal(created.voice.voiceId, "voice_new_cloned");
    assert.equal(created.voice.ownerUid, "uid-A");
    assert.equal(created.voice.previewUrl, "/v1/voice/previews/voice_new_cloned");

    // Reopen FileOwnershipStore from disk to confirm durable persistence
    const reloadedStore = new FileOwnershipStore(h.config.ownershipStorePath);
    assert.equal(await reloadedStore.getOwnerUid("voice_new_cloned"), "uid-A");

    // Trigger rate limit (calls 2 & 3 succeed, call 4 returns 429 + Retry-After)
    await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersA });
    await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersA });
    const limited = await fetch(`${h.baseUrl}/v1/voice/voices`, { headers: headersA });
    assert.equal(limited.status, 429);
    assert.ok(limited.headers.get("retry-after"));
  } finally {
    await h.cleanup();
  }
});

test("assertSafeUpstreamAudioUrl blocks SSRF targets (loopback, metadata IP, plain HTTP, disallowed host)", () => {
  assert.throws(() => assertSafeUpstreamAudioUrl("http://storage.googleapis.com/a.mp3"), /HTTPS/);
  assert.throws(() => assertSafeUpstreamAudioUrl("https://127.0.0.1/secret.mp3"), /not allowlisted/);
  assert.throws(() => assertSafeUpstreamAudioUrl("https://169.254.169.254/latest/meta-data/"), /not allowlisted/);
  assert.throws(() => assertSafeUpstreamAudioUrl("https://localhost/audio.mp3"), /not allowlisted/);
  assert.throws(() => assertSafeUpstreamAudioUrl("https://evil.example.com/audio.mp3"), /not allowlisted/);
  assert.equal(
    assertSafeUpstreamAudioUrl("https://storage.googleapis.com/eleven-public-prod/premade.mp3"),
    "https://storage.googleapis.com/eleven-public-prod/premade.mp3"
  );
});

test("FirestoreOwnershipStore persists, queries, batch-reads, and deletes records via Firestore REST API", async () => {
  const docs = new Map();
  let metadataCalls = 0;

  const mockFetch = async (url, init = {}) => {
    if (url.startsWith("http://metadata.google.internal/")) {
      metadataCalls += 1;
      assert.equal(init.headers?.["Metadata-Flavor"], "Google");
      return new Response(JSON.stringify({ access_token: "gcp-meta-tok", expires_in: 3600 }), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }

    assert.equal(init.headers?.Authorization, "Bearer gcp-meta-tok");
    const method = (init.method || "GET").toUpperCase();

    if (url.endsWith(":batchGet") && method === "POST") {
      const { documents } = JSON.parse(init.body);
      const rows = documents.map((docPath) => {
        const id = decodeURIComponent(docPath.split("/").pop() || "");
        const rec = docs.get(id);
        return rec ? { found: rec } : { missing: docPath };
      });
      return new Response(JSON.stringify(rows), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }

    if (url.endsWith(":runQuery") && method === "POST") {
      const q = JSON.parse(init.body);
      const targetUid = q.structuredQuery.where.fieldFilter.value.stringValue;
      const rows = [];
      for (const rec of docs.values()) {
        if (rec.fields.ownerUid.stringValue === targetUid) {
          rows.push({ document: rec });
        }
      }
      return new Response(JSON.stringify(rows.length ? rows : [{}]), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }

    const docId = decodeURIComponent(url.split("/").pop() || "");
    if (method === "PATCH") {
      const parsed = JSON.parse(init.body);
      const docObj = {
        name: `projects/gen-lang-client-0015993644/databases/test-db/documents/voice_ownership/${docId}`,
        fields: parsed.fields
      };
      docs.set(docId, docObj);
      return new Response(JSON.stringify(docObj), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
    if (method === "GET") {
      const existing = docs.get(docId);
      if (!existing) {
        return new Response(JSON.stringify({ error: { code: 404 } }), { status: 404 });
      }
      return new Response(JSON.stringify(existing), {
        status: 200,
        headers: { "content-type": "application/json" }
      });
    }
    if (method === "DELETE") {
      const existed = docs.delete(docId);
      return new Response(null, { status: existed ? 200 : 404 });
    }
    return new Response("bad mock", { status: 500 });
  };

  const store = new FirestoreOwnershipStore({
    projectId: "gen-lang-client-0015993644",
    databaseId: "test-db",
    collection: "voice_ownership",
    fetchImpl: mockFetch,
    nowMs: () => 1_760_000_000_000
  });

  await store.setOwner("v_a1", "uid-A", { name: "Alpha" });
  await store.setOwner("v_b1", "uid-B", { name: "Beta" });

  assert.equal(await store.getOwnerUid("v_a1"), "uid-A");
  assert.equal(await store.getOwnerUid("v_missing"), null);
  assert.equal(await store.isKnownCustomVoice("v_b1"), true);

  const ownedByA = await store.listOwnedVoiceIds("uid-A");
  assert.deepEqual(Array.from(ownedByA), ["v_a1"]);

  const ownerMap = await store.getOwnerMap(["v_a1", "v_b1", "v_premade"]);
  assert.equal(ownerMap.get("v_a1"), "uid-A");
  assert.equal(ownerMap.get("v_b1"), "uid-B");
  assert.equal(ownerMap.has("v_premade"), false);

  assert.equal(await store.deleteVoice("v_a1"), true);
  assert.equal(await store.deleteVoice("v_a1"), false);
  assert.equal(await store.getOwnerUid("v_a1"), null);
  // Metadata access token cached across calls
  assert.equal(metadataCalls, 1);
});

test("App Check verifier fails closed when allowedAppIds is empty", async () => {
  const keyPair = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = { ...keyPair.publicKey.export({ format: "jwk" }), kid: "k1", use: "sig", alg: "RS256" };
  const nowSec = Math.floor(1_760_000_000_000 / 1000);
  const verifier = createFirebaseVerifier({
    projectId: "gen-lang-client-0015993644",
    projectNumber: "248228130777",
    allowedAppIds: [],
    nowSeconds: () => nowSec,
    fetchImpl: async () =>
      new Response(JSON.stringify({ keys: [jwk] }), {
        status: 200,
        headers: { "content-type": "application/json", "cache-control": "max-age=3600" }
      })
  });
  const tok = signRs256Jwt(
    keyPair.privateKey,
    { alg: "RS256", kid: "k1", typ: "JWT" },
    {
      iss: "https://firebaseappcheck.googleapis.com/248228130777",
      aud: ["projects/248228130777"],
      sub: "1:248228130777:android:72a4ecbd7d473b44ac73c8",
      iat: nowSec - 5,
      exp: nowSec + 600
    }
  );
  await assert.rejects(() => verifier.verifyAppCheckToken(tok), (err) => err.code === "app_check_app_not_allowed");
});

test("loadConfig defaults align with gen-lang-client-0015993644 and preserve env overrides", () => {
  const defaults = loadConfig({});
  assert.equal(defaults.projectId, "gen-lang-client-0015993644");
  assert.equal(defaults.projectNumber, "248228130777");
  assert.deepEqual(defaults.allowedAppIds, ["1:248228130777:android:72a4ecbd7d473b44ac73c8"]);
  assert.equal(defaults.firestoreDatabaseId, "(default)");

  const overridden = loadConfig({
    FIREBASE_PROJECT_ID: "custom-proj",
    FIREBASE_PROJECT_NUMBER: "999888777",
    FIREBASE_ALLOWED_APP_IDS: "1:999888777:android:aaa, 1:999888777:android:bbb",
    FIRESTORE_DATABASE_ID: "custom-db"
  });
  assert.equal(overridden.projectId, "custom-proj");
  assert.equal(overridden.projectNumber, "999888777");
  assert.deepEqual(overridden.allowedAppIds, ["1:999888777:android:aaa", "1:999888777:android:bbb"]);
  assert.equal(overridden.firestoreDatabaseId, "custom-db");
});

test("Firebase Auth and App Check reject tokens issued for a different project", async () => {
  const h = await createTestHarness();
  try {
    const wrongProjectIdToken = h.mintIdToken("uid-A", {
      iss: "https://securetoken.google.com/gen-lang-client-0221832350",
      aud: "gen-lang-client-0221832350"
    });
    const badIdRes = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        "x-forwarded-proto": "https",
        authorization: `Bearer ${wrongProjectIdToken}`,
        "x-firebase-appcheck": h.mintAppCheckToken()
      }
    });
    assert.equal(badIdRes.status, 401);

    const wrongProjectAppCheck = h.mintAppCheckToken("1:538723653514:android:e1f1c81080553fc9c05a73", {
      iss: "https://firebaseappcheck.googleapis.com/538723653514",
      aud: ["projects/538723653514", "projects/gen-lang-client-0221832350"]
    });
    const badAcRes = await fetch(`${h.baseUrl}/v1/voice/voices`, {
      headers: {
        "x-forwarded-proto": "https",
        authorization: `Bearer ${h.mintIdToken("uid-A")}`,
        "x-firebase-appcheck": wrongProjectAppCheck
      }
    });
    assert.equal(badAcRes.status, 403);
    assert.equal(badAcRes.headers.get("x-mob-auth-reason"), "app_check");
  } finally {
    await h.cleanup();
  }
});

test("ELEVENLABS_API_KEY and ELEVENLABS_DEFAULT_VOICE are optional without hardcoded fallbacks or Fish Audio requirement", async () => {
  const bareConfig = loadConfig({});
  assert.equal(bareConfig.elevenLabsApiKey, "");
  assert.equal(bareConfig.elevenLabsDefaultVoiceId, "");
  assert.equal(bareConfig.fishAudioApiKey, "");

  const aliasConfig = loadConfig({ ELEVENLABS_DEFAULT_VOICE: "voice_alias_1" });
  assert.equal(aliasConfig.elevenLabsDefaultVoiceId, "voice_alias_1");

  // 1. Server starts and serves /health cleanly when ELEVENLABS_API_KEY and ELEVENLABS_DEFAULT_VOICE_ID are omitted
  const noKeysHarness = await createTestHarness({
    env: {
      ELEVENLABS_API_KEY: "",
      ELEVENLABS_DEFAULT_VOICE_ID: "",
      FISH_AUDIO_API_KEY: ""
    }
  });
  try {
    const healthRes = await fetch(`${noKeysHarness.baseUrl}/health`, {
      headers: { "x-forwarded-proto": "https" }
    });
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.elevenLabsConfigured, false);
    assert.equal(healthJson.elevenLabsDefaultVoiceConfigured, false);
    assert.equal(healthJson.fishAudioConfigured, false);

    const authHeaders = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${noKeysHarness.mintIdToken("uid-dev")}`,
      "x-firebase-appcheck": noKeysHarness.mintAppCheckToken()
    };

    const sttRes = await fetch(`${noKeysHarness.baseUrl}/v1/voice/stt-token`, {
      method: "POST",
      headers: { ...authHeaders, "content-type": "application/json" },
      body: JSON.stringify({ language: "en-US" })
    });
    assert.equal(sttRes.status, 503);
    assert.equal((await sttRes.json()).error, "provider_not_configured");

    const voicesRes = await fetch(`${noKeysHarness.baseUrl}/v1/voice/voices`, {
      headers: authHeaders
    });
    assert.equal(voicesRes.status, 503);
    assert.equal((await voicesRes.json()).error, "provider_not_configured");

    const ttsRes = await fetch(`${noKeysHarness.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...authHeaders, "content-type": "application/json" },
      body: JSON.stringify({ provider: "elevenlabs", text: "Hello", language: "en-US", speechRate: 1.0 })
    });
    assert.equal(ttsRes.status, 503);
    assert.equal((await ttsRes.json()).error, "provider_not_configured");
  } finally {
    await noKeysHarness.cleanup();
  }

  // 2. With ELEVENLABS_API_KEY present but ELEVENLABS_DEFAULT_VOICE_ID unset, default TTS returns 503 default_voice_not_configured
  //    while explicit personal/catalog voiceId continues working.
  const noDefaultVoiceHarness = await createTestHarness({
    env: {
      ELEVENLABS_API_KEY: "el-secret-test-key",
      ELEVENLABS_DEFAULT_VOICE_ID: "",
      FISH_AUDIO_API_KEY: ""
    }
  });
  try {
    const authHeaders = {
      "x-forwarded-proto": "https",
      authorization: `Bearer ${noDefaultVoiceHarness.mintIdToken("uid-dev")}`,
      "x-firebase-appcheck": noDefaultVoiceHarness.mintAppCheckToken()
    };

    const noDefaultRes = await fetch(`${noDefaultVoiceHarness.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...authHeaders, "content-type": "application/json" },
      body: JSON.stringify({ provider: "elevenlabs", text: "Hello", language: "en-US", speechRate: 1.0 })
    });
    assert.equal(noDefaultRes.status, 503);
    assert.equal((await noDefaultRes.json()).error, "default_voice_not_configured");

    const explicitVoiceRes = await fetch(`${noDefaultVoiceHarness.baseUrl}/v1/voice/tts`, {
      method: "POST",
      headers: { ...authHeaders, "content-type": "application/json" },
      body: JSON.stringify({
        provider: "elevenlabs",
        text: "Hello",
        language: "en-US",
        speechRate: 1.0,
        voiceId: "voice_premade_1"
      })
    });
    assert.equal(explicitVoiceRes.status, 200);
    assert.equal(explicitVoiceRes.headers.get("content-type"), "audio/mpeg");
  } finally {
    await noDefaultVoiceHarness.cleanup();
  }
});
