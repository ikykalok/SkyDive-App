"""Universal custom Anthropic-compatible Messages API adapter.

Supports any gateway speaking ``POST <BASE>/messages`` with ``x-api-key`` and
``anthropic-version: 2023-06-01``.
"""

from __future__ import annotations

from typing import Any

from .anthropic import AnthropicProvider


def create(model: str, config: Any) -> AnthropicProvider:
    key = config.api_key("anthropic-compatible") or config.api_key("anthropic")
    base_url = config.base_url("anthropic-compatible") or "https://api.anthropic.com/v1"
    provider = AnthropicProvider(model, key, base_url)
    provider.vendor = "anthropic-compatible"
    provider.name = f"anthropic-compatible:{model}"
    return provider
