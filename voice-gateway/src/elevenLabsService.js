import { isIP } from "node:net";

const ELEVENLABS_BASE_URL = "https://api.elevenlabs.io";
const FISH_AUDIO_BASE_URL = "https://api.fish.audio";

const ALLOWED_AUDIO_MIMES = new Set([
  "audio/mpeg",
  "audio/mp3",
  "audio/wav",
  "audio/x-wav",
  "audio/wave",
  "audio/vnd.wave",
  "audio/mp4",
  "audio/m4a",
  "audio/x-m4a",
  "audio/aac",
  "audio/aacp",
  "audio/ogg",
  "audio/opus",
  "audio/flac",
  "audio/x-flac",
  "audio/webm"
]);

export class GatewayServiceError extends Error {
  constructor(statusCode, code, message, extra = {}) {
    super(message);
    this.name = "GatewayServiceError";
    this.statusCode = statusCode;
    this.code = code;
    this.reasonHeader = extra.reasonHeader || null;
    this.retryAfterSeconds = extra.retryAfterSeconds ?? null;
  }
}

export function isAllowedPreviewHost(hostname) {
  const host = String(hostname || "").trim().toLowerCase();
  if (!host || isDisallowedIpOrHost(host)) return false;
  return (
    host === "api.elevenlabs.io" ||
    host.endsWith(".elevenlabs.io") ||
    host === "storage.googleapis.com" ||
    host.endsWith(".storage.googleapis.com")
  );
}

export function assertSafeUpstreamAudioUrl(rawUrl) {
  let parsed;
  try {
    parsed = new URL(String(rawUrl || "").trim());
  } catch {
    throw new GatewayServiceError(502, "invalid_upstream_preview_url", "Upstream voice preview URL is invalid.");
  }
  if (parsed.protocol !== "https:" || parsed.username || parsed.password) {
    throw new GatewayServiceError(502, "insecure_upstream_preview_url", "Upstream voice preview URL must use HTTPS.");
  }
  if (!isAllowedPreviewHost(parsed.hostname)) {
    throw new GatewayServiceError(502, "disallowed_upstream_preview_host", "Upstream voice preview host is not allowlisted.");
  }
  return parsed.toString();
}

function isDisallowedIpOrHost(host) {
  if (host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) {
    return true;
  }
  const cleanHost = host.startsWith("[") && host.endsWith("]") ? host.slice(1, -1) : host;
  const ipVersion = isIP(cleanHost);
  if (ipVersion === 4) {
    const parts = cleanHost.split(".").map((n) => Number.parseInt(n, 10));
    if (parts.length !== 4 || parts.some(Number.isNaN)) return true;
    const [a, b] = parts;
    if (a === 0 || a === 10 || a === 127) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    return false;
  }
  if (ipVersion === 6) {
    const lower = cleanHost.toLowerCase();
    if (lower === "::1" || lower === "::" || lower.startsWith("fe80:") || lower.startsWith("fc") || lower.startsWith("fd")) {
      return true;
    }
    return false;
  }
  return false;
}

