"""Unit tests for universal provider registry and smart API auto-detection."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from freefall.cli import _key_vendor
from freefall.config import DEFAULT_BASE_URLS, DEFAULT_KEY_ENVS
from freefall.providers import VENDORS, spec_problem
from freefall.providers.autodetect import detect_provider_hint
from freefall.providers.registry import PROVIDERS, get_spec


class TestUniversalProviders(unittest.TestCase):
    def test_all_major_worldwide_providers_registered(self):
        expected = {
            "openai", "anthropic", "gemini", "openrouter", "deepseek",
            "groq", "together", "fireworks", "mistral", "xai", "perplexity",
            "cohere", "cerebras", "sambanova", "deepinfra", "huggingface",
            "nvidia", "moonshot", "qwen", "zhipu", "siliconflow", "novita",
            "hyperbolic", "replicate", "azure", "vercel", "chatgpt",
            "freellmapi", "ollama", "lmstudio", "vllm", "llamacpp",
            "openai-compatible", "anthropic-compatible",
        }
        registered = {p.id for p in PROVIDERS}
        self.assertTrue(expected.issubset(registered), f"missing: {expected - registered}")
        for pid in expected:
            self.assertIn(pid, VENDORS)
            self.assertIsNone(spec_problem(f"{pid}:some-model"))

    def test_every_vendor_maps_to_known_key_env_or_none(self):
        for vendor in sorted(VENDORS):
            kv = _key_vendor(f"{vendor}:some-model")
            self.assertTrue(kv is None or kv in DEFAULT_KEY_ENVS, (vendor, kv))

    def test_default_base_urls_populated_for_cloud_and_local(self):
        for pid in ("freellmapi", "groq", "mistral", "xai", "together", "fireworks", "nvidia", "moonshot", "qwen", "zhipu", "anthropic-compatible"):
            self.assertIn(pid, DEFAULT_BASE_URLS)
            self.assertTrue(DEFAULT_BASE_URLS[pid].startswith(("http://", "https://")))

    def test_smart_auto_detect_key_prefixes(self):
        cases = {
            "sk-ant-api03-abcdef123456": "anthropic",
            "AIzaSyExampleKey12345678901234567890": "gemini",
            "sk-or-v1-1234567890abcdef": "openrouter",
            "gsk_1234567890abcdef": "groq",
            "xai-1234567890abcdef": "xai",
            "hf_1234567890abcdef": "huggingface",
            "nvapi-1234567890abcdef": "nvidia",
            "csk-1234567890abcdef": "cerebras",
            "fw_1234567890abcdef": "fireworks",
            "pplx-1234567890abcdef": "perplexity",
            "sk-proj-1234567890abcdef": "openai",
            "vck_1234567890abcdef": "vercel",
            "r8_1234567890abcdef": "replicate",
        }
        for key, expected in cases.items():
            self.assertEqual(detect_provider_hint(api_key=key), expected, key)

    def test_smart_auto_detect_urls_and_ports(self):
        self.assertEqual(detect_provider_hint(base_url="http://127.0.0.1:31415/v1"), "freellmapi")
        self.assertEqual(detect_provider_hint(base_url="http://192.168.1.40:31415/v1"), "freellmapi")
        self.assertEqual(detect_provider_hint(base_url="http://localhost:11434/v1"), "ollama")
        self.assertEqual(detect_provider_hint(base_url="http://localhost:1234/v1"), "lmstudio")
        self.assertEqual(detect_provider_hint(base_url="http://10.0.0.5:8000/v1"), "vllm")
        self.assertEqual(detect_provider_hint(base_url="https://my-gateway.example.com/v1"), "openai-compatible")

    def test_aliases_resolve_cleanly(self):
        self.assertEqual(get_spec("kimi").id, "moonshot")
        self.assertEqual(get_spec("glm").id, "zhipu")
        self.assertEqual(get_spec("hf").id, "huggingface")
        self.assertEqual(get_spec("free-llm-api").id, "freellmapi")
        self.assertEqual(get_spec("sglang").id, "vllm")


if __name__ == "__main__":
    unittest.main()
