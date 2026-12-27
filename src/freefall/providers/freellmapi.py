"""First-class FreeLLMAPI provider adapter and live model discovery.

Connects to any FreeLLMAPI instance (default ``http://127.0.0.1:31415/v1`` or
a LAN/HTTPS tunnel address), probes ``GET <BASE>/models?available=true`` with
``Authorization: Bearer <KEY>``, and applies the exact smart model rules:

- Router models are shown first and prioritized for auto-selection:
  ``auto``, ``auto:fast``, ``auto:smart``, ``auto:reliable``,
  ``auto:balanced``, ``auto:cheap``, plus any returned ``auto:*`` ID.
- ``"fusion"`` is NEVER included or selected anywhere.
- Pinned individual models are filtered to chat/tool/vision capable entries
  (max 150), excluding embedding, image-generation, TTS, whisper/audio-only
  models, and ``claude-*`` aliases.
- Short keys (like ``api``) are accepted without complaint; keys are never
  logged, printed, or echoed in error messages.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from typing import Any

from ..config import _is_loopback
from ..redact import redact_provider_text
from .base import ProviderError

DEFAULT_BASE_URL = "http://127.0.0.1:31415/v1"
MAX_PINNED_MODELS = 150

ROUTER_ORDER: tuple[str, ...] = (
    "auto",
    "auto:fast",
    "auto:smart",
    "auto:reliable",
    "auto:balanced",
    "auto:cheap",
)

# Model ID substrings excluded from the pinned chat/tool/vision picker.
_EXCLUDED_SUBSTRINGS: tuple[str, ...] = (
    "embed",
    "embedding",
    "rerank",
    "whisper",
    "tts",
    "text-to-speech",
    "speech",
    "audio-only",
    "transcribe",
    "asr",
    "dall-e",
    "dalle",
    "imagen",
    "stable-diffusion",
    "flux",
    "sdxl",
    "midjourney",
    "ideogram",
    "recraft",
    "image-gen",
    "moderation",
    "bge-",
)


def is_forbidden_model(model_id: str) -> bool:
    """Return True if ``model_id`` is explicitly forbidden (``fusion``)."""
    mid = model_id.strip().lower()
    return mid == "fusion" or mid.startswith("fusion:") or mid.endswith("/fusion")


def _is_non_chat_model(model_id: str, meta: dict[str, Any] | None = None) -> bool:
    mid = model_id.strip().lower()
    if not mid:
        return True
    if is_forbidden_model(mid):
        return True
    # Exclude claude-* aliases when building the pinned FreeLLMAPI list.
    if mid.startswith("claude-"):
        return True
    if any(tok in mid for tok in _EXCLUDED_SUBSTRINGS):
        return True
    if meta:
        mtype = str(meta.get("type") or meta.get("object") or "").lower()
        if mtype in {"embedding", "audio", "image", "tts", "stt", "moderation"}:
            return True
        caps = meta.get("capabilities")
        if isinstance(caps, dict):
            if caps.get("chat") is False and caps.get("tools") is False and caps.get("vision") is False:
                return True
        outputs = (meta.get("architecture") or {}).get("output_modalities") if isinstance(meta.get("architecture"), dict) else None
        if isinstance(outputs, list) and outputs and "text" not in outputs:
            return True
    return False


@dataclass(frozen=True)
class FreeLlmApiModels:
    routers: list[str]
    pinned: list[str]
    all_models: list[str]
    default_planner: str
    default_decider: str


def build_model_list(raw_data: Any) -> FreeLlmApiModels:
    """Build the curated FreeLLMAPI router + pinned model list.

    Guarantees:
    - Always includes standard routers (``auto``, ``auto:fast``, ``auto:smart``,
      ``auto:reliable``, ``auto:balanced``, ``auto:cheap``) plus returned
      ``auto:*`` models.
    - NEVER includes ``"fusion"`` anywhere.
    - Excludes embedding, image-gen, TTS, whisper/audio-only, and ``claude-*``
      aliases from ``pinned``.
    - Caps ``pinned`` at ``MAX_PINNED_MODELS`` (150).
    """
    entries: list[dict[str, Any]] = []
    if isinstance(raw_data, dict):
        data = raw_data.get("data")
        if isinstance(data, list):
            entries = [e for e in data if isinstance(e, dict)]
    elif isinstance(raw_data, list):
        entries = [e for e in raw_data if isinstance(e, dict)]

    seen_routers: set[str] = set()
    routers: list[str] = []
    for r in ROUTER_ORDER:
        if not is_forbidden_model(r) and r not in seen_routers:
            routers.append(r)
            seen_routers.add(r)

    pinned: list[str] = []
    seen_pinned: set[str] = set()
    available_ids: set[str] = set()

    for entry in entries:
        mid = str(entry.get("id") or "").strip()
        if not mid or is_forbidden_model(mid):
            continue
        available_ids.add(mid)
        if mid.lower().startswith("auto:") or mid.lower() == "auto":
            if mid not in seen_routers:
                routers.append(mid)
                seen_routers.add(mid)
            continue
        if _is_non_chat_model(mid, entry):
            continue
        if mid not in seen_pinned:
            pinned.append(mid)
            seen_pinned.add(mid)

    pinned = sorted(pinned)[:MAX_PINNED_MODELS]
    all_models = [*routers, *pinned]

    planner_id = "auto:smart" if ("auto:smart" in available_ids or not available_ids) else "auto"
    decider_id = "auto:fast" if ("auto:fast" in available_ids or not available_ids) else "auto"

    return FreeLlmApiModels(
        routers=routers,
        pinned=pinned,
        all_models=all_models,
        default_planner=f"freellmapi:{planner_id}",
        default_decider=f"freellmapi:{decider_id}",
    )


def resolve_base_url(configured: str = "") -> str:
    """Resolve FreeLLMAPI base URL from explicit arg, env, or default."""
    raw = (
        configured.strip()
        or os.environ.get("FREELLMAPI_BASE_URL", "").strip()
        or os.environ.get("FREEFALL_FREELLMAPI_BASE_URL", "").strip()
        or DEFAULT_BASE_URL
    )
    return raw.rstrip("/")


def resolve_api_key(config: Any = None) -> str | None:
    """Resolve FreeLLMAPI key, supporting ``FREELLMAPI_API_KEY`` and ``FREELLMAPI_KEY``."""
    if config is not None:
        key = config.api_key("freellmapi")
        if key:
            return key
    for env_name in ("FREELLMAPI_API_KEY", "FREELLMAPI_KEY"):
        val = os.environ.get(env_name)
        if val:
            return val
    return None


def probe_freellmapi(
    base_url: str = "",
    api_key: str | None = None,
    *,
    timeout: float = 8.0,
    transport: Any = None,
) -> FreeLlmApiModels:
    """Synchronously probe ``GET <BASE>/models?available=true`` and return curated models.

    Raises ``ProviderError`` with clean, key-scrubbed, user-friendly diagnostics.
    """
    import httpx

    url_base = resolve_base_url(base_url)
    endpoint = f"{url_base}/models?available=true"
    headers = {"accept": "application/json"}
    if api_key:
        headers["authorization"] = f"Bearer {api_key}"

    host = httpx.URL(url_base).host or url_base
    try:
        with httpx.Client(
            timeout=httpx.Timeout(timeout),
            transport=transport,
            follow_redirects=False,
            trust_env=not _is_loopback(host),
        ) as client:
            resp = client.get(endpoint, headers=headers)
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.ReadTimeout, httpx.NetworkError):
        raise ProviderError(
            f"FreeLLMAPI is not running or unreachable at {url_base}. "
            "Start FreeLLMAPI or check the IP/port."
        ) from None
    except httpx.HTTPError as exc:
        detail = redact_provider_text(str(exc), (api_key,) if api_key else ())[:180]
        raise ProviderError(
            f"Could not reach FreeLLMAPI at {url_base}: {detail}",
        ) from None

    if resp.status_code in (401, 403):
        raise ProviderError(
            "Invalid FreeLLMAPI API key. Please check your key and try again.",
            status=resp.status_code,
        )
    if resp.status_code >= 400:
        raise ProviderError(
            f"FreeLLMAPI returned HTTP {resp.status_code} from {url_base}.",
            status=resp.status_code,
        )
    try:
        body = resp.json()
    except ValueError:
        raise ProviderError(f"FreeLLMAPI at {url_base} did not return valid JSON from /models.") from None

    return build_model_list(body)


class FreeLlmApiProvider:
    """OpenAI-compatible streaming provider tuned for FreeLLMAPI."""

    vendor = "freellmapi"
    supports_images = True
    supports_audio_in = False

    def __init__(self, model: str, api_key: str | None, base_url: str, reasoning_effort: str = ""):
        chosen = (model or "auto:smart").strip()
        if is_forbidden_model(chosen):
            raise ProviderError(
                'Model "fusion" is disabled for FreeLLMAPI. Use "auto:smart", "auto:fast", or a specific model.'
            )
        self.model = chosen
        self.name = f"freellmapi:{chosen}"
        self._key = api_key
        self.base_url = base_url.rstrip("/")
        self.reasoning_effort = reasoning_effort.strip()
        self._delegate: Any = None
        self.timing: Any = None

    def _get_delegate(self) -> Any:
        if self._delegate is None:
            from .openai_compatible import OpenAICompatibleProvider

            self._delegate = OpenAICompatibleProvider(
                self.model,
                self._key,
                self.base_url,
                vendor="freellmapi",
                think_off=False,
                reasoning_effort=self.reasoning_effort,
            )
        return self._delegate

    def headers(self) -> dict[str, str]:
        h = {"content-type": "application/json"}
        if self._key:
            h["authorization"] = f"Bearer {self._key}"
        return h

    def payload(self, messages: Any, images: Any = (), max_tokens: int = 800) -> dict[str, Any]:
        return self._get_delegate().payload(messages, images, max_tokens)

    async def stream(self, messages: Any, *, images: Any = (), tools: Any = (), max_tokens: int = 800):
        delegate = self._get_delegate()
        self.timing = delegate.timing
        async for chunk in delegate.stream(messages, images=images, tools=tools, max_tokens=max_tokens):
            self.timing = delegate.timing
            yield chunk
        self.timing = delegate.timing


def create(model: str, config: Any) -> FreeLlmApiProvider:
    base_url = resolve_base_url(config.base_url_unchecked("freellmapi"))
    # Respect check_base_url for non-loopback public HTTP, allowing loopback cleanly.
    config_url = config.base_url("freellmapi") if base_url == config.base_url_unchecked("freellmapi") else base_url
    key = resolve_api_key(config)
    return FreeLlmApiProvider(
        model or "auto:smart",
        key,
        config_url or base_url,
        reasoning_effort=getattr(config, "reasoning_effort", ""),
    )
