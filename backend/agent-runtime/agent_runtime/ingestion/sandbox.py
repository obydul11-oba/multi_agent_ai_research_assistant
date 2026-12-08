"""Runs PDF inspection and parsing in a separate process with time and memory limits (Ch.22.1 "run in a sandboxed
process with memory and time limits"; Ch.25.1 "parse in sandbox without network").

The child gets a minimal environment: no credentials, a private temporary directory, Hugging Face offline mode and an
unreachable HTTP proxy, so a parser cannot fetch anything through the usual libraries. Network isolation proper
(D101): where the host allows unprivileged user namespaces the child also runs in its own empty network namespace
(``unshare --user --net``; ``PARSE_NETWORK_ISOLATION``), and in production the ingestion worker runs on an
internal-only network with no route to the internet (infra/compose.prod.yaml). The child prints one JSON document
on stdout.

    python -m agent_runtime.ingestion.sandbox inspect|parse PARSER PDF_PATH
"""
import asyncio
import json
import os
import resource
import subprocess
import sys
import tempfile

from agent_runtime.schemas.ingestion import ParsedDocument, PdfInspection

_KEEP = ("PATH", "HOME", "LANG", "LC_ALL", "HF_HOME", "XDG_CACHE_HOME", "PYTHONPATH", "VIRTUAL_ENV",
         "OMP_NUM_THREADS", "DOCLING_ARTIFACTS_PATH")


class SandboxError(Exception):
    """The child failed, timed out or ran out of memory."""


UNSHARE = ["unshare", "--user", "--net", "--map-root-user"]
_isolation: dict = {"mode": "auto", "available": None}


def configure(mode: str) -> None:
    """``auto`` (namespace when the host allows it), ``namespace`` (required) or ``none``."""
    if mode not in ("auto", "namespace", "none"):
        raise ValueError(f"unknown network isolation mode: {mode}")
    _isolation.update(mode=mode, available=None)


def namespace_available() -> bool:
    """Probes once whether ``unshare --user --net`` works here (often refused inside containers)."""
    if _isolation["available"] is None:
        try:
            _isolation["available"] = subprocess.run([*UNSHARE, "true"], capture_output=True,
                                                     timeout=5).returncode == 0
        except (OSError, subprocess.SubprocessError):
            _isolation["available"] = False
    return _isolation["available"]


def isolation_prefix() -> list[str]:
    """The command prefix that puts the child in an empty network namespace, or [] (mode ``none`` or unavailable
    under ``auto``). Mode ``namespace`` refuses to parse without it."""
    mode = _isolation["mode"]
    if mode == "none":
        return []
    if namespace_available():
        return list(UNSHARE)
    if mode == "namespace":
        raise SandboxError("network isolation was required but this host does not allow unprivileged network "
                           "namespaces")
    return []


def isolation_in_effect() -> str:
    return "namespace" if _isolation["mode"] != "none" and namespace_available() else "environment only"


def available_parser(requested: str) -> str:
    """``auto`` resolves to Docling when it is installed, else pypdf."""
    if requested != "auto":
        return requested
    try:
        import docling  # noqa: F401
        return "docling"
    except ImportError:
        return "pypdf"


def child_env(tmp: str) -> dict[str, str]:
    env = {k: os.environ[k] for k in _KEEP if k in os.environ}
    env.update({"TMPDIR": tmp, "HF_HUB_OFFLINE": "1", "TRANSFORMERS_OFFLINE": "1",
                "HTTP_PROXY": "http://127.0.0.1:9", "HTTPS_PROXY": "http://127.0.0.1:9",
                "http_proxy": "http://127.0.0.1:9", "https_proxy": "http://127.0.0.1:9", "NO_PROXY": "",
                "PYTHONUNBUFFERED": "1"})
    return env


async def run(command: str, parser: str, path: str, timeout_s: float, memory_mb: int = 0) -> dict:
    def limits():
        os.setsid()
        resource.setrlimit(resource.RLIMIT_CPU, (int(timeout_s) + 5, int(timeout_s) + 10))
        if memory_mb > 0:
            limit = memory_mb * 1024 * 1024
            resource.setrlimit(resource.RLIMIT_AS, (limit, limit))

    with tempfile.TemporaryDirectory(prefix="rw-parse-") as tmp:
        proc = await asyncio.create_subprocess_exec(
            *isolation_prefix(), sys.executable, "-m", "agent_runtime.ingestion.sandbox", command, parser, path,
            stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE, env=child_env(tmp), cwd=tmp,
            preexec_fn=limits)
        try:
            out, err = await asyncio.wait_for(proc.communicate(), timeout=timeout_s)
        except TimeoutError:
            try:
                os.killpg(proc.pid, 9)
            except ProcessLookupError:
                pass
            await proc.wait()
            raise SandboxError(f"{command} timed out after {timeout_s:.0f} s") from None
    if proc.returncode != 0:
        tail = err.decode(errors="replace").strip().splitlines()[-1:] or ["no output"]
        raise SandboxError(f"{command} with {parser} failed (exit {proc.returncode}): {tail[0][:300]}")
    try:
        return json.loads(out)
    except ValueError as e:
        raise SandboxError(f"{command} with {parser} printed no JSON") from e


async def inspect(path: str, timeout_s: float = 60.0, memory_mb: int = 0) -> PdfInspection:
    return PdfInspection.model_validate(await run("inspect", "pypdf", path, timeout_s, memory_mb))


async def parse(parser: str, path: str, timeout_s: float, memory_mb: int = 0) -> ParsedDocument:
    return ParsedDocument.model_validate(await run("parse", parser, path, timeout_s, memory_mb))


def _main(argv: list[str]) -> int:
    command, parser, path = argv
    if command == "inspect":
        from agent_runtime.ingestion.parsers import pypdf_parser
        result = pypdf_parser.inspect(path)
    elif parser == "docling":
        from agent_runtime.ingestion.parsers import docling_parser
        result = docling_parser.parse(path)
    else:
        from agent_runtime.ingestion.parsers import pypdf_parser
        result = pypdf_parser.parse(path)
    sys.stdout.write(result.model_dump_json())
    return 0


if __name__ == "__main__":
    sys.exit(_main(sys.argv[1:]))
