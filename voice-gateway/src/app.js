import http from "node:http";
import { AuthVerificationError } from "./firebaseVerify.js";
import { GatewayServiceError } from "./elevenLabsService.js";
import { MultipartError, parseMultipartFormData, readBoundedBody } from "./multipart.js";

export function createVoiceGatewayApp(deps) {
  const { config, verifier, providerService, nowMs = () => Date.now() } = deps;
  const rateBuckets = new Map();

  function applySecurityHeaders(res) {
    res.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("X-Frame-Options", "DENY");
  }

  function sendJson(res, statusCode, body, extraHeaders = {}) {
    applySecurityHeaders(res);
    const payload = JSON.stringify(body);
    res.writeHead(statusCode, {
      "Content-Type": "application/json; charset=utf-8",
      "Content-Length": Buffer.byteLength(payload),
      ...extraHeaders
    });
    res.end(payload);
  }

  function sendAudio(res, statusCode, contentType, audioBuffer) {
    applySecurityHeaders(res);
    res.writeHead(statusCode, {
      "Content-Type": contentType,
      "Content-Length": audioBuffer.length
    });
    res.end(audioBuffer);
  }

  function isHttpsRequest(req) {
    if (req.socket && req.socket.encrypted) return true;
    if (config.trustProxy) {
      const forwardedProto = String(req.headers["x-forwarded-proto"] || "")
        .split(",")[0]
        .trim()
        .toLowerCase();
      if (forwardedProto === "https") return true;
    }
    if (config.allowInsecureLocalHttp) {
      const host = String(req.headers.host || "").split(":")[0].trim().toLowerCase();
      if (host === "localhost" || host === "127.0.0.1") {
        return true;
      }
    }
    return false;
  }

  function checkRateLimit(bucketKey) {
    const now = nowMs();
    const existing = rateBuckets.get(bucketKey);
    if (!existing || now >= existing.resetAtMs) {
      const resetAtMs = now + config.rateLimitWindowMs;
      rateBuckets.set(bucketKey, { count: 1, resetAtMs });
      if (rateBuckets.size > 5000) {
        for (const [k, v] of rateBuckets.entries()) {
          if (now >= v.resetAtMs) rateBuckets.delete(k);
        }
      }
      return { allowed: true };
    }
    if (existing.count >= config.rateLimitMaxRequests) {
      const retryAfterSeconds = Math.max(1, Math.ceil((existing.resetAtMs - now) / 1000));
      return { allowed: false, retryAfterSeconds };
    }
    existing.count += 1;
    return { allowed: true };
  }

  async function authenticateRequest(req) {
    const authHeader = String(req.headers.authorization || "");
    const bearerMatch = authHeader.match(/^Bearer\s+(.+)$/i);
    const idToken = bearerMatch ? bearerMatch[1].trim() : "";
    const appCheckToken = String(req.headers["x-firebase-appcheck"] || "").trim();

    // Verify Firebase ID token first (returns 401 when missing/expired/invalid)
    const user = await verifier.verifyFirebaseIdToken(idToken);
    // Verify Firebase App Check second (returns 403 + X-Mob-Auth-Reason: app_check)
    const appCheck = await verifier.verifyAppCheckToken(appCheckToken);
    return { user, appCheck };
  }

  async function readJsonBody(req, maxBytes = 64 * 1024) {
    const raw = await readBoundedBody(req, maxBytes);
    if (raw.length === 0) return {};
    try {
      const parsed = JSON.parse(raw.toString("utf8"));
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
        throw new Error("Expected JSON object");
      }
      return parsed;
    } catch {
      throw new GatewayServiceError(400, "invalid_json", "Request body must be valid JSON.");
    }
  }

  async function handler(req, res) {
    const urlObj = new URL(req.url || "/", "https://localhost");
    const pathname = urlObj.pathname;
    const method = (req.method || "GET").toUpperCase();

    if (!isHttpsRequest(req)) {
      sendJson(res, 426, {
        error: "https_required",
        message: "HTTPS is required for all Voice Gateway requests."
      });
      return;
    }

    if (method === "GET" && pathname === "/health") {
      sendJson(res, 200, {
        status: "ok",
        service: "mob-voice-gateway",
        elevenLabsConfigured: Boolean(config.elevenLabsApiKey),
        elevenLabsDefaultVoiceConfigured: Boolean(config.elevenLabsDefaultVoiceId),
        fishAudioConfigured: Boolean(config.fishAudioApiKey)
      });
      return;
    }

    try {
      const { user } = await authenticateRequest(req);

      const rateCheck = checkRateLimit(user.uid);
      if (!rateCheck.allowed) {
        sendJson(
          res,
          429,
          { error: "rate_limited", message: "Too many Voice Gateway requests. Please wait a moment." },
          { "Retry-After": String(rateCheck.retryAfterSeconds) }
        );
        return;
      }

      if (method === "POST" && pathname === "/v1/voice/stt-token") {
        const body = await readJsonBody(req);
        const tokenPayload = await providerService.createSttToken({
          language: typeof body.language === "string" ? body.language : "en-US"
        });
        sendJson(res, 200, tokenPayload);
        return;
      }

      if (method === "GET" && pathname === "/v1/voice/voices") {
        const catalog = await providerService.listVoicesForUser(user.uid);
        sendJson(res, 200, catalog);
        return;
      }

      if (method === "POST" && pathname === "/v1/voice/tts") {
        const body = await readJsonBody(req);
        const ttsResult = await providerService.synthesizeTts({
          uid: user.uid,
          provider: body.provider,
          text: body.text,
          language: body.language,
          speechRate: body.speechRate,
          voiceId: body.voiceId
        });
        sendAudio(res, 200, ttsResult.contentType, ttsResult.audioBuffer);
        return;
      }

      if (method === "GET" && pathname.startsWith("/v1/voice/previews/")) {
        const rawVoiceId = pathname.slice("/v1/voice/previews/".length);
        const voiceId = safeDecodeParam(rawVoiceId);
        if (!voiceId) {
          sendJson(res, 400, { error: "invalid_voice_id", message: "Valid voice ID is required." });
          return;
        }
        const preview = await providerService.fetchPreviewAudio({ uid: user.uid, voiceId });
        sendAudio(res, 200, preview.contentType, preview.audioBuffer);
        return;
      }

      if (method === "POST" && pathname === "/v1/voice/clone") {
        const maxTotalBodyBytes = config.maxCloneFileBytes + 256 * 1024;
        const rawBody = await readBoundedBody(req, maxTotalBodyBytes);
        const { fields, files } = parseMultipartFormData(
          rawBody,
          String(req.headers["content-type"] || ""),
          config.maxCloneFileBytes
        );
        const consentRaw = String(fields.get("speakerConsentConfirmed") || "").trim().toLowerCase();
        const speakerConsentConfirmed = consentRaw === "true" || consentRaw === "1";
        const filePart = files.get("file");

        const result = await providerService.cloneVoice({
          uid: user.uid,
          name: fields.get("name") || "",
          description: fields.get("description") || "",
          speakerConsentConfirmed,
          file: filePart
        });
        sendJson(res, 201, result);
        return;
      }

      if (method === "DELETE" && pathname.startsWith("/v1/voice/")) {
        const rawVoiceId = pathname.slice("/v1/voice/".length);
        if (rawVoiceId.includes("/")) {
          sendJson(res, 404, { error: "not_found", message: "Voice Gateway endpoint not found." });
          return;
        }
        const voiceId = safeDecodeParam(rawVoiceId);
        if (!voiceId) {
          sendJson(res, 400, { error: "invalid_voice_id", message: "Valid voice ID is required." });
          return;
        }
        await providerService.deleteCustomVoice({ uid: user.uid, voiceId });
        applySecurityHeaders(res);
        res.writeHead(204);
        res.end();
        return;
      }

      sendJson(res, 404, { error: "not_found", message: "Voice Gateway endpoint not found." });
    } catch (err) {
      if (err instanceof AuthVerificationError) {
        sendJson(
          res,
          err.statusCode,
          { error: err.code, message: err.message },
          err.reasonHeader ? { "X-Mob-Auth-Reason": err.reasonHeader } : {}
        );
        return;
      }
      if (err instanceof MultipartError) {
        sendJson(res, err.statusCode, { error: err.code, message: err.message });
        return;
      }
      if (err instanceof GatewayServiceError) {
        const headers = {};
        if (err.reasonHeader) headers["X-Mob-Auth-Reason"] = err.reasonHeader;
        if (err.retryAfterSeconds) headers["Retry-After"] = String(err.retryAfterSeconds);
        sendJson(res, err.statusCode, { error: err.code, message: err.message }, headers);
        return;
      }
      // Never leak stack traces, tokens, or provider credentials in error responses
      sendJson(res, 500, { error: "internal_error", message: "Internal Voice Gateway error." });
    }
  }

  return {
    handler,
    createServer: () => http.createServer(handler)
  };
}

function safeDecodeParam(raw) {
  try {
    const decoded = decodeURIComponent(raw).trim();
    return decoded && !decoded.includes("/") && !decoded.includes("\\") ? decoded : "";
  } catch {
    return "";
  }
}
