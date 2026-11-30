# MOB V1 Backend (FastAPI + NVIDIA API Prototype)

Independent Python 3.11 FastAPI backend for **MOB**, providing SSE streaming assistant responses powered by NVIDIA's OpenAI-compatible API (`nvidia/nemotron-3-nano-omni-30b-a3b-reasoning` by default) and Pydantic-validated Android device action proposals.

## Local Setup

```bash
cd backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
cp .env.example .env
```

Set `NVIDIA_API_KEY` inside `backend/.env` only when running live inference. Never place backend secrets in the repository root `.env` (read by Android's Gradle Secrets plugin) or in `Dockerfile`.

## Run Server

Development:

```bash
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Production container (e.g., Cloud Run / HTTPS reverse proxy):

```bash
docker build -t mob-backend ./backend
docker run --rm -p 8080:8080 \
  -e ENVIRONMENT=production \
  -e NVIDIA_API_KEY="<your-key>" \
  mob-backend
```

## Endpoints

- `GET /health` — Service health, version, active model identifier, and boolean `nvidiaConfigured` flag.
- `POST /v1/ai/chat` — Validates conversation messages, language (`english`, `english_in`, `hindi`, `hinglish`, `marathi`, `tamil`), mode (`VOICE`, `AUTO`, `COMMAND`, `CONVERSATION`), and optional context; streams SSE events (`event: delta`, `event: final`, or `event: error`) plus `: keepalive` heartbeats while waiting on upstream reasoning.

## Tests

```bash
pytest -v
```

Live NVIDIA API integration tests are skipped automatically unless `NVIDIA_API_KEY` is configured and `RUN_LIVE_NVIDIA_TESTS=1` is set.
