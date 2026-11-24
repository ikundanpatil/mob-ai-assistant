import crypto from "node:crypto";

const FIREBASE_ID_CERTS_URL =
  "https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com";
const FIREBASE_APPCHECK_JWKS_URL =
  "https://firebaseappcheck.googleapis.com/v1/jwks";

export class AuthVerificationError extends Error {
  constructor(statusCode, code, reasonHeader, message) {
    super(message);
    this.name = "AuthVerificationError";
    this.statusCode = statusCode;
    this.code = code;
    this.reasonHeader = reasonHeader;
  }
}

export function createFirebaseVerifier(options) {
  const {
    projectId,
    projectNumber,
    allowedAppIds = [],
    fetchImpl = fetch,
    nowSeconds = () => Math.floor(Date.now() / 1000),
    clockSkewSeconds = 60,
    upstreamTimeoutMs = 10_000
  } = options;

  let cachedIdCerts = { keysByKid: new Map(), expiresAtSec: 0 };
  let cachedAppCheckKeys = { keysByKid: new Map(), expiresAtSec: 0 };

  async function loadIdTokenCerts(forceRefresh = false) {
    const now = nowSeconds();
    if (!forceRefresh && cachedIdCerts.expiresAtSec > now && cachedIdCerts.keysByKid.size > 0) {
      return cachedIdCerts.keysByKid;
    }
    const res = await fetchImpl(FIREBASE_ID_CERTS_URL, {
      method: "GET",
      redirect: "error",
      signal: AbortSignal.timeout(upstreamTimeoutMs)
    });
    if (!res.ok) {
      throw new AuthVerificationError(503, "auth_keys_unavailable", "id_token", "Unable to fetch Firebase ID token certificates.");
    }
    const body = await res.json();
    const map = new Map();
    if (body && typeof body === "object") {
      for (const [kid, pem] of Object.entries(body)) {
        if (
          typeof pem === "string" &&
          (pem.includes("BEGIN CERTIFICATE") || pem.includes("BEGIN PUBLIC KEY"))
        ) {
          map.set(kid, crypto.createPublicKey(pem));
        }
      }
    }
    const ttl = parseCacheMaxAge(res.headers.get("cache-control"), 3600);
    cachedIdCerts = { keysByKid: map, expiresAtSec: now + ttl };
    return map;
  }

  async function loadAppCheckKeys(forceRefresh = false) {
    const now = nowSeconds();
    if (!forceRefresh && cachedAppCheckKeys.expiresAtSec > now && cachedAppCheckKeys.keysByKid.size > 0) {
      return cachedAppCheckKeys.keysByKid;
    }
    const res = await fetchImpl(FIREBASE_APPCHECK_JWKS_URL, {
      method: "GET",
      redirect: "error",
      signal: AbortSignal.timeout(upstreamTimeoutMs)
    });
    if (!res.ok) {
      throw new AuthVerificationError(503, "appcheck_keys_unavailable", "app_check", "Unable to fetch Firebase App Check JWKS.");
    }
    const body = await res.json();
    const map = new Map();
    const keys = body && Array.isArray(body.keys) ? body.keys : [];
    for (const jwk of keys) {
      if (jwk && typeof jwk.kid === "string" && jwk.kid.trim()) {
        map.set(jwk.kid, crypto.createPublicKey({ key: jwk, format: "jwk" }));
      }
    }
    const ttl = parseCacheMaxAge(res.headers.get("cache-control"), 3600);
    cachedAppCheckKeys = { keysByKid: map, expiresAtSec: now + ttl };
    return map;
  }

  async function verifySignedJwt(token, keyLoader, missingCode, invalidCode, reasonHeader, label) {
    if (typeof token !== "string" || !token.trim()) {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        missingCode,
        reasonHeader,
        `Missing ${label}.`
      );
    }
    const parts = token.trim().split(".");
    if (parts.length !== 3 || !parts[0] || !parts[1] || !parts[2]) {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Malformed ${label}.`
      );
    }

    let header;
    let payload;
    let signatureBytes;
    try {
      header = JSON.parse(base64UrlDecode(parts[0]).toString("utf8"));
      payload = JSON.parse(base64UrlDecode(parts[1]).toString("utf8"));
      signatureBytes = base64UrlDecode(parts[2]);
    } catch {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Unreadable ${label}.`
      );
    }

    if (!header || header.alg !== "RS256" || typeof header.kid !== "string" || !header.kid.trim()) {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Unsupported ${label} header.`
      );
    }
    if (!payload || typeof payload !== "object") {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Malformed ${label} claims.`
      );
    }

    let keys = await keyLoader(false);
    let publicKey = keys.get(header.kid);
    if (!publicKey) {
      keys = await keyLoader(true);
      publicKey = keys.get(header.kid);
    }
    if (!publicKey) {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Unknown signing key for ${label}.`
      );
    }

    const signingInput = Buffer.from(`${parts[0]}.${parts[1]}`, "ascii");
    const verifier = crypto.createVerify("RSA-SHA256");
    verifier.update(signingInput);
    verifier.end();
    const signatureValid = verifier.verify(publicKey, signatureBytes);
    if (!signatureValid) {
      throw new AuthVerificationError(
        reasonHeader === "app_check" ? 403 : 401,
        invalidCode,
        reasonHeader,
        `Invalid ${label} signature.`
      );
    }
    return payload;
  }

  async function verifyFirebaseIdToken(rawToken) {
    const payload = await verifySignedJwt(
      rawToken,
      loadIdTokenCerts,
      "id_token_missing",
      "id_token_invalid",
      "id_token",
      "Firebase ID token"
    );

    const now = nowSeconds();
    const expectedIssuer = `https://securetoken.google.com/${projectId}`;
    if (payload.iss !== expectedIssuer || payload.aud !== projectId) {
      throw new AuthVerificationError(401, "id_token_invalid", "id_token", "Firebase ID token issuer or audience mismatch.");
    }
    if (!Number.isFinite(payload.exp) || payload.exp <= now - clockSkewSeconds) {
      throw new AuthVerificationError(401, "id_token_expired", "id_token", "Firebase ID token has expired.");
    }
    if (!Number.isFinite(payload.iat) || payload.iat > now + clockSkewSeconds) {
      throw new AuthVerificationError(401, "id_token_invalid", "id_token", "Firebase ID token issued-at time is invalid.");
    }
    if (payload.auth_time !== undefined && (!Number.isFinite(payload.auth_time) || payload.auth_time > now + clockSkewSeconds)) {
      throw new AuthVerificationError(401, "id_token_invalid", "id_token", "Firebase ID token auth_time is invalid.");
    }
    const uid = typeof payload.sub === "string" ? payload.sub.trim() : "";
    if (!uid || uid.length > 128) {
      throw new AuthVerificationError(401, "id_token_invalid", "id_token", "Firebase ID token subject is missing.");
    }
    if (typeof payload.user_id === "string" && payload.user_id.trim() !== uid) {
      throw new AuthVerificationError(401, "id_token_invalid", "id_token", "Firebase ID token user_id mismatch.");
    }

    return {
      uid,
      email: typeof payload.email === "string" ? payload.email : "",
      emailVerified: Boolean(payload.email_verified),
      exp: payload.exp
    };
  }

  async function verifyAppCheckToken(rawToken) {
    const payload = await verifySignedJwt(
      rawToken,
      loadAppCheckKeys,
      "app_check_missing",
      "app_check_invalid",
      "app_check",
      "Firebase App Check token"
    );

    const now = nowSeconds();
    const expectedIssuer = `https://firebaseappcheck.googleapis.com/${projectNumber}`;
    if (payload.iss !== expectedIssuer) {
      throw new AuthVerificationError(403, "app_check_invalid", "app_check", "Firebase App Check issuer mismatch.");
    }

    const audiences = Array.isArray(payload.aud)
      ? payload.aud
      : typeof payload.aud === "string"
        ? [payload.aud]
        : [];
    const expectedAudiences = new Set([
      `projects/${projectNumber}`,
      `projects/${projectId}`
    ]);
    if (!audiences.some((aud) => typeof aud === "string" && expectedAudiences.has(aud))) {
      throw new AuthVerificationError(403, "app_check_invalid", "app_check", "Firebase App Check audience mismatch.");
    }

    if (!Number.isFinite(payload.exp) || payload.exp <= now - clockSkewSeconds) {
      throw new AuthVerificationError(403, "app_check_expired", "app_check", "Firebase App Check token has expired.");
    }
    if (!Number.isFinite(payload.iat) || payload.iat > now + clockSkewSeconds) {
      throw new AuthVerificationError(403, "app_check_invalid", "app_check", "Firebase App Check token issued-at time is invalid.");
    }

    const appId = typeof payload.sub === "string" ? payload.sub.trim() : "";
    if (!appId) {
      throw new AuthVerificationError(403, "app_check_invalid", "app_check", "Firebase App Check app ID is missing.");
    }
    if (!Array.isArray(allowedAppIds) || allowedAppIds.length === 0 || !allowedAppIds.includes(appId)) {
      throw new AuthVerificationError(403, "app_check_app_not_allowed", "app_check", "Firebase App Check app ID is not authorized.");
    }

    return {
      appId,
      exp: payload.exp
    };
  }

  return {
    verifyFirebaseIdToken,
    verifyAppCheckToken
  };
}

function base64UrlDecode(segment) {
  const normalized = segment.replace(/-/g, "+").replace(/_/g, "/");
  const padLen = (4 - (normalized.length % 4)) % 4;
  return Buffer.from(normalized + "=".repeat(padLen), "base64");
}

function parseCacheMaxAge(cacheControlHeader, fallbackSeconds) {
  if (typeof cacheControlHeader !== "string") return fallbackSeconds;
  const match = cacheControlHeader.match(/max-age=(\d+)/i);
  if (!match) return fallbackSeconds;
  const parsed = Number.parseInt(match[1], 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallbackSeconds;
}
