from enum import Enum
import re
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

_CONTROL_CHAR_RE = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
_DISALLOWED_SCHEME_RE = re.compile(r"(?i)\b(?:https?|javascript|data|file|intent|tel)\s*:")
_TIME_STR_RE = re.compile(r"^([01]?\d|2[0-3]):([0-5]\d)$")
_PHONE_ALLOWED_CHARS_RE = re.compile(r"^[+\d\s\-().]+$")
_PHONE_EXTENSION_RE = re.compile(r"(?i)(?:\b(?:ext\.?|extension|ex)\b|[,;#]|(?<=\d)\s*x)\s*\d*")
_MULTI_TARGET_RE = re.compile(r"(?i)(?:\bor\b|\band\b|[/|])")


def sanitize_text(value: str, *, allow_newlines: bool = False, max_length: int = 4000) -> str:
    cleaned = _CONTROL_CHAR_RE.sub("", value)
    if not allow_newlines:
        cleaned = cleaned.replace("\r", " ").replace("\n", " ").replace("\t", " ")
    return cleaned.strip()[:max_length]


class MobLanguage(str, Enum):
    ENGLISH = "english"
    ENGLISH_IN = "english_in"
    HINDI = "hindi"
    HINGLISH = "hinglish"
    MARATHI = "marathi"
    TAMIL = "tamil"

    @classmethod
    def normalize(cls, raw: object) -> "MobLanguage":
        if isinstance(raw, cls):
            return raw
        if not isinstance(raw, str):
            raise ValueError("language must be a string.")
        key = raw.strip().lower().replace("_", "-")
        mapping = {
            "english": cls.ENGLISH,
            "en": cls.ENGLISH,
            "en-us": cls.ENGLISH,
            "en-gb": cls.ENGLISH,
            "english-in": cls.ENGLISH_IN,
            "english (india)": cls.ENGLISH_IN,
            "en-in": cls.ENGLISH_IN,
            "hindi": cls.HINDI,
            "hi": cls.HINDI,
            "hi-in": cls.HINDI,
            "hinglish": cls.HINGLISH,
            "hi-latn": cls.HINGLISH,
            "marathi": cls.MARATHI,
            "mr": cls.MARATHI,
            "mr-in": cls.MARATHI,
            "tamil": cls.TAMIL,
            "ta": cls.TAMIL,
            "ta-in": cls.TAMIL,
        }
        if key not in mapping:
            raise ValueError(
                f"Unsupported language '{raw}'. Supported values: english, english_in, hindi, hinglish, marathi, tamil."
            )
        return mapping[key]


class InteractionMode(str, Enum):
    VOICE = "VOICE"
    AUTO = "AUTO"
    COMMAND = "COMMAND"
    CONVERSATION = "CONVERSATION"

    @classmethod
    def normalize(cls, raw: object) -> "InteractionMode":
        if isinstance(raw, cls):
            return raw
        if not isinstance(raw, str):
            raise ValueError("mode must be a string.")
        key = raw.strip().upper()
        try:
            return cls(key)
        except ValueError as exc:
            raise ValueError(
                f"Unsupported interaction mode '{raw}'. Supported values: VOICE, AUTO, COMMAND, CONVERSATION."
            ) from exc


class DeviceActionType(str, Enum):
    NONE = "NONE"
    DIAL_PHONE = "DIAL_PHONE"
    SET_ALARM = "SET_ALARM"
    CREATE_REMINDER = "CREATE_REMINDER"
    OPEN_MAPS = "OPEN_MAPS"


class ConversationMessage(BaseModel):
    model_config = ConfigDict(extra="forbid")

    role: Literal["user", "assistant"]
    content: str = Field(min_length=1, max_length=4000)

    @field_validator("content")
    @classmethod
    def clean_content(cls, value: str) -> str:
        cleaned = sanitize_text(value, allow_newlines=True, max_length=4000)
        if not cleaned:
            raise ValueError("Message content must not be blank.")
        return cleaned


class AssistantContext(BaseModel):
    model_config = ConfigDict(extra="forbid")

    user_name: str | None = Field(default=None, max_length=80)
    timezone: str | None = Field(default=None, max_length=64)
    locale: str | None = Field(default=None, max_length=32)
    device_capabilities: list[DeviceActionType] | None = Field(default=None, max_length=8)

    @field_validator("user_name", "timezone", "locale")
    @classmethod
    def clean_optional_text(cls, value: str | None) -> str | None:
        if value is None:
            return None
        cleaned = sanitize_text(value, allow_newlines=False, max_length=80)
        return cleaned or None


class ChatRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    messages: list[ConversationMessage] = Field(min_length=1, max_length=24)
    language: MobLanguage = MobLanguage.ENGLISH
    mode: InteractionMode = InteractionMode.VOICE
    context: AssistantContext | None = None

    @field_validator("language", mode="before")
    @classmethod
    def parse_language(cls, value: object) -> MobLanguage:
        return MobLanguage.normalize(value)

    @field_validator("mode", mode="before")
    @classmethod
    def parse_mode(cls, value: object) -> InteractionMode:
        return InteractionMode.normalize(value)

    @model_validator(mode="after")
    def require_final_user_turn(self) -> "ChatRequest":
        if self.messages[-1].role != "user":
            raise ValueError("The last message in 'messages' must have role='user'.")
        return self


class MobAssistantResponse(BaseModel):
    model_config = ConfigDict(extra="forbid")

    reply: str = Field(min_length=1, max_length=4000)
    mode: Literal["VOICE", "COMMAND", "CONVERSATION"]
    actionType: DeviceActionType = DeviceActionType.NONE
    actionLabel: str = ""
    actionPayload: dict[str, Any] = Field(default_factory=dict)


_DEFAULT_ACTION_LABELS: dict[DeviceActionType, str] = {
    DeviceActionType.DIAL_PHONE: "Open Dialer",
    DeviceActionType.SET_ALARM: "Set Alarm",
    DeviceActionType.CREATE_REMINDER: "Save Reminder",
    DeviceActionType.OPEN_MAPS: "Open Maps",
}


def _normalize_phone_payload(raw_payload: Any) -> dict[str, Any] | None:
    if not isinstance(raw_payload, dict):
        return None

    raw_number = raw_payload.get("phoneNumber") or raw_payload.get("phone_number") or raw_payload.get("number")
    raw_contact = raw_payload.get("contactName") or raw_payload.get("contact_name") or raw_payload.get("name")

    normalized: dict[str, Any] = {}

    if isinstance(raw_number, str) and raw_number.strip():
        candidate = sanitize_text(raw_number, max_length=32)
        if (
            _DISALLOWED_SCHEME_RE.search(candidate)
            or _PHONE_EXTENSION_RE.search(candidate)
            or _MULTI_TARGET_RE.search(candidate)
            or not _PHONE_ALLOWED_CHARS_RE.match(candidate)
        ):
            return None
        if "+" in candidate[1:]:
            return None
        digits = "".join(ch for ch in candidate if ch.isdigit())
        if len(digits) < 7 or len(digits) > 15:
            return None
        if all(ch == "0" for ch in digits):
            return None
        if candidate.startswith("+") and digits.startswith("0"):
            return None
        normalized_num = f"+{digits}" if candidate.startswith("+") else digits
        normalized["phoneNumber"] = normalized_num

    if isinstance(raw_contact, str) and raw_contact.strip():
        contact = sanitize_text(raw_contact, max_length=60)
        if (
            not contact
            or _DISALLOWED_SCHEME_RE.search(contact)
            or _PHONE_EXTENSION_RE.search(contact)
            or _MULTI_TARGET_RE.search(contact)
            or any(ch.isdigit() for ch in contact)
            or any(ch in contact for ch in (";", "*", "#", "<", ">", ","))
        ):
            return None
        normalized["contactName"] = contact

    return normalized or None


def _normalize_alarm_payload(raw_payload: Any) -> dict[str, Any] | None:
    hour: int | None = None
    minute: int | None = None
    label = "MOB Reminder"

    if isinstance(raw_payload, dict):
        raw_hour = raw_payload.get("hour")
        raw_minute = raw_payload.get("minute")
        if (
            isinstance(raw_hour, int)
            and not isinstance(raw_hour, bool)
            and isinstance(raw_minute, int)
            and not isinstance(raw_minute, bool)
        ):
            hour = raw_hour
            minute = raw_minute
        else:
            raw_time = raw_payload.get("time24") or raw_payload.get("time")
            if isinstance(raw_time, str):
                match = _TIME_STR_RE.match(raw_time.strip())
                if match:
                    hour = int(match.group(1))
                    minute = int(match.group(2))

        raw_label = raw_payload.get("label")
        if isinstance(raw_label, str) and raw_label.strip():
            cleaned_label = sanitize_text(raw_label, max_length=60)
            if cleaned_label:
                label = cleaned_label
    elif isinstance(raw_payload, str):
        parts = raw_payload.split("|", 1)
        match = _TIME_STR_RE.match(parts[0].strip())
        if match:
            hour = int(match.group(1))
            minute = int(match.group(2))
        if len(parts) > 1 and parts[1].strip():
            label = sanitize_text(parts[1], max_length=60) or "MOB Reminder"

    if hour is None or minute is None or not (0 <= hour <= 23) or not (0 <= minute <= 59):
        return None

    return {
        "hour": hour,
        "minute": minute,
        "time24": f"{hour:02d}:{minute:02d}",
        "label": label,
    }


