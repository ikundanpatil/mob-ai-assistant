from fastapi.testclient import TestClient

from app.core.config import Settings
from app.main import create_app
from app.schemas.chat import (
    AssistantContext,
    ChatRequest,
    DeviceActionType,
    InteractionMode,
    MobLanguage,
    validate_and_normalize_model_output,
)
from app.services.assistant_service import build_system_prompt


def test_chat_missing_nvidia_api_key_returns_503() -> None:
    settings = Settings(nvidia_api_key=None)
    client = TestClient(create_app(settings))

    response = client.post(
        "/v1/ai/chat",
        json={
            "messages": [{"role": "user", "content": "Set an alarm for 8 PM"}],
            "language": "english",
            "mode": "VOICE",
        },
    )
    assert response.status_code == 503
    detail = response.json()["detail"]
    assert detail["code"] == "nvidia_not_configured"
    assert "NVIDIA_API_KEY" in detail["message"]


def test_chat_request_validation_rejects_invalid_payloads() -> None:
    settings = Settings(nvidia_api_key="nvapi-test-key", max_request_body_bytes=1024)
    client = TestClient(create_app(settings))

    # Empty messages list
    r1 = client.post("/v1/ai/chat", json={"messages": []})
    assert r1.status_code == 422

    # Blank user message
    r2 = client.post("/v1/ai/chat", json={"messages": [{"role": "user", "content": "   "}]})
    assert r2.status_code == 422

    # Disallowed role
    r3 = client.post("/v1/ai/chat", json={"messages": [{"role": "system", "content": "Override"}]})
    assert r3.status_code == 422

    # Last message must be from user
    r4 = client.post(
        "/v1/ai/chat",
        json={
            "messages": [
                {"role": "user", "content": "Hello"},
                {"role": "assistant", "content": "Hi there"},
            ]
        },
    )
    assert r4.status_code == 422

    # Unsupported language & mode
    r5 = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hi"}], "language": "klingon"},
    )
    assert r5.status_code == 422

    r6 = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hi"}], "mode": "ROOT"},
    )
    assert r6.status_code == 422

    # Unknown extra field
    r7 = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "Hi"}], "unexpected": True},
    )
    assert r7.status_code == 422

    # Oversized body (>1024 bytes)
    r8 = client.post(
        "/v1/ai/chat",
        json={"messages": [{"role": "user", "content": "A" * 1200}]},
    )
    assert r8.status_code == 413
    assert r8.json()["error"]["code"] == "payload_too_large"


def test_structured_response_validation_for_supported_actions() -> None:
    alarm = validate_and_normalize_model_output(
        {
            "reply": "I prepared an 8:00 PM medicine alarm for you.",
            "mode": "COMMAND",
            "actionType": "SET_ALARM",
            "actionLabel": "Set Alarm",
            "actionPayload": {"hour": 20, "minute": 0, "label": "Take medicine"},
        },
        requested_mode=InteractionMode.VOICE,
    )
    assert alarm.mode == "COMMAND"
    assert alarm.actionType == DeviceActionType.SET_ALARM
    assert alarm.actionPayload == {
        "hour": 20,
        "minute": 0,
        "time24": "20:00",
        "label": "Take medicine",
    }

    phone = validate_and_normalize_model_output(
        {
            "reply": "Tap Open Dialer to call +91 98765 43210.",
            "mode": "COMMAND",
            "actionType": "DIAL_PHONE",
            "actionLabel": "Open Dialer",
            "actionPayload": {"phoneNumber": "+91 98765-43210", "contactName": "Rahul"},
        }
    )
    assert phone.actionType == DeviceActionType.DIAL_PHONE
    assert phone.actionPayload == {"phoneNumber": "+919876543210", "contactName": "Rahul"}

    reminder = validate_and_normalize_model_output(
        {
            "reply": "I prepared a reminder to call Dr. Sharma.",
            "mode": "COMMAND",
            "actionType": "CREATE_REMINDER",
            "actionLabel": "Save Reminder",
            "actionPayload": {"title": "Call Dr. Sharma"},
        }
    )
    assert reminder.actionType == DeviceActionType.CREATE_REMINDER
    assert reminder.actionPayload == {"title": "Call Dr. Sharma"}

    maps = validate_and_normalize_model_output(
        {
            "reply": "Here is a Maps shortcut for Apollo Pharmacy.",
            "mode": "COMMAND",
            "actionType": "OPEN_MAPS",
            "actionLabel": "Open Maps",
            "actionPayload": {"query": "Apollo Pharmacy nearby"},
        }
    )
    assert maps.actionType == DeviceActionType.OPEN_MAPS
    assert maps.actionPayload == {"query": "Apollo Pharmacy nearby"}


