"""Smart 1-field API key and endpoint auto-detection engine.

Detects the AI provider from key prefixes and/or custom/local server URLs,
probes the endpoint live, verifies available models, and recommends the best
Planner, Fast Decision, and STT backends with zero manual setup.

API keys are NEVER logged, printed, or returned inside messages.
"""

from __future__ import annotations

import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from dataclasses import dataclass, field
from typing import Any
from urllib.parse import urlsplit

from ..config import _is_loopback
from ..redact import redact_provider_text
from .base import ProviderError
from .freellmapi import build_model_list as build_freellmapi_models
from .freellmapi import probe_freellmapi
from .registry import PROVIDER_BY_ID, ProviderSpec, get_spec

# Prefix table ordered longest/most-specific first.
_KEY_PREFIX_MAP: tuple[tuple[str, str], ...] = (
    ("sk-ant-", "anthropic"),
    ("sk-or-", "openrouter"),
    ("sk-proj-", "openai"),
    ("sk-svcacct-", "openai"),
    ("AIza", "gemini"),
    ("gsk_", "groq"),
    ("xai-", "xai"),
    ("hf_", "huggingface"),
    ("nvapi-", "nvidia"),
    ("csk-", "cerebras"),
    ("fw_", "fireworks"),
    ("pplx-", "perplexity"),
    ("vck_", "vercel"),
    ("r8_", "replicate"),
)

# Ambiguous sk-* keys probed concurrently when no URL is supplied.
_AMBIGUOUS_SK_CANDIDATES: tuple[str, ...] = (
    "openai",
    "deepseek",
    "moonshot",
    "siliconflow",
    "together",
)

# Port -> provider ID hints for local/self-hosted endpoints.
_PORT_HINTS: dict[int, str] = {
    31415: "freellmapi",
    11434: "ollama",
    1234: "lmstudio",
    8000: "vllm",
    8080: "llamacpp",
}


@dataclass(frozen=True)
class DetectionResult:
    ok: bool
    provider_id: str
    display_name: str
    base_url: str
    planner_spec: str
    decider_spec: str
    stt_spec: str
    latency_ms: int
    available_models: list[str] = field(default_factory=list)
    message: str = ""
    error: str = ""
    fix_hint: str = ""

    def summary_badge(self) -> str:
        if self.ok:
            return (
                f"Connected to {self.display_name} • "
                f"Planner: {self.planner_spec} • "
                f"Fast Decider: {self.decider_spec} • "
                f"Latency: {self.latency_ms}ms"
            )
        return self.error or "Connection failed"


def detect_provider_hint(api_key: str = "", base_url: str = "") -> str | None:
    """Fast offline heuristic detecting a provider ID from key prefix and/or URL."""
    url = base_url.strip()
    if url:
        try:
            parts = urlsplit(url if "://" in url else f"http://{url}")
            host = (parts.hostname or "").lower()
            port = parts.port
        except ValueError:
            host, port = "", None
        if port in _PORT_HINTS:
            return _PORT_HINTS[port]
        if "freellmapi" in url.lower():
            return "freellmapi"
        if "openrouter.ai" in host:
            return "openrouter"
        if "api.openai.com" in host:
            return "openai"
        if "api.anthropic.com" in host:
            return "anthropic"
        if "generativelanguage.googleapis.com" in host:
            return "gemini"
        if "api.groq.com" in host:
            return "groq"
        if "api.deepseek.com" in host:
            return "deepseek"
        if "api.mistral.ai" in host:
            return "mistral"
        if "api.x.ai" in host:
            return "xai"
        if "api.together.xyz" in host:
            return "together"
        if "api.fireworks.ai" in host:
            return "fireworks"
        if "api.perplexity.ai" in host:
            return "perplexity"
        if "api.cohere" in host:
            return "cohere"
        if "api.cerebras.ai" in host:
            return "cerebras"
        if "api.sambanova.ai" in host:
            return "sambanova"
        if "api.deepinfra.com" in host:
            return "deepinfra"
        if "router.huggingface.co" in host:
            return "huggingface"
        if "integrate.api.nvidia.com" in host:
            return "nvidia"
        if "api.moonshot" in host:
            return "moonshot"
        if "dashscope" in host:
            return "qwen"
        if "bigmodel.cn" in host:
            return "zhipu"
        if "openai.azure.com" in host:
            return "azure"
        if "ai-gateway.vercel.sh" in host:
            return "vercel"
        return "openai-compatible"

    key = api_key.strip()
    if not key:
        return None
    for prefix, provider_id in _KEY_PREFIX_MAP:
        if key.startswith(prefix):
            return provider_id
    return None


