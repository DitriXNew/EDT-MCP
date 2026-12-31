"""The one way a text of the server is written down."""

import functools
import hashlib


@functools.lru_cache(maxsize=1 << 14)
def digest(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8", "replace")).hexdigest()[:12]
