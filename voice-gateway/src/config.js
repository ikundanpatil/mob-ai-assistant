import path from "node:path";

export function loadConfig(env = process.env) {
  const projectId = (env.FIREBASE_PROJECT_ID || "gen-lang-client-0221832350").trim();
  const projectNumber = (env.FIREBASE_PROJECT_NUMBER || "538723653514").trim();
  const rawAppIds = (
    env.FIREBASE_ALLOWED_APP_IDS || "1:538723653514:android:e1f1c81080553fc9c05a73"
  )
    .split(",")
    .map((id) => id.trim())
    .filter(Boolean);

  return {
    port: parsePositiveInt(env.PORT, 8080),
    projectId,
    projectNumber,
    allowedAppIds: rawAppIds,
    elevenLabsApiKey: (env.ELEVENLABS_API_KEY || "").trim(),
    fishAudioApiKey: (env.FISH_AUDIO_API_KEY || "").trim(),
    elevenLabsDefaultVoiceId: (env.ELEVENLABS_DEFAULT_VOICE_ID || env.ELEVENLABS_DEFAULT_VOICE || "").trim(),
    elevenLabsTtsModel: (env.ELEVENLABS_TTS_MODEL || "eleven_multilingual_v2").trim(),
    fishAudioModel: (env.FISH_AUDIO_MODEL || "speech-1.6").trim(),
    allowInsecureLocalHttp: parseBoolean(env.ALLOW_INSECURE_LOCAL_HTTP, false),
    trustProxy: parseBoolean(env.TRUST_PROXY, true),
    ownershipStoreMode: parseStoreMode(env.OWNERSHIP_STORE_MODE),
    ownershipStorePath: path.resolve(
      (env.VOICE_OWNERSHIP_STORE_PATH || "./data/voice-ownership.json").trim()
    ),
    firestoreDatabaseId: (
      env.FIRESTORE_DATABASE_ID || "ai-studio-android-mobaiass-cac70b53-6075-4fa7-a947-53723618ed88"
    ).trim(),
    firestoreCollection: (env.VOICE_OWNERSHIP_COLLECTION || "voice_ownership").trim(),
    serviceAccountPath: (env.GOOGLE_APPLICATION_CREDENTIALS || "").trim(),
    rateLimitMaxRequests: parsePositiveInt(env.RATE_LIMIT_MAX_REQUESTS, 60),
    rateLimitWindowMs: parsePositiveInt(env.RATE_LIMIT_WINDOW_MS, 60_000),
    upstreamTimeoutMs: parsePositiveInt(env.UPSTREAM_TIMEOUT_MS, 25_000),
    maxCloneFileBytes: parsePositiveInt(env.MAX_CLONE_FILE_BYTES, 10 * 1024 * 1024)
  };
}

function parseStoreMode(raw) {
  const normalized = String(raw || "file").trim().toLowerCase();
  return normalized === "firestore" ? "firestore" : "file";
}

function parsePositiveInt(raw, fallback) {
  const n = Number.parseInt(String(raw ?? ""), 10);
  return Number.isFinite(n) && n > 0 ? n : fallback;
}

function parseBoolean(raw, fallback) {
  if (raw === undefined || raw === null || String(raw).trim() === "") {
    return fallback;
  }
  const normalized = String(raw).trim().toLowerCase();
  if (normalized === "true" || normalized === "1" || normalized === "yes") return true;
  if (normalized === "false" || normalized === "0" || normalized === "no") return false;
  return fallback;
}
