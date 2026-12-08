"""PDF inspection and parsing, the parse sandbox, and the malware scanner (blueprint Ch.22.1, Ch.22.2, Ch.25.1)."""
import asyncio
import io
import os
import struct
import sys
from pathlib import Path

import pytest
from pypdf import PdfReader, PdfWriter

from agent_runtime.ingestion import sandbox
from agent_runtime.ingestion.parsers import pypdf_parser
from agent_runtime.ingestion.pipeline import process
from agent_runtime.ingestion.scan import ClamdScanner, NoScanner, ScanError
from agent_runtime.schemas.ingestion import BlockKind

sys.path.insert(0, str(Path(__file__).parent))
from pdfgen import build_pdf, sample_paper  # noqa: E402

MODELS = Path(__file__).resolve().parents[1] / "models" / "docling"


def write(tmp_path, data: bytes, name="doc.pdf") -> str:
    path = tmp_path / name
    path.write_bytes(data)
    return str(path)


def encrypted(user_password: str) -> bytes:
    writer = PdfWriter(clone_from=PdfReader(io.BytesIO(sample_paper(1))))
    writer.encrypt(user_password=user_password, owner_password="owner-secret", algorithm="AES-256")
    out = io.BytesIO()
    writer.write(out)
    return out.getvalue()


# ---- pypdf ------------------------------------------------------------------------------------------------------

def test_pypdf_reads_headings_footers_info_and_pages_without_text(tmp_path):
    parsed = pypdf_parser.parse(write(tmp_path, sample_paper(body_pages=3, scanned_pages=1)))
    assert parsed.page_count == 6 and parsed.parser == "pypdf"
    assert parsed.info == {"Title": "Rice Blast Resistance in Irrigated Fields", "Author": "A. Karim; B. Das"}
    headings = [b.text for b in parsed.blocks if b.kind is BlockKind.HEADING]
    assert headings == ["Abstract", "1 Introduction", "2 Methods part 1", "3 Methods part 2", "4 Methods part 3",
                        "References"]
    footers = [b for b in parsed.blocks if b.kind is BlockKind.HEADER_FOOTER]
    assert len(footers) == 5 and all(b.text.startswith("Journal of Plant Protection") for b in footers)
    assert parsed.pages[-1].chars == 0

    done = process(parsed)
    assert done.outcome == "PARTIAL" and done.quality["pagesWithoutText"] == [6]
    assert [c.chunk_type for c in done.chunks].count("REFERENCE") == 1
    assert done.metadata["doi"] == "10.1234/rice.2021.0042" and done.metadata["authors"] == ["A. Karim", "B. Das"]
    assert not any("Journal of Plant Protection" in c.content for c in done.chunks)


def test_inspection_tells_user_passwords_from_owner_only_restrictions(tmp_path):
    assert pypdf_parser.inspect(write(tmp_path, sample_paper(2))).model_dump() == {"page_count": 4,
                                                                                   "encrypted": False}
    assert pypdf_parser.inspect(write(tmp_path, encrypted("open-me"), "locked.pdf")).encrypted is True
    owner_only = write(tmp_path, encrypted(""), "owner.pdf")
    assert pypdf_parser.inspect(owner_only).encrypted is False
    assert any("Methods" in b.text for b in pypdf_parser.parse(owner_only).blocks)


# ---- sandbox ----------------------------------------------------------------------------------------------------

def test_sandbox_parses_in_a_child_process_with_a_minimal_environment(tmp_path, monkeypatch):
    monkeypatch.setenv("AWS_SECRET_ACCESS_KEY", "must-not-leak")
    env = sandbox.child_env(str(tmp_path))
    assert "AWS_SECRET_ACCESS_KEY" not in env and env["HF_HUB_OFFLINE"] == "1"
    assert env["HTTPS_PROXY"].startswith("http://127.0.0.1:")
    path = write(tmp_path, sample_paper(1))
    facts = asyncio.run(sandbox.inspect(path))
    parsed = asyncio.run(sandbox.parse("pypdf", path, 60))
    assert facts.page_count == 3 and parsed.page_count == 3 and parsed.blocks


def test_sandbox_reports_a_broken_file_and_a_timeout(tmp_path):
    with pytest.raises(sandbox.SandboxError, match="failed"):
        asyncio.run(sandbox.parse("pypdf", write(tmp_path, b"%PDF-1.7\nnot really"), 60))
    with pytest.raises(sandbox.SandboxError, match="timed out"):
        asyncio.run(sandbox.parse("pypdf", write(tmp_path, sample_paper(1)), 0.01))


def test_auto_parser_prefers_docling_when_installed():
    assert sandbox.available_parser("pypdf") == "pypdf"
    try:
        import docling  # noqa: F401
        expected = "docling"
    except ImportError:
        expected = "pypdf"
    assert sandbox.available_parser("auto") == expected


@pytest.mark.skipif(not MODELS.is_dir(), reason="Docling models not fetched (scripts/fetch-models.sh)")
def test_docling_in_the_offline_sandbox(tmp_path, monkeypatch):
    pytest.importorskip("docling")
    monkeypatch.setenv("DOCLING_ARTIFACTS_PATH", str(MODELS))
    parsed = asyncio.run(sandbox.parse("docling", write(tmp_path, sample_paper(2)), 600))
    assert parsed.parser == "docling" and parsed.page_count == 4
    kinds = {b.kind for b in parsed.blocks}
    assert BlockKind.TITLE in kinds and BlockKind.HEADING in kinds
    done = process(parsed)
    assert done.outcome == "READY" and done.metadata["title"] == "Rice Blast Resistance in Irrigated Fields"
    assert {c.section_path for c in done.chunks} >= {"2 Methods part 1", "References"}


# ---- malware scanning -------------------------------------------------------------------------------------------

async def _fake_clamd(reply_for):
    received = bytearray()

    async def handle(reader, writer):
        assert await reader.readexactly(10) == b"zINSTREAM\0"
        while True:
            size = struct.unpack("!I", await reader.readexactly(4))[0]
            if size == 0:
                break
            received.extend(await reader.readexactly(size))
        writer.write(reply_for(bytes(received)))
        await writer.drain()
        writer.close()

    server = await asyncio.start_server(handle, "127.0.0.1", 0)
    return server, server.sockets[0].getsockname()[1], received


def test_clamd_scanner_streams_the_file_and_reads_the_verdict():
    async def flow():
        server, port, received = await _fake_clamd(
            lambda data: b"stream: Eicar-Signature FOUND\0" if b"EICAR" in data else b"stream: OK\0")
        async with server:
            scanner = ClamdScanner("127.0.0.1", port, chunk=7)
            clean = await scanner.scan(b"%PDF-1.7 harmless bytes")
            received.clear()
            bad = await scanner.scan(b"%PDF-1.7 EICAR test")
        return clean, bad

    clean, bad = asyncio.run(flow())
    assert clean.clean and clean.engine == "clamav"
    assert not bad.clean and bad.detail == "Eicar-Signature FOUND"


def test_unreachable_scanner_is_a_transient_error_and_none_marks_files_unscanned():
    with pytest.raises(ScanError):
        asyncio.run(ClamdScanner("127.0.0.1", 9, timeout_s=2).scan(b"x"))
    assert asyncio.run(NoScanner().scan(b"x")).detail == "not scanned"


def test_generated_pdfs_are_valid(tmp_path):
    data = build_pdf([[(12, "Only line")], []])
    assert data.startswith(b"%PDF-") and len(PdfReader(io.BytesIO(data)).pages) == 2
    assert os.path.getsize(write(tmp_path, data)) == len(data)
