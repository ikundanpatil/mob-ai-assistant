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
- **Firebase ID Token (`Authorization: Bearer <jwt>`)**: RS256 verified against Google's `securetoken@system.gserviceaccount.com` X.509 certificates (`iss`, `aud`, `sub`, `exp`, `iat`, `auth_time`).
- **Firebase App Check (`X-Firebase-AppCheck: <jwt>`)**: RS256 verified against `firebaseappcheck.googleapis.com/v1/jwks` (`iss`, `aud`, `sub` app ID allowlist, `exp`, `iat`).
- **Server-Side Keys Only**: `ELEVENLABS_API_KEY` and `FISH_AUDIO_API_KEY` are read solely from environment secrets and never leave the server.
- **Per-User Ownership**: Custom/cloned voices record their creator's Firebase `uid` and reject cross-account listing, TTS, preview, and deletion with HTTP `403`.
- **Single-Instance Note**: `FileOwnershipStore` stores ownership mappings on local disk (`VOICE_OWNERSHIP_STORE_PATH`). If scaling Cloud Run above `--max-instances=1`, swap `ownershipStore` to Firestore or Cloud SQL.

## Local Development & Testing

```bash
cd voice-gateway
npm test
```

For local plain-HTTP emulator testing only (`http://10.0.2.2:8080` from Android debug builds):

```bash
ALLOW_INSECURE_LOCAL_HTTP=true \
ELEVENLABS_API_KEY=<your-server-key> \
npm start
```

## Cloud Run Deployment (Project `gen-lang-client-0221832350`)

1. Store secrets in Google Cloud Secret Manager:
   ```bash
   printf '%s' '<YOUR_ELEVENLABS_API_KEY>' | gcloud secrets create elevenlabs-api-key --data-file=- --project=gen-lang-client-0221832350
   # Optional for Fish Audio TTS:
   printf '%s' '<YOUR_FISH_AUDIO_API_KEY>' | gcloud secrets create fish-audio-api-key --data-file=- --project=gen-lang-client-0221832350
   ```
2. Deploy to Cloud Run (HTTPS enforced; start with `--max-instances=1` while using file-backed ownership store):
   ```bash
   gcloud run deploy mob-voice-gateway \
     --source ./voice-gateway \
     --project gen-lang-client-0221832350 \
     --region us-central1 \
     --allow-unauthenticated \
     --max-instances 1 \
     --set-env-vars FIREBASE_PROJECT_ID=gen-lang-client-0221832350,FIREBASE_PROJECT_NUMBER=538723653514,FIREBASE_ALLOWED_APP_IDS=1:538723653514:android:e1f1c81080553fc9c05a73,ALLOW_INSECURE_LOCAL_HTTP=false \
     --set-secrets ELEVENLABS_API_KEY=elevenlabs-api-key:latest
   ```
3. Paste the deployed `https://...run.app` URL into MOB -> Settings -> Voice -> Voice Gateway URL.