def _normalize_reminder_payload(raw_payload: Any) -> dict[str, Any] | None:
    if not isinstance(raw_payload, dict):
        return None
    raw_title = raw_payload.get("title")
    if not isinstance(raw_title, str):
        return None
    title = sanitize_text(raw_title, max_length=80)
    if not title or _DISALLOWED_SCHEME_RE.search(title):
        return None

    normalized: dict[str, Any] = {"title": title}
    raw_due = raw_payload.get("dueAt") or raw_payload.get("due_at")
    if isinstance(raw_due, str) and raw_due.strip():
        due = sanitize_text(raw_due, max_length=40)
        if due:
            normalized["dueAt"] = due

    raw_notes = raw_payload.get("notes")
    if isinstance(raw_notes, str) and raw_notes.strip():
        notes = sanitize_text(raw_notes, max_length=120)
        if notes:
            normalized["notes"] = notes

    return normalized


def _normalize_maps_payload(raw_payload: Any) -> dict[str, Any] | None:
    if not isinstance(raw_payload, dict):
        return None
    raw_query = raw_payload.get("query") or raw_payload.get("destination")
    if not isinstance(raw_query, str):
        return None
    query = sanitize_text(raw_query, max_length=100)
    if not query or _DISALLOWED_SCHEME_RE.search(query):
        return None
    return {"query": query}


def validate_and_normalize_model_output(
    raw_data: dict[str, Any],
    requested_mode: InteractionMode = InteractionMode.VOICE,
) -> MobAssistantResponse:
    if not isinstance(raw_data, dict):
        raise ValueError("Assistant output must be a JSON object.")

    raw_reply = raw_data.get("reply")
    if not isinstance(raw_reply, str):
        raise ValueError("Assistant output missing string 'reply'.")
    reply = sanitize_text(raw_reply, allow_newlines=True, max_length=4000)
    if not reply:
        raise ValueError("Assistant output returned an empty 'reply'.")

    raw_action_type = raw_data.get("actionType", "NONE")
    action_type = DeviceActionType.NONE
    if isinstance(raw_action_type, str):
        try:
            action_type = DeviceActionType(raw_action_type.strip().upper())
        except ValueError:
            action_type = DeviceActionType.NONE

    raw_payload = raw_data.get("actionPayload", {})
    normalized_payload: dict[str, Any] = {}

    if action_type == DeviceActionType.DIAL_PHONE:
        validated = _normalize_phone_payload(raw_payload)
        if validated is None:
            action_type = DeviceActionType.NONE
        else:
            normalized_payload = validated
    elif action_type == DeviceActionType.SET_ALARM:
        validated = _normalize_alarm_payload(raw_payload)
        if validated is None:
            action_type = DeviceActionType.NONE
        else:
            normalized_payload = validated
    elif action_type == DeviceActionType.CREATE_REMINDER:
        validated = _normalize_reminder_payload(raw_payload)
        if validated is None:
            action_type = DeviceActionType.NONE
        else:
            normalized_payload = validated
    elif action_type == DeviceActionType.OPEN_MAPS:
        validated = _normalize_maps_payload(raw_payload)
        if validated is None:
            action_type = DeviceActionType.NONE
        else:
            normalized_payload = validated
    else:
        action_type = DeviceActionType.NONE
        normalized_payload = {}

    if action_type == DeviceActionType.NONE:
        action_label = ""
        normalized_payload = {}
    else:
        raw_label = raw_data.get("actionLabel")
        cleaned_label = (
            sanitize_text(raw_label, max_length=40) if isinstance(raw_label, str) else ""
        )
        action_label = cleaned_label or _DEFAULT_ACTION_LABELS[action_type]

    default_non_command_mode: Literal["VOICE", "CONVERSATION"] = (
        "VOICE" if requested_mode == InteractionMode.VOICE else "CONVERSATION"
    )
    raw_mode = raw_data.get("mode")
    normalized_mode: Literal["VOICE", "COMMAND", "CONVERSATION"]
    if isinstance(raw_mode, str) and raw_mode.strip().upper() in {"VOICE", "COMMAND", "CONVERSATION"}:
        candidate_mode = raw_mode.strip().upper()
        if candidate_mode == "COMMAND" and action_type == DeviceActionType.NONE:
            normalized_mode = default_non_command_mode
        else:
            normalized_mode = candidate_mode  # type: ignore[assignment]
    elif action_type != DeviceActionType.NONE:
        normalized_mode = "COMMAND"
    else:
        normalized_mode = default_non_command_mode

    return MobAssistantResponse(
        reply=reply,
        mode=normalized_mode,
        actionType=action_type,
        actionLabel=action_label,
        actionPayload=normalized_payload,
    )
