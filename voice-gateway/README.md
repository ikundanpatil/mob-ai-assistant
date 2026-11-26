# MOB Voice Gateway (Stage 4.2)

Authenticated HTTPS proxy for MOB AI Assistant's cloud voice features:
- `GET /health`
- `POST /v1/voice/stt-token` (ElevenLabs single-use real-time WebSocket STT token)
- `GET /v1/voice/voices` (per-user filtered ElevenLabs voice catalog)
- `POST /v1/voice/tts` (ElevenLabs & Fish Audio TTS streaming with per-user voice ownership enforcement)
- `GET /v1/voice/previews/:voiceId` (authenticated preview audio proxy with SSRF protection)
- `POST /v1/voice/clone` (multipart instant voice cloning with speaker consent & ownership persistence)
- `DELETE /v1/voice/:voiceId` (owner-verified custom voice deletion)

## Security Architecture
- **HTTPS Enforcement**: Rejects plain HTTP requests with HTTP `426` unless `ALLOW_INSECURE_LOCAL_HTTP=true` on `localhost`/`127.0.0.1` for local debug testing. Responses include `Strict-Transport-Security`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`, and `X-Frame-Options: DENY`.
- **Firebase ID Token (`Authorization: Bearer <jwt>`)**: RS256 verified against Google's `securetoken@system.gserviceaccount.com` X.509 certificates (`iss`, `aud`, `sub`, `exp`, `iat`, `auth_time`), returning HTTP `401` on failure.
- **Firebase App Check (`X-Firebase-AppCheck: <jwt>`)**: RS256 verified against `firebaseappcheck.googleapis.com/v1/jwks` (`iss`, `aud`, fail-closed `sub` app ID allowlist, `exp`, `iat`), returning HTTP `403` with `X-Mob-Auth-Reason: app_check`.
- **Server-Side Keys Only (Optional During Development)**: `ELEVENLABS_API_KEY` and `ELEVENLABS_DEFAULT_VOICE_ID` (or `ELEVENLABS_DEFAULT_VOICE`) are read solely from server environment variables and never appear in Android `BuildConfig` or client code. When omitted, Voice Gateway returns HTTP `503` (`provider_not_configured` / `default_voice_not_configured`) and the Android client falls back cleanly to on-device Android SpeechRecognizer / TextToSpeech. MOB does not currently use Fish Audio.
- **Per-User Ownership & Shared Persistence**:
  - `OWNERSHIP_STORE_MODE=firestore` uses `FirestoreOwnershipStore` against Cloud Firestore (`FIRESTORE_DATABASE_ID=(default)` by default or set via `FIRESTORE_DATABASE_ID`, collection `voice_ownership`) for horizontally scalable Cloud Run deployments.
  - `OWNERSHIP_STORE_MODE=file` uses `FileOwnershipStore` (`VOICE_OWNERSHIP_STORE_PATH`) for local single-process development only.
  - Custom/cloned voices record their creator's Firebase `uid`, reject cross-account catalog listing, TTS, preview, and deletion with HTTP `403` (`X-Mob-Auth-Reason: voice_forbidden`), and execute a compensating ElevenLabs delete if persistence fails during cloning.

## Local Development & Testing

```bash
cd voice-gateway
npm test
```

For local plain-HTTP emulator testing (`http://10.0.2.2:8080` from Android debug builds). Both `ELEVENLABS_API_KEY` and `ELEVENLABS_DEFAULT_VOICE_ID` are optional during development:

```bash
ALLOW_INSECURE_LOCAL_HTTP=true \
npm start
```

## Cloud Run Deployment (Project `gen-lang-client-0015993644` / Android `com.aistudio.mobassistant.vkpqzm`)

Default target values (all overridable via environment variables):
- `FIREBASE_PROJECT_ID`: `gen-lang-client-0015993644`
- `FIREBASE_PROJECT_NUMBER`: `248228130777`
- `FIREBASE_ALLOWED_APP_IDS`: `1:248228130777:android:72a4ecbd7d473b44ac73c8`
- `FIRESTORE_DATABASE_ID`: `(default)`

1. Create a dedicated Cloud Run service account and grant least-privilege Firestore + Secret Manager access:
   ```bash
   gcloud iam service-accounts create mob-voice-gateway-sa \
     --project=gen-lang-client-0015993644 \
     --display-name="MOB Voice Gateway"

   gcloud projects add-iam-policy-binding gen-lang-client-0015993644 \
     --member="serviceAccount:mob-voice-gateway-sa@gen-lang-client-0015993644.iam.gserviceaccount.com" \
     --role="roles/datastore.user"
   ```

2. Optionally store your ElevenLabs API key in Google Cloud Secret Manager and grant secret accessor permission to `mob-voice-gateway-sa`:
   ```bash
   printf '%s' '<YOUR_ELEVENLABS_API_KEY>' | \
     gcloud secrets create elevenlabs-api-key --data-file=- --project=gen-lang-client-0015993644

   gcloud secrets add-iam-policy-binding elevenlabs-api-key \
     --project=gen-lang-client-0015993644 \
     --member="serviceAccount:mob-voice-gateway-sa@gen-lang-client-0015993644.iam.gserviceaccount.com" \
     --role="roles/secretmanager.secretAccessor"
   ```

3. Deploy to Cloud Run with HTTPS enforced and shared Firestore voice ownership persistence:
   ```bash
   gcloud run deploy mob-voice-gateway \
     --source ./voice-gateway \
     --project gen-lang-client-0015993644 \
     --region us-central1 \
     --service-account mob-voice-gateway-sa@gen-lang-client-0015993644.iam.gserviceaccount.com \
     --allow-unauthenticated \
     --ingress all \
     --set-env-vars FIREBASE_PROJECT_ID=gen-lang-client-0015993644,FIREBASE_PROJECT_NUMBER=248228130777,FIREBASE_ALLOWED_APP_IDS=1:248228130777:android:72a4ecbd7d473b44ac73c8,OWNERSHIP_STORE_MODE=firestore,FIRESTORE_DATABASE_ID=(default),VOICE_OWNERSHIP_COLLECTION=voice_ownership,ALLOW_INSECURE_LOCAL_HTTP=false,TRUST_PROXY=true \
     --set-secrets ELEVENLABS_API_KEY=elevenlabs-api-key:latest
   ```
   *(Optionally add `ELEVENLABS_DEFAULT_VOICE_ID=<voice_id>` to `--set-env-vars` when you want a default cloud voice when no personal voice is selected.)*

4. Post-deploy verification:
   ```bash
   GATEWAY_URL=$(gcloud run services describe mob-voice-gateway --project=gen-lang-client-0015993644 --region=us-central1 --format='value(status.url)')
   curl -fsS "${GATEWAY_URL}/health"
   # Expect 401 when unauthenticated:
   curl -i "${GATEWAY_URL}/v1/voice/voices"
   ```
   Then paste `${GATEWAY_URL}` (`https://...run.app`) into **MOB -> Settings -> Voice -> HTTPS Voice Gateway URL**.
