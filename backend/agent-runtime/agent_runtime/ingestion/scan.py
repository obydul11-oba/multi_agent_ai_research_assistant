"""Malware scanning of uploads (Ch.22.1 "Validation", Ch.25.1). ``MALWARE_SCANNER=clamav`` streams the file to a
clamd daemon (INSTREAM); ``none`` records that the file was not scanned."""
import asyncio
import struct
from dataclasses import dataclass


@dataclass(frozen=True)
class ScanResult:
    clean: bool
    engine: str
    detail: str = ""


class ScanError(Exception):
    """The scanner could not be reached or answered something unexpected (transient)."""


class NoScanner:
    async def scan(self, data: bytes) -> ScanResult:
        return ScanResult(clean=True, engine="none", detail="not scanned")


class ClamdScanner:
    def __init__(self, host: str, port: int, timeout_s: float = 60.0, chunk: int = 64 * 1024):
        self.host, self.port, self.timeout_s, self.chunk = host, port, timeout_s, chunk

    async def scan(self, data: bytes) -> ScanResult:
        try:
            return await asyncio.wait_for(self._scan(data), self.timeout_s)
        except (OSError, TimeoutError) as e:
            raise ScanError(f"clamd at {self.host}:{self.port}: {type(e).__name__}") from e

    async def _scan(self, data: bytes) -> ScanResult:
        reader, writer = await asyncio.open_connection(self.host, self.port)
        try:
            writer.write(b"zINSTREAM\0")
            for i in range(0, len(data), self.chunk):
                part = data[i:i + self.chunk]
                writer.write(struct.pack("!I", len(part)) + part)
            writer.write(struct.pack("!I", 0))
            await writer.drain()
            reply = (await reader.read(4096)).rstrip(b"\0").decode(errors="replace").strip()
        finally:
            writer.close()
        if reply.endswith("OK"):
            return ScanResult(clean=True, engine="clamav")
        if reply.endswith("FOUND"):
            return ScanResult(clean=False, engine="clamav", detail=reply.split(":", 1)[-1].strip())
        raise ScanError(f"unexpected clamd reply: {reply[:200]}")


def create_scanner(settings):
    if settings.malware_scanner == "clamav":
        return ClamdScanner(settings.clamd_host, settings.clamd_port)
    return NoScanner()
