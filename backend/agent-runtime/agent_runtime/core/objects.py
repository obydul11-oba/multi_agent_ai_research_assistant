"""File transfer through presigned URLs handed out by the Core (Ch.15.3, Ch.19.4). Data layer: the worker never holds
storage credentials; a URL is limited to one object, one method and a short lifetime."""
import httpx


class TransferError(Exception):
    """Network error or unexpected status (transient)."""


class ObjectTransfer:
    def __init__(self, http: httpx.AsyncClient | None = None, timeout_s: float = 120.0):
        self._http = http or httpx.AsyncClient(timeout=timeout_s)

    async def aclose(self) -> None:
        await self._http.aclose()

    async def download(self, url: str, max_bytes: int) -> bytes:
        """The object's bytes; refuses more than ``max_bytes``."""
        try:
            async with self._http.stream("GET", url) as r:
                if r.status_code != 200:
                    raise TransferError(f"GET returned {r.status_code}")
                data = bytearray()
                async for part in r.aiter_bytes():
                    data += part
                    if len(data) > max_bytes:
                        raise TransferError(f"object larger than {max_bytes} bytes")
                return bytes(data)
        except httpx.HTTPError as e:
            raise TransferError(f"GET failed: {type(e).__name__}") from e

    async def upload(self, url: str, data: bytes, content_type: str) -> None:
        try:
            r = await self._http.put(url, content=data, headers={"Content-Type": content_type})
        except httpx.HTTPError as e:
            raise TransferError(f"PUT failed: {type(e).__name__}") from e
        if r.status_code not in (200, 201, 204):
            raise TransferError(f"PUT returned {r.status_code}")