export function createVoiceProviderService(options) {
  const {
    config,
    ownershipStore,
    fetchImpl = fetch,
    nowMs = () => Date.now()
  } = options;

  function requireElevenLabsKey() {
    if (!config.elevenLabsApiKey) {
      throw new GatewayServiceError(
        503,
        "provider_not_configured",
        "ElevenLabs API key is not configured on the Voice Gateway server."
      );
    }
    return config.elevenLabsApiKey;
  }

  function requireFishAudioKey() {
    if (!config.fishAudioApiKey) {
      throw new GatewayServiceError(
        503,
        "provider_not_configured",
        "Fish Audio API key is not configured on the Voice Gateway server."
      );
    }
    return config.fishAudioApiKey;
  }

  async function upstreamFetch(url, init) {
    let response;
    try {
      response = await fetchImpl(url, {
        ...init,
        redirect: "error",
        signal: AbortSignal.timeout(config.upstreamTimeoutMs)
      });
    } catch (err) {
      if (err && (err.name === "TimeoutError" || err.name === "AbortError")) {
        throw new GatewayServiceError(504, "upstream_timeout", "Voice provider request timed out.");
      }
      throw new GatewayServiceError(502, "upstream_unreachable", "Unable to reach upstream voice provider.");
    }
    return response;
  }

  function mapUpstreamError(res, fallbackMessage) {
    const retryAfterRaw = res.headers?.get?.("retry-after");
    const retryAfter = retryAfterRaw ? Number.parseInt(retryAfterRaw, 10) : null;
    if (res.status === 429) {
      return new GatewayServiceError(429, "upstream_rate_limited", "Upstream voice provider rate limit reached.", {
        retryAfterSeconds: Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter : 5
      });
    }
    if (res.status === 408 || res.status === 504) {
      return new GatewayServiceError(504, "upstream_timeout", "Upstream voice provider timed out.");
    }
    if (res.status === 401 || res.status === 403) {
      return new GatewayServiceError(502, "upstream_auth_failed", "Voice provider credentials were rejected by upstream service.");
    }
    if (res.status === 404) {
      return new GatewayServiceError(404, "voice_not_found", "Requested voice was not found.");
    }
    if (res.status === 415 || res.status === 422 || res.status === 400) {
      return new GatewayServiceError(res.status, "upstream_validation_error", fallbackMessage);
    }
    return new GatewayServiceError(502, "upstream_error", fallbackMessage);
  }

  async function assertVoiceAuthorizedForUser(voiceId, uid, optionsArg = {}) {
    const cleanVoiceId = String(voiceId || "").trim();
    if (!cleanVoiceId) {
      throw new GatewayServiceError(400, "invalid_voice_id", "Voice ID is required.");
    }

    const recordedOwner = await ownershipStore.getOwnerUid(cleanVoiceId);
    if (recordedOwner !== null) {
      if (recordedOwner !== uid) {
        throw new GatewayServiceError(
          403,
          "voice_forbidden",
          "You do not have permission to access this custom voice.",
          { reasonHeader: "voice_forbidden" }
        );
      }
      return { ownerUid: recordedOwner, isCustom: true };
    }

    if (optionsArg.requireCustomOwnership) {
      throw new GatewayServiceError(
        403,
        "voice_forbidden",
        "Only the account that created a custom voice can delete it.",
        { reasonHeader: "voice_forbidden" }
      );
    }

    // Fail-closed: if not in local ownership store, inspect upstream voice category
    // so cloned/generated voices created outside this store can never be accessed by another user.
    const apiKey = requireElevenLabsKey();
    const res = await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/voices/${encodeURIComponent(cleanVoiceId)}`, {
      method: "GET",
      headers: {
        "xi-api-key": apiKey,
        "accept": "application/json"
      }
    });
    if (!res.ok) {
      throw mapUpstreamError(res, "Unable to verify voice access.");
    }
    const detail = await res.json();
    const category = String(detail?.category || "").trim().toLowerCase();
    if (category === "cloned" || category === "custom" || category === "generated") {
      throw new GatewayServiceError(
        403,
        "voice_forbidden",
        "This custom voice is not registered to your account.",
        { reasonHeader: "voice_forbidden" }
      );
    }
    return {
      ownerUid: null,
      isCustom: false,
      voiceDetail: detail
    };
  }

  async function createSttToken({ language }) {
    const apiKey = requireElevenLabsKey();
    const res = await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/single-use-token/realtime_scribe`, {
      method: "POST",
      headers: {
        "xi-api-key": apiKey,
        "accept": "application/json"
      }
    });
    if (!res.ok) {
      throw mapUpstreamError(res, "Failed to issue ElevenLabs STT session token.");
    }
    const payload = await res.json();
    const token = typeof payload?.token === "string" ? payload.token.trim() : "";
    if (!token) {
      throw new GatewayServiceError(502, "invalid_upstream_response", "ElevenLabs returned an empty STT token.");
    }
    const langCode = extractIsoLanguageCode(language);
    const params = new URLSearchParams({
      model_id: "scribe_v2_realtime",
      audio_format: "pcm_16000",
      token
    });
    if (langCode) {
      params.set("language_code", langCode);
    }
    return {
      token,
      wsUrl: `wss://api.elevenlabs.io/v1/speech-to-text/realtime?${params.toString()}`,
      expiresAt: nowMs() + 14 * 60 * 1000
    };
  }

  async function listVoicesForUser(uid) {
    const apiKey = requireElevenLabsKey();
    const res = await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/voices`, {
      method: "GET",
      headers: {
        "xi-api-key": apiKey,
        "accept": "application/json"
      }
    });
    if (!res.ok) {
      throw mapUpstreamError(res, "Failed to load ElevenLabs voice catalog.");
    }
    const payload = await res.json();
    const rawVoices = Array.isArray(payload?.voices) ? payload.voices : [];
    const candidateIds = rawVoices
      .map((item) => (typeof item?.voice_id === "string" ? item.voice_id.trim() : ""))
      .filter(Boolean);
    const ownerMap = typeof ownershipStore.getOwnerMap === "function"
      ? await ownershipStore.getOwnerMap(candidateIds)
      : null;
    const userOwnedIds = await ownershipStore.listOwnedVoiceIds(uid);

    const visibleVoices = [];
    for (const item of rawVoices) {
      const voiceId = typeof item?.voice_id === "string" ? item.voice_id.trim() : "";
      const name = typeof item?.name === "string" ? item.name.trim() : "";
      if (!voiceId || !name) continue;

      const rawCategory = String(item?.category || "").trim().toLowerCase();
      const recordedOwner = ownerMap
        ? (ownerMap.get(voiceId) ?? null)
        : await ownershipStore.getOwnerUid(voiceId);
      const isCustom =
        recordedOwner !== null ||
        rawCategory === "cloned" ||
        rawCategory === "custom" ||
        rawCategory === "generated";

      if (isCustom) {
        // Strict per-user isolation: only the owning user sees their custom/cloned voices
        if (recordedOwner !== uid && !userOwnedIds.has(voiceId)) {
          continue;
        }
      }

      visibleVoices.push({
        voiceId,
        name,
        category: isCustom ? "cloned" : rawCategory || "premade",
        description: typeof item?.description === "string" ? item.description.trim() : "",
        previewUrl: `/v1/voice/previews/${encodeURIComponent(voiceId)}`,
        isCustom,
        ownerUid: isCustom ? uid : ""
      });
    }
    return { voices: visibleVoices };
  }

  async function synthesizeTts({ uid, provider, text, language, speechRate, voiceId }) {
    const cleanText = String(text || "").trim();
    if (!cleanText || cleanText.length > 5000) {
      throw new GatewayServiceError(400, "invalid_text", "TTS text must be between 1 and 5000 characters.");
    }
    const cleanProvider = String(provider || "").trim().toLowerCase();
    const rate = Number.isFinite(Number(speechRate)) ? Math.min(2.0, Math.max(0.5, Number(speechRate))) : 1.0;

    if (cleanProvider === "fish_audio") {
      const apiKey = requireFishAudioKey();
      const res = await upstreamFetch(`${FISH_AUDIO_BASE_URL}/v1/tts`, {
        method: "POST",
        headers: {
          "authorization": `Bearer ${apiKey}`,
          "content-type": "application/json",
          "accept": "audio/mpeg",
          "model": config.fishAudioModel
        },
        body: JSON.stringify({
          text: cleanText,
          format: "mp3",
          prosody: { speed: rate }
        })
      });
      if (!res.ok) {
        throw mapUpstreamError(res, "Fish Audio TTS synthesis failed.");
      }
      const audioBuffer = Buffer.from(await res.arrayBuffer());
      if (audioBuffer.length === 0) {
        throw new GatewayServiceError(502, "empty_audio", "Fish Audio returned an empty audio stream.");
      }
      return {
        contentType: normalizeAudioContentType(res.headers?.get?.("content-type")),
        audioBuffer
      };
    }

    if (cleanProvider !== "elevenlabs") {
      throw new GatewayServiceError(400, "invalid_provider", "Unsupported TTS provider.");
    }

    const apiKey = requireElevenLabsKey();
    const requestedVoiceId = String(voiceId || "").trim();
    const resolvedVoiceId = requestedVoiceId || config.elevenLabsDefaultVoiceId;
    if (!resolvedVoiceId) {
      throw new GatewayServiceError(
        503,
        "default_voice_not_configured",
        "ElevenLabs default voice is not configured on the Voice Gateway server; using native Android TextToSpeech."
      );
    }
    if (requestedVoiceId) {
      await assertVoiceAuthorizedForUser(requestedVoiceId, uid);
    }

    const langCode = extractIsoLanguageCode(language);
    const body = {
      text: cleanText,
      model_id: config.elevenLabsTtsModel,
      voice_settings: {
        stability: 0.5,
        similarity_boost: 0.75,
        speed: Math.min(1.2, Math.max(0.7, rate))
      }
    };
    if (langCode) {
      body.language_code = langCode;
    }

    const res = await upstreamFetch(
      `${ELEVENLABS_BASE_URL}/v1/text-to-speech/${encodeURIComponent(resolvedVoiceId)}?output_format=mp3_44100_128`,
      {
        method: "POST",
        headers: {
          "xi-api-key": apiKey,
          "content-type": "application/json",
          "accept": "audio/mpeg"
        },
        body: JSON.stringify(body)
      }
    );
    if (!res.ok) {
      throw mapUpstreamError(res, "ElevenLabs TTS synthesis failed.");
    }
    const audioBuffer = Buffer.from(await res.arrayBuffer());
    if (audioBuffer.length === 0) {
      throw new GatewayServiceError(502, "empty_audio", "ElevenLabs returned an empty audio stream.");
    }
    return {
      contentType: normalizeAudioContentType(res.headers?.get?.("content-type")),
      audioBuffer
    };
  }

  async function fetchPreviewAudio({ uid, voiceId }) {
    const authz = await assertVoiceAuthorizedForUser(voiceId, uid);
    const apiKey = requireElevenLabsKey();

    let detail = authz.voiceDetail || null;
    if (!detail) {
      const detailRes = await upstreamFetch(
        `${ELEVENLABS_BASE_URL}/v1/voices/${encodeURIComponent(voiceId)}`,
        {
          method: "GET",
          headers: {
            "xi-api-key": apiKey,
            "accept": "application/json"
          }
        }
      );
      if (!detailRes.ok) {
        throw mapUpstreamError(detailRes, "Failed to load voice preview details.");
      }
      detail = await detailRes.json();
    }

    const rawPreviewUrl = typeof detail?.preview_url === "string" ? detail.preview_url.trim() : "";
    if (rawPreviewUrl) {
      const safePreviewUrl = assertSafeUpstreamAudioUrl(rawPreviewUrl);
      const audioRes = await upstreamFetch(safePreviewUrl, {
        method: "GET",
        headers: { "accept": "audio/*" }
      });
      if (audioRes.ok) {
        const audioBuffer = Buffer.from(await audioRes.arrayBuffer());
        if (audioBuffer.length > 0) {
          return {
            contentType: normalizeAudioContentType(audioRes.headers?.get?.("content-type")),
            audioBuffer
          };
        }
      }
    }

    // Fallback when a newly cloned voice does not yet have a CDN preview_url
    return synthesizeTts({
      uid,
      provider: "elevenlabs",
      text: "Hello! This is a preview of your MOB assistant voice.",
      language: "en-US",
      speechRate: 1.0,
      voiceId
    });
  }

  async function cloneVoice({ uid, name, description, speakerConsentConfirmed, file }) {
    if (!speakerConsentConfirmed) {
      throw new GatewayServiceError(
        400,
        "speaker_consent_required",
        "Speaker consent must be confirmed before cloning a voice."
      );
    }
    const cleanName = String(name || "").trim();
    if (!cleanName || cleanName.length > 60) {
      throw new GatewayServiceError(400, "invalid_voice_name", "Voice name must be between 1 and 60 characters.");
    }
    if (!file || !Buffer.isBuffer(file.buffer)) {
      throw new GatewayServiceError(400, "missing_audio_sample", "Audio sample file is required.");
    }
    if (file.buffer.length < 1024) {
      throw new GatewayServiceError(422, "audio_sample_too_short", "Audio sample is too short or empty.");
    }
    if (file.buffer.length > config.maxCloneFileBytes) {
      throw new GatewayServiceError(413, "file_too_large", "Audio sample exceeds the maximum allowed upload size.");
    }
    if (!ALLOWED_AUDIO_MIMES.has(file.contentType)) {
      throw new GatewayServiceError(415, "unsupported_media_type", "Unsupported audio sample format.");
    }

    const apiKey = requireElevenLabsKey();
    const form = new FormData();
    form.append("name", cleanName);
    if (description) {
      form.append("description", String(description).trim().slice(0, 240));
    }
    form.append(
      "files",
      new Blob([file.buffer], { type: file.contentType }),
      file.filename || "sample.m4a"
    );

    const res = await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/voices/add`, {
      method: "POST",
      headers: {
        "xi-api-key": apiKey,
        "accept": "application/json"
      },
      body: form
    });
    if (!res.ok) {
      throw mapUpstreamError(res, "Voice cloning failed on upstream provider.");
    }

    const payload = await res.json();
    const createdVoiceId = typeof payload?.voice_id === "string" ? payload.voice_id.trim() : "";
    if (!createdVoiceId) {
      throw new GatewayServiceError(502, "invalid_upstream_response", "ElevenLabs did not return a voice_id.");
    }

    try {
      await ownershipStore.setOwner(createdVoiceId, uid, { name: cleanName, createdAtMs: nowMs() });
    } catch {
      // Compensating cleanup: never leave an orphaned unowned cloned voice on ElevenLabs
      await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/voices/${encodeURIComponent(createdVoiceId)}`, {
        method: "DELETE",
        headers: { "xi-api-key": apiKey }
      }).catch(() => {});
      throw new GatewayServiceError(500, "ownership_persist_failed", "Failed to save voice ownership record.");
    }

    return {
      voice: {
        voiceId: createdVoiceId,
        name: cleanName,
        category: "cloned",
        description: String(description || "").trim().slice(0, 240),
        previewUrl: `/v1/voice/previews/${encodeURIComponent(createdVoiceId)}`,
        isCustom: true,
        ownerUid: uid
      }
    };
  }

  async function deleteCustomVoice({ uid, voiceId }) {
    await assertVoiceAuthorizedForUser(voiceId, uid, { requireCustomOwnership: true });
    const apiKey = requireElevenLabsKey();
    const res = await upstreamFetch(`${ELEVENLABS_BASE_URL}/v1/voices/${encodeURIComponent(voiceId)}`, {
      method: "DELETE",
      headers: {
        "xi-api-key": apiKey,
        "accept": "application/json"
      }
    });
    if (!res.ok && res.status !== 404) {
      throw mapUpstreamError(res, "Failed to delete custom voice from upstream provider.");
    }
    await ownershipStore.deleteVoice(voiceId);
  }

  return {
    createSttToken,
    listVoicesForUser,
    synthesizeTts,
    fetchPreviewAudio,
    cloneVoice,
    deleteCustomVoice
  };
}

function extractIsoLanguageCode(languageTag) {
  const clean = String(languageTag || "").trim().toLowerCase();
  if (!clean) return "";
  const primary = clean.split(/[-_]/)[0];
  return /^[a-z]{2,3}$/.test(primary) ? primary : "";
}

function normalizeAudioContentType(headerVal) {
  const clean = String(headerVal || "").split(";")[0].trim().toLowerCase();
  return clean.startsWith("audio/") ? clean : "audio/mpeg";
}