def _normalize_url(raw: str) -> str:
    url = raw.strip().rstrip("/")
    if not url:
        return ""
    if "://" not in url:
        url = f"http://{url}"
    return url


def _scrub(text: str, key: str) -> str:
    extras = (key,) if key else ()
    return redact_provider_text(text, extras)[:240]


def _pick_models(spec: ProviderSpec, models: list[str]) -> tuple[str, str, str]:
    """Return ``(planner_spec, decider_spec, stt_spec)``."""
    planner = f"{spec.id}:{spec.default_planner}"
    if spec.id == "freellmapi":
        curated = build_freellmapi_models({"data": [{"id": m} for m in models]})
        return curated.default_planner, curated.default_decider, "on-device"
    if models:
        preferred = spec.default_planner
        chosen = preferred if preferred in models else models[0]
        planner = f"{spec.id}:{chosen}"
    decider = spec.default_decider or "local"
    stt = spec.default_stt if spec.supports_stt else "on-device"
    return planner, decider, stt


def _probe_single(
    spec: ProviderSpec,
    api_key: str,
    base_url: str,
    *,
    timeout: float = 8.0,
    transport: Any = None,
) -> DetectionResult:
    import httpx

    url = _normalize_url(base_url or spec.base_url)
    t0 = time.perf_counter()

    if spec.id == "freellmapi":
        try:
            curated = probe_freellmapi(url, api_key or None, timeout=timeout, transport=transport)
            ms = int((time.perf_counter() - t0) * 1000)
            return DetectionResult(
                ok=True,
                provider_id="freellmapi",
                display_name="FreeLLMAPI",
                base_url=url,
                planner_spec=curated.default_planner,
                decider_spec=curated.default_decider,
                stt_spec="on-device",
                latency_ms=ms,
                available_models=curated.all_models,
                message=f"Connected with {len(curated.routers)} routers and {len(curated.pinned)} pinned models.",
            )
        except ProviderError as exc:
            ms = int((time.perf_counter() - t0) * 1000)
            msg = _scrub(str(exc), api_key)
            hint = (
                "Check your FreeLLMAPI API key."
                if exc.status in (401, 403)
                else "Start FreeLLMAPI or verify the IP/port."
            )
            return DetectionResult(
                ok=False,
                provider_id="freellmapi",
                display_name="FreeLLMAPI",
                base_url=url,
                planner_spec="",
                decider_spec="local",
                stt_spec="on-device",
                latency_ms=ms,
                error=msg,
                fix_hint=hint,
            )

    if not url:
        return DetectionResult(
            ok=False,
            provider_id=spec.id,
            display_name=spec.display_name,
            base_url="",
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=0,
            error=f"{spec.display_name} requires a Base URL.",
            fix_hint="Enter the endpoint URL under Custom / Local Server URL.",
        )

    headers = {"accept": "application/json"}
    if spec.protocol == "anthropic":
        if api_key:
            headers["x-api-key"] = api_key
        headers["anthropic-version"] = "2023-06-01"
        models_url = f"{url}/models"
    elif spec.protocol == "gemini":
        if api_key:
            headers["x-goog-api-key"] = api_key
        models_url = f"{url}/models"
    else:
        if api_key:
            headers["authorization"] = f"Bearer {api_key}"
        models_url = f"{url}/models"

    host = httpx.URL(url).host or url
    try:
        with httpx.Client(
            timeout=httpx.Timeout(timeout),
            transport=transport,
            follow_redirects=False,
            trust_env=not _is_loopback(host),
        ) as client:
            resp = client.get(models_url, headers=headers)
    except (httpx.ConnectError, httpx.ConnectTimeout, httpx.ReadTimeout, httpx.NetworkError):
        ms = int((time.perf_counter() - t0) * 1000)
        return DetectionResult(
            ok=False,
            provider_id=spec.id,
            display_name=spec.display_name,
            base_url=url,
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=ms,
            error=f"{spec.display_name} is unreachable at {url}.",
            fix_hint="Check your internet connection or confirm the local server is running.",
        )
    except httpx.HTTPError as exc:
        ms = int((time.perf_counter() - t0) * 1000)
        return DetectionResult(
            ok=False,
            provider_id=spec.id,
            display_name=spec.display_name,
            base_url=url,
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=ms,
            error=f"Connection error contacting {spec.display_name}: {_scrub(str(exc), api_key)}",
            fix_hint="Verify the URL and network settings.",
        )

    ms = int((time.perf_counter() - t0) * 1000)
    if resp.status_code in (401, 403):
        return DetectionResult(
            ok=False,
            provider_id=spec.id,
            display_name=spec.display_name,
            base_url=url,
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=ms,
            error=f"Invalid {spec.display_name} API key (HTTP {resp.status_code}).",
            fix_hint="Copy a fresh API key from your provider dashboard and try again.",
        )
    if resp.status_code >= 400:
        return DetectionResult(
            ok=False,
            provider_id=spec.id,
            display_name=spec.display_name,
            base_url=url,
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=ms,
            error=f"{spec.display_name} returned HTTP {resp.status_code}.",
            fix_hint="Check the endpoint URL and provider status.",
        )

    models: list[str] = []
    try:
        body: Any = resp.json()
        raw_list = body.get("data") if isinstance(body, dict) else None
        if raw_list is None and isinstance(body, dict):
            raw_list = body.get("models")
        if isinstance(raw_list, list):
            for row in raw_list:
                if isinstance(row, dict):
                    mid = str(row.get("id") or row.get("name") or "").strip().removeprefix("models/")
                    if mid:
                        models.append(mid)
    except ValueError:
        pass

    planner, decider, stt = _pick_models(spec, models)
    return DetectionResult(
        ok=True,
        provider_id=spec.id,
        display_name=spec.display_name,
        base_url=url,
        planner_spec=planner,
        decider_spec=decider,
        stt_spec=stt,
        latency_ms=ms,
        available_models=models[:150],
        message=f"Verified {len(models)} models." if models else "Connected successfully.",
    )


