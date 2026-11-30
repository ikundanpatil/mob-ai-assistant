from dataclasses import dataclass
import json
import re
from typing import Any, AsyncIterator

from app.schemas.chat import (
    AssistantContext,
    ChatRequest,
    InteractionMode,
    MobAssistantResponse,
    MobLanguage,
    validate_and_normalize_model_output,
)
from app.services.nvidia_client import (
    NvidiaChatClient,
    NvidiaClientError,
    NvidiaMalformedResponseError,
)


@dataclass(frozen=True)
class ReplyDeltaEvent:
    delta: str
    reply: str


@dataclass(frozen=True)
class FinalResponseEvent:
    response: MobAssistantResponse


@dataclass(frozen=True)
class ErrorStreamEvent:
    code: str
    message: str
    status_code: int = 502


AssistantStreamEvent = ReplyDeltaEvent | FinalResponseEvent | ErrorStreamEvent

_FENCE_START_RE = re.compile(r"^\s*```(?:json)?\s*\r?\n?", re.IGNORECASE)
_FENCE_END_RE = re.compile(r"\r?\n?\s*```\s*$")


def build_system_prompt(
    *,
    language: MobLanguage,
    mode: InteractionMode,
    context: AssistantContext | None,
) -> str:
    language_guidance = {
        MobLanguage.ENGLISH: (
            "Respond in simple, warm, everyday English suitable for elderly users. "
            "Avoid technical jargon and keep sentences short and clear."
        ),
        MobLanguage.ENGLISH_IN: (
            "Respond in clear, warm Indian English using everyday words familiar to older adults in India. "
            "Avoid technical jargon and keep sentences short and easy to hear aloud."
        ),
        MobLanguage.HINDI: (
            "सरल, सम्मानजनक और सहज हिंदी (देवनागरी लिपि) में उत्तर दें। "
            "हमेशा 'आप' का प्रयोग करें, कठिन तकनीकी शब्दों से बचें और छोटे, स्पष्ट वाक्य बोलें।"
        ),
        MobLanguage.HINGLISH: (
            "Respond in natural, respectful Hinglish (everyday Hindi + English written in Roman script, using 'aap'). "
            "Keep sentences short, friendly, and easy for elderly Indian users to understand and listen to."
        ),
        MobLanguage.MARATHI: (
            "सोप्या, आदरयुक्त आणि सहज मराठीत (देवनागरी लिपीत) उत्तर द्या. "
            "नेहमी 'तुम्ही' वापरून बोला, कठीण तांत्रिक शब्द टाळा आणि लहान, स्पष्ट वाक्ये वापरा."
        ),
        MobLanguage.TAMIL: (
            "எளிய, மரியாதையான மற்றும் இயல்பான தமிழில் (தமிழ் எழுத்துகளில்) பதிலளிக்கவும். "
            "எப்போதும் 'நீங்கள்' என்று மரியாதையுடன் அழைக்கவும், கடினமான தொழில்நுட்பச் சொற்களைத் தவிர்த்து சிறிய, தெளிவான வாக்கியங்களைப் பயன்படுத்தவும்."
        ),
    }[language]

    mode_guidance = {
        InteractionMode.VOICE: (
            "Optimize for spoken voice playback: concise, calm phrasing with numbered steps only when helpful. "
            "Set mode to 'COMMAND' when proposing a direct device action, or 'VOICE' for conversation."
        ),
        InteractionMode.AUTO: (
            "Choose 'COMMAND' when the user requests a supported phone action, otherwise 'CONVERSATION'."
        ),
        InteractionMode.COMMAND: (
            "Prioritize proposing a supported device action if the request maps safely to one; "
            "if key details like a phone number or contact are missing, ask one simple question with actionType='NONE'."
        ),
        InteractionMode.CONVERSATION: (
            "Prioritize calm step-by-step guidance or conversation with actionType='NONE' unless the user clearly asks for a phone action."
        ),
    }[mode]

    context_lines: list[str] = []
    if context:
        if context.user_name:
            context_lines.append(f"- User's preferred name: {context.user_name}")
        if context.timezone:
            context_lines.append(f"- User timezone: {context.timezone}")
        if context.locale:
            context_lines.append(f"- Device locale: {context.locale}")
        if context.device_capabilities is not None:
            caps = ", ".join(cap.value for cap in context.device_capabilities) or "NONE"
            context_lines.append(f"- Enabled device action proposals: {caps}")

    context_block = (
        "\nContext:\n" + "\n".join(context_lines)
        if context_lines
        else ""
    )

    return f"""You are MOB, a calm, patient, voice-first smartphone assistant designed for older adults and first-time smartphone users in India.

Language rules:
- {language_guidance}

Interaction mode rules:
- {mode_guidance}

Safety & device-action boundaries:
- You NEVER execute phone actions yourself. You only propose a structured action card for the Android app to validate and confirm with the user.
- Allowed actionType values ONLY: "NONE", "DIAL_PHONE", "SET_ALARM", "CREATE_REMINDER", "OPEN_MAPS".
- Never invent or claim to have completed payments, UPI transfers, cab rides, or orders. Guide the user calmly step by step instead.
- If a calling request has an ambiguous or missing recipient/number, ask a clarifying question and set actionType to "NONE".

Required JSON output format:
Return a single valid JSON object with "reply" as the FIRST key, and these exact top-level keys:
{{
  "reply": "string (warm, concise answer for the user)",
  "mode": "VOICE | COMMAND | CONVERSATION",
  "actionType": "NONE | DIAL_PHONE | SET_ALARM | CREATE_REMINDER | OPEN_MAPS",
  "actionLabel": "short 2-4 word button label, or empty string when actionType is NONE",
  "actionPayload": {{}}
}}

Action payload shapes:
- NONE: {{}}
- DIAL_PHONE: {{"phoneNumber": "+919876543210"}} and/or {{"contactName": "Rahul"}}
- SET_ALARM: {{"hour": 20, "minute": 0, "label": "Take medicine"}} (24-hour clock)
- CREATE_REMINDER: {{"title": "Doctor appointment"}}
- OPEN_MAPS: {{"query": "Apollo Hospital nearby"}}
{context_block}""".strip()