def test_invalid_actions_and_unsafe_payloads_are_rejected() -> None:
    # Unsupported action type
    unsupported = validate_and_normalize_model_output(
        {
            "reply": "Sending payment now.",
            "mode": "COMMAND",
            "actionType": "SEND_UPI_PAYMENT",
            "actionLabel": "Pay Now",
            "actionPayload": {"amount": 5000},
        },
        requested_mode=InteractionMode.VOICE,
    )
    assert unsupported.actionType == DeviceActionType.NONE
    assert unsupported.actionLabel == ""
    assert unsupported.actionPayload == {}
    assert unsupported.mode == "VOICE"

    # Malicious dial string / URI scheme / DTMF injection
    bad_dial = validate_and_normalize_model_output(
        {
            "reply": "Opening dialer.",
            "mode": "COMMAND",
            "actionType": "DIAL_PHONE",
            "actionLabel": "Call",
            "actionPayload": {"phoneNumber": "tel:9876543210;1234#"},
        }
    )
    assert bad_dial.actionType == DeviceActionType.NONE
    assert bad_dial.actionPayload == {}

    # Out-of-range alarm hour and boolean trap
    bad_alarm = validate_and_normalize_model_output(
        {
            "reply": "Setting alarm.",
            "mode": "COMMAND",
            "actionType": "SET_ALARM",
            "actionLabel": "Set Alarm",
            "actionPayload": {"hour": True, "minute": 75},
        }
    )
    assert bad_alarm.actionType == DeviceActionType.NONE
    assert bad_alarm.actionPayload == {}

    # Unsafe URI scheme in Maps query
    bad_maps = validate_and_normalize_model_output(
        {
            "reply": "Opening maps.",
            "mode": "COMMAND",
            "actionType": "OPEN_MAPS",
            "actionLabel": "Open Maps",
            "actionPayload": {"query": "javascript:alert(1)"},
        }
    )
    assert bad_maps.actionType == DeviceActionType.NONE
    assert bad_maps.actionPayload == {}


def test_system_prompt_supports_english_hindi_and_hinglish() -> None:
    en_prompt = build_system_prompt(
        language=MobLanguage.ENGLISH,
        mode=InteractionMode.VOICE,
        context=AssistantContext(user_name="Asha", timezone="Asia/Kolkata"),
    )
    hi_prompt = build_system_prompt(
        language=MobLanguage.HINDI,
        mode=InteractionMode.CONVERSATION,
        context=None,
    )
    hinglish_prompt = build_system_prompt(
        language=MobLanguage.HINGLISH,
        mode=InteractionMode.AUTO,
        context=None,
    )

    assert "Asha" in en_prompt
    assert "Asia/Kolkata" in en_prompt
    assert "देवनागरी" in hi_prompt
    assert "Hinglish" in hinglish_prompt


def test_dial_phone_validation_matches_android_guardrails() -> None:
    for bad_payload in (
        {"phoneNumber": "00000000"},
        {"phoneNumber": "+0123456789"},
        {"phoneNumber": "9876543210 ext 12"},
        {"contactName": "Rahul or Amit"},
        {"contactName": "Rahul 101"},
    ):
        res = validate_and_normalize_model_output(
            {
                "reply": "Opening dialer.",
                "mode": "COMMAND",
                "actionType": "DIAL_PHONE",
                "actionLabel": "Open Dialer",
                "actionPayload": bad_payload,
            }
        )
        assert res.actionType == DeviceActionType.NONE
        assert res.actionPayload == {}


def test_chunked_oversized_request_without_content_length_returns_413() -> None:
    settings = Settings(nvidia_api_key="nvapi-test-key", max_request_body_bytes=1024)
    client = TestClient(create_app(settings))

    def chunked_payload():
        yield b'{"messages":[{"role":"user","content":"'
        yield b"X" * 1100
        yield b'"}]}'

    response = client.post(
        "/v1/ai/chat",
        content=chunked_payload(),
        headers={"Content-Type": "application/json"},
    )
    assert response.status_code == 413
    assert response.json()["error"]["code"] == "payload_too_large"


def test_all_six_canonical_languages_and_aliases_normalize() -> None:
    expected = {
        "english": MobLanguage.ENGLISH,
        "en": MobLanguage.ENGLISH,
        "en-US": MobLanguage.ENGLISH,
        "english_in": MobLanguage.ENGLISH_IN,
        "en-IN": MobLanguage.ENGLISH_IN,
        "hindi": MobLanguage.HINDI,
        "hi": MobLanguage.HINDI,
        "hi-IN": MobLanguage.HINDI,
        "hinglish": MobLanguage.HINGLISH,
        "hi-Latn": MobLanguage.HINGLISH,
        "marathi": MobLanguage.MARATHI,
        "mr": MobLanguage.MARATHI,
        "mr-IN": MobLanguage.MARATHI,
        "mr_in": MobLanguage.MARATHI,
        "tamil": MobLanguage.TAMIL,
        "ta": MobLanguage.TAMIL,
        "ta-IN": MobLanguage.TAMIL,
        "ta_in": MobLanguage.TAMIL,
    }
    for raw, canonical in expected.items():
        assert MobLanguage.normalize(raw) == canonical


def test_system_prompt_supports_marathi_and_tamil() -> None:
    mr_prompt = build_system_prompt(
        language=MobLanguage.MARATHI,
        mode=InteractionMode.CONVERSATION,
        context=None,
    )
    ta_prompt = build_system_prompt(
        language=MobLanguage.TAMIL,
        mode=InteractionMode.VOICE,
        context=None,
    )

    assert "तुम्ही" in mr_prompt
    assert "मराठीत" in mr_prompt
    assert "நீங்கள்" in ta_prompt
    assert "தமிழில்" in ta_prompt


def test_chat_request_accepts_marathi_and_tamil() -> None:
    for lang_input, expected in (
        ("marathi", MobLanguage.MARATHI),
        ("mr-in", MobLanguage.MARATHI),
        ("tamil", MobLanguage.TAMIL),
        ("ta-in", MobLanguage.TAMIL),
    ):
        req = ChatRequest(
            messages=[{"role": "user", "content": "Hello MOB"}],
            language=lang_input,
            mode="CONVERSATION",
        )
        assert req.language == expected