def detect_and_test(
    api_key: str = "",
    base_url: str = "",
    *,
    timeout: float = 8.0,
    transport: Any = None,
) -> DetectionResult:
    """Auto-detect provider from key/URL, verify live connectivity, and pick best models."""
    key = api_key.strip()
    url = _normalize_url(base_url)

    hint = detect_provider_hint(key, url)
    if hint:
        spec = get_spec(hint) or PROVIDER_BY_ID["openai-compatible"]
        return _probe_single(spec, key, url, timeout=timeout, transport=transport)

    if not key and not url:
        return DetectionResult(
            ok=False,
            provider_id="",
            display_name="",
            base_url="",
            planner_spec="",
            decider_spec="local",
            stt_spec="on-device",
            latency_ms=0,
            error="Paste an API key or enter a local server URL.",
            fix_hint="Or tap FreeLLMAPI / Ollama / Demo to get started instantly.",
        )

    # Ambiguous sk-* key without URL: concurrently probe major OpenAI-compatible vendors.
    candidates = [PROVIDER_BY_ID[cid] for cid in _AMBIGUOUS_SK_CANDIDATES if cid in PROVIDER_BY_ID]
    first_error: DetectionResult | None = None
    with ThreadPoolExecutor(max_workers=len(candidates)) as pool:
        futures = {
            pool.submit(_probe_single, spec, key, "", timeout=timeout, transport=transport): spec
            for spec in candidates
        }
        for future in as_completed(futures):
            res = future.result()
            if res.ok:
                return res
            if first_error is None:
                first_error = res

    if first_error is not None:
        return first_error
    return DetectionResult(
        ok=False,
        provider_id="openai-compatible",
        display_name="Unknown Provider",
        base_url=url,
        planner_spec="",
        decider_spec="local",
        stt_spec="on-device",
        latency_ms=0,
        error="Could not identify the provider for this API key.",
        fix_hint="Enter the provider's Base URL manually under Custom / Local Server URL.",
    )