class PartialJsonReplyExtractor:
    """
    Incrementally extracts the top-level JSON `"reply"` string without emitting
    raw JSON syntax, incomplete escape sequences, or action metadata.
    """

    @classmethod
    def extract_partial_reply(cls, raw_input: str) -> str | None:
        i = cls._skip_whitespace_and_fence(raw_input)
        n = len(raw_input)
        if i >= n or raw_input[i] != "{":
            return None
        i += 1

        while i < n:
            i = cls._skip_whitespace(raw_input, i)
            if i >= n or raw_input[i] == "}":
                return None
            if raw_input[i] != '"':
                return None

            key_result = cls._read_complete_json_string(raw_input, i)
            if key_result is None:
                return None
            key, i = key_result

            i = cls._skip_whitespace(raw_input, i)
            if i >= n or raw_input[i] != ":":
                return None
            i = cls._skip_whitespace(raw_input, i + 1)
            if i >= n:
                return None

            if key == "reply" and raw_input[i] == '"':
                return cls._read_partial_json_string(raw_input, i).lstrip()

            next_idx = cls._skip_json_value(raw_input, i)
            if next_idx is None:
                return None
            i = cls._skip_whitespace(raw_input, next_idx)
            if i >= n:
                return None
            if raw_input[i] == ",":
                i += 1
            else:
                return None
        return None

    @staticmethod
    def _skip_whitespace_and_fence(text: str) -> int:
        i = PartialJsonReplyExtractor._skip_whitespace(text, 0)
        if text.startswith("```", i):
            nl = text.find("\n", i)
            if nl < 0:
                return len(text)
            i = PartialJsonReplyExtractor._skip_whitespace(text, nl + 1)
        return i

    @staticmethod
    def _skip_whitespace(text: str, start: int) -> int:
        n = len(text)
        while start < n and text[start].isspace():
            start += 1
        return start

    @classmethod
    def _read_complete_json_string(cls, text: str, open_quote_idx: int) -> tuple[str, int] | None:
        out: list[str] = []
        i = open_quote_idx + 1
        n = len(text)
        while i < n:
            ch = text[i]
            if ch == '"':
                return "".join(out), i + 1
            if ch == "\\":
                consumed = cls._append_escape(text, i, out)
                if consumed is None:
                    return None
                i += consumed
            else:
                out.append(ch)
                i += 1
        return None

    @classmethod
    def _read_partial_json_string(cls, text: str, open_quote_idx: int) -> str:
        out: list[str] = []
        i = open_quote_idx + 1
        n = len(text)
        while i < n:
            ch = text[i]
            if ch == '"':
                return "".join(out)
            if ch == "\\":
                consumed = cls._append_escape(text, i, out)
                if consumed is None:
                    break
                i += consumed
            else:
                out.append(ch)
                i += 1
        return "".join(out)

    @staticmethod
    def _append_escape(text: str, esc_idx: int, out: list[str]) -> int | None:
        if esc_idx + 1 >= len(text):
            return None
        nxt = text[esc_idx + 1]
        simple = {
            '"': '"',
            "\\": "\\",
            "/": "/",
            "b": "\b",
            "f": "\f",
            "n": "\n",
            "r": "\r",
            "t": "\t",
        }
        if nxt in simple:
            out.append(simple[nxt])
            return 2
        if nxt == "u":
            if esc_idx + 5 >= len(text):
                return None
            hex_part = text[esc_idx + 2 : esc_idx + 6]
            try:
                out.append(chr(int(hex_part, 16)))
            except ValueError:
                out.append("\\u" + hex_part)
            return 6
        out.append(nxt)
        return 2

    @classmethod
    def _skip_json_value(cls, text: str, start: int) -> int | None:
        n = len(text)
        if start >= n:
            return None
        ch = text[start]
        if ch == '"':
            return cls._skip_json_string(text, start)
        if ch in "{[":
            depth = 1
            i = start + 1
            while i < n and depth > 0:
                cur = text[i]
                if cur == '"':
                    nxt = cls._skip_json_string(text, i)
                    if nxt is None:
                        return None
                    i = nxt
                elif cur in "{[":
                    depth += 1
                    i += 1
                elif cur in "}]":
                    depth -= 1
                    i += 1
                else:
                    i += 1
            return i if depth == 0 else None
        i = start
        while i < n and text[i] not in ",}" and not text[i].isspace():
            i += 1
        return None if i >= n else i

    @staticmethod
    def _skip_json_string(text: str, open_quote_idx: int) -> int | None:
        i = open_quote_idx + 1
        n = len(text)
        while i < n:
            ch = text[i]
            if ch == '"':
                return i + 1
            if ch == "\\":
                if i + 1 >= n:
                    return None
                i += 2
            else:
                i += 1
        return None


