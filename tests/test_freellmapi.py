"""Unit tests for first-class FreeLLMAPI integration (unittest + pytest compatible)."""

from __future__ import annotations

import json
import os
import sys
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from freefall.config import Config
from freefall.providers import get_provider, spec_problem
from freefall.providers.base import ProviderError
from freefall.providers.freellmapi import (
    DEFAULT_BASE_URL,
    MAX_PINNED_MODELS,
    ROUTER_ORDER,
    FreeLlmApiProvider,
    build_model_list,
    is_forbidden_model,
    probe_freellmapi,
    resolve_api_key,
    resolve_base_url,
)
from freefall.safety.egress import is_local


class _MockTransport:
    """Minimal httpx.BaseTransport double returning a canned status/body or raising."""

    def __init__(self, status: int = 200, body: dict | None = None, exc: Exception | None = None):
        self.status = status
        self.body = body
        self.exc = exc
        self.last_url = ""
        self.last_headers: dict[str, str] = {}

    def handle_request(self, request):
        import httpx

        self.last_url = str(request.url)
        self.last_headers = dict(request.headers)
        if self.exc is not None:
            raise self.exc
        return httpx.Response(self.status, json=self.body)


class TestFreeLlmApi(unittest.TestCase):
    def test_fusion_is_always_forbidden(self):
        for bad in ("fusion", "FUSION", "fusion:fast", "router/fusion"):
            self.assertTrue(is_forbidden_model(bad), bad)
        self.assertFalse(is_forbidden_model("auto:smart"))
        self.assertFalse(is_forbidden_model("gpt-4o-mini"))

    def test_model_list_prioritizes_routers_and_excludes_fusion_and_non_chat(self):
        raw = {
            "data": [
                {"id": "fusion"},
                {"id": "auto:ultra"},
                {"id": "auto:smart"},
                {"id": "auto:fast"},
                {"id": "claude-3-5-sonnet-20241022"},
                {"id": "text-embedding-3-large"},
                {"id": "whisper-large-v3"},
                {"id": "tts-1-hd"},
                {"id": "dall-e-3"},
                {"id": "flux-schnell"},
                {"id": "gpt-4o"},
                {"id": "gemini-2.5-flash"},
                {"id": "llama-3.3-70b", "capabilities": {"chat": True, "tools": True, "vision": False}},
                {"id": "custom-embedder", "type": "embedding"},
            ]
        }
        res = build_model_list(raw)
        self.assertEqual(res.routers[: len(ROUTER_ORDER)], list(ROUTER_ORDER))
        self.assertIn("auto:ultra", res.routers)
        self.assertNotIn("fusion", res.all_models)
        self.assertNotIn("claude-3-5-sonnet-20241022", res.pinned)
        self.assertNotIn("text-embedding-3-large", res.pinned)
        self.assertNotIn("whisper-large-v3", res.pinned)
        self.assertNotIn("tts-1-hd", res.pinned)
        self.assertNotIn("dall-e-3", res.pinned)
        self.assertNotIn("flux-schnell", res.pinned)
        self.assertNotIn("custom-embedder", res.pinned)
        self.assertEqual(res.pinned, ["gemini-2.5-flash", "gpt-4o", "llama-3.3-70b"])
        self.assertEqual(res.default_planner, "freellmapi:auto:smart")
        self.assertEqual(res.default_decider, "freellmapi:auto:fast")

    def test_model_list_caps_pinned_at_150(self):
        raw = {"data": [{"id": f"model-{i:03d}"} for i in range(220)]}
        res = build_model_list(raw)
        self.assertEqual(len(res.pinned), MAX_PINNED_MODELS)

    def test_provider_refuses_fusion(self):
        with self.assertRaises(ProviderError) as ctx:
            FreeLlmApiProvider("fusion", "api", DEFAULT_BASE_URL)
        self.assertIn("fusion", str(ctx.exception).lower())

    def test_short_key_accepted_and_env_vars_supported(self):
        with mock.patch.dict(os.environ, {"FREELLMAPI_KEY": "api", "FREELLMAPI_BASE_URL": "http://127.0.0.1:31415/v1/"}, clear=False):
            os.environ.pop("FREELLMAPI_API_KEY", None)
            self.assertEqual(resolve_base_url(""), "http://127.0.0.1:31415/v1")
            self.assertEqual(resolve_api_key(), "api")

    def test_registry_instantiates_freellmapi_and_marks_loopback_local(self):
        self.assertIsNone(spec_problem("freellmapi:auto:smart"))
        cfg = Config()
        provider = get_provider("freellmapi:auto:smart", cfg)
        self.assertIsInstance(provider, FreeLlmApiProvider)
        self.assertEqual(provider.name, "freellmapi:auto:smart")
        self.assertTrue(is_local("provider", "freellmapi:auto:smart", cfg))

    def test_probe_errors_are_clear_and_never_echo_key(self):
        try:
            import httpx
        except ImportError:
            self.skipTest("httpx not installed")

        # 1) Connection refused
        t_refused = _MockTransport(exc=httpx.ConnectError("refused"))
        with self.assertRaises(ProviderError) as ctx1:
            probe_freellmapi("http://127.0.0.1:31415/v1", "secret-token-123456", transport=t_refused)
        self.assertIn("not running or unreachable", str(ctx1.exception))
        self.assertNotIn("secret-token-123456", str(ctx1.exception))

        # 2) 401 invalid key
        t_401 = _MockTransport(status=401, body={"error": "bad key secret-token-123456"})
        with self.assertRaises(ProviderError) as ctx2:
            probe_freellmapi("http://127.0.0.1:31415/v1", "secret-token-123456", transport=t_401)
        self.assertIn("Invalid FreeLLMAPI API key", str(ctx2.exception))
        self.assertNotIn("secret-token-123456", str(ctx2.exception))

        # 3) Success hits /models?available=true with Bearer header
        t_ok = _MockTransport(status=200, body={"data": [{"id": "auto:smart"}, {"id": "auto:fast"}, {"id": "fusion"}, {"id": "gpt-4o"}]})
        curated = probe_freellmapi("http://127.0.0.1:31415/v1", "api", transport=t_ok)
        self.assertEqual(t_ok.last_url, "http://127.0.0.1:31415/v1/models?available=true")
        self.assertEqual(t_ok.last_headers.get("authorization"), "Bearer api")
        self.assertNotIn("fusion", curated.all_models)
        self.assertIn("gpt-4o", curated.pinned)


if __name__ == "__main__":
    unittest.main()