def _parse_json_object(raw_text: str) -> dict[str, Any]:
    cleaned = _FENCE_START_RE.sub("", raw_text.strip(), count=1)
    cleaned = _FENCE_END_RE.sub("", cleaned, count=1).strip()
    try:
        parsed = json.loads(cleaned)
    except json.JSONDecodeError as exc:
        raise NvidiaMalformedResponseError(
            "Cloud AI returned a malformed JSON response."
        ) from exc
    if not isinstance(parsed, dict):
        raise NvidiaMalformedResponseError(
            "Cloud AI response must be a JSON object."
        )
    return parsed


class MobAssistantService:
    def __init__(self, nvidia_client: NvidiaChatClient) -> None:
        self._nvidia_client = nvidia_client

    async def stream_chat(self, request: ChatRequest) -> AsyncIterator[AssistantStreamEvent]:
        system_prompt = build_system_prompt(
            language=request.language,
            mode=request.mode,
            context=request.context,
        )
        upstream_messages: list[dict[str, str]] = [
            {"role": "system", "content": system_prompt},
            *[
                {"role": msg.role, "content": msg.content}
                for msg in request.messages[-12:]
            ],
        ]

        raw_buffer: list[str] = []
        last_emitted_reply = ""

        try:
            async for chunk in self._nvidia_client.stream_chat_completion(
                messages=upstream_messages
            ):
                if not chunk:
                    continue
                raw_buffer.append(chunk)
                partial_reply = PartialJsonReplyExtractor.extract_partial_reply(
                    "".join(raw_buffer)
                )
                if partial_reply and len(partial_reply) > len(last_emitted_reply):
                    if partial_reply.startswith(last_emitted_reply):
                        delta = partial_reply[len(last_emitted_reply) :]
                    else:
                        delta = partial_reply
                    last_emitted_reply = partial_reply
                    if delta:
                        yield ReplyDeltaEvent(delta=delta, reply=partial_reply)

            full_raw = "".join(raw_buffer).strip()
            if not full_raw:
                raise NvidiaMalformedResponseError("Cloud AI returned an empty response.")

            parsed_json = _parse_json_object(full_raw)
            try:
                normalized = validate_and_normalize_model_output(
                    parsed_json,
                    requested_mode=request.mode,
                )
            except ValueError as exc:
                raise NvidiaMalformedResponseError(str(exc)) from exc

            if not last_emitted_reply:
                yield ReplyDeltaEvent(delta=normalized.reply, reply=normalized.reply)
            elif len(normalized.reply) > len(last_emitted_reply) and normalized.reply.startswith(
                last_emitted_reply
            ):
                trailing = normalized.reply[len(last_emitted_reply) :]
                if trailing:
                    yield ReplyDeltaEvent(delta=trailing, reply=normalized.reply)

            yield FinalResponseEvent(response=normalized)
        except NvidiaClientError as exc:
            yield ErrorStreamEvent(
                code=exc.code,
                message=str(exc),
                status_code=exc.status_code,
            )
