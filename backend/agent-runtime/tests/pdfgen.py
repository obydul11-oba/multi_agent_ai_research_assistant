"""Builds small, valid text PDFs for tests without extra libraries: Helvetica text lines at given sizes, one content
stream per page, an optional document information dictionary and blank (image-only-like) pages."""
import io
import textwrap


def _esc(text: str) -> str:
    return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")


def build_pdf(pages: list[list[tuple[float, str]]], info: dict[str, str] | None = None) -> bytes:
    """``pages``: per page, lines of (font size, text) from the top; an empty list makes a page without text."""
    objects: list[bytes] = []

    def add(body: bytes) -> int:
        objects.append(body)
        return len(objects)

    catalog = add(b"")            # filled in below
    pages_id = add(b"")
    font = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
    page_ids = []
    for lines in pages:
        ops, y = [], 760.0
        for size, text in lines:
            y -= size * 1.5
            ops.append(f"BT /F1 {size:g} Tf 56 {y:.1f} Td ({_esc(text)}) Tj ET")
        stream = "\n".join(ops).encode("latin-1")
        content = add(b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream")
        page_ids.append(add(f"<< /Type /Page /Parent {pages_id} 0 R /MediaBox [0 0 612 792] "
                            f"/Resources << /Font << /F1 {font} 0 R >> >> /Contents {content} 0 R >>".encode()))
    objects[catalog - 1] = f"<< /Type /Catalog /Pages {pages_id} 0 R >>".encode()
    kids = " ".join(f"{p} 0 R" for p in page_ids)
    objects[pages_id - 1] = f"<< /Type /Pages /Kids [{kids}] /Count {len(page_ids)} >>".encode()
    info_id = None
    if info:
        entries = " ".join(f"/{k} ({_esc(v)})" for k, v in info.items())
        info_id = add(f"<< {entries} >>".encode("latin-1"))

    out = io.BytesIO()
    out.write(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for i, body in enumerate(objects, start=1):
        offsets.append(out.tell())
        out.write(f"{i} 0 obj\n".encode() + body + b"\nendobj\n")
    xref = out.tell()
    out.write(f"xref\n0 {len(objects) + 1}\n0000000000 65535 f \n".encode())
    for off in offsets:
        out.write(f"{off:010d} 00000 n \n".encode())
    trailer = f"<< /Size {len(objects) + 1} /Root {catalog} 0 R" + (f" /Info {info_id} 0 R" if info_id else "") + " >>"
    out.write(f"trailer\n{trailer}\nstartxref\n{xref}\n%%EOF\n".encode())
    return out.getvalue()


LOREM = ("Rice blast caused by Magnaporthe oryzae reduces yield in irrigated fields across South Asia. "
         "Field trials in 2021 compared resistant cultivars with a fungicide schedule over two seasons. "
         "Disease severity was scored weekly and grain yield was measured at harvest in each plot.")


CLOSING = ["Weather records were kept at the station.", "Plots were randomised within each block.",
           "Seed came from the national gene bank.", "Spraying followed label rates exactly."]


def sample_paper(body_pages: int = 3, scanned_pages: int = 0) -> bytes:
    """A short paper: title, abstract, sections with several paragraphs, references, running footers."""
    pages = []
    first = [(18, "Rice Blast Resistance in Irrigated Fields"),
             (10, "doi: 10.1234/rice.2021.0042   Published 2022"),
             (13, "Abstract"),
             (10, "We compare resistant cultivars and fungicide schedules for rice blast control."),
             (10, "Resistant cultivars reduced severity by 40 percent without yield loss."),
             (13, "1 Introduction")]
    first += [(10, ln) for ln in textwrap.wrap(LOREM, 95)]
    first.append((8, "Journal of Plant Protection 12 (2022)"))
    pages.append(first)
    for n in range(body_pages):
        lines = [(13, f"{n + 2} Methods part {n + 1}")]
        for k in range(6):
            text = f"In plot group {n * 6 + k + 1} of the trial, observers followed the protocol. " + LOREM
            lines += [(10, ln) for ln in textwrap.wrap(text, 95)]
        lines.append((10, CLOSING[n % len(CLOSING)]))
        lines.append((8, "Journal of Plant Protection 12 (2022)"))
        pages.append(lines)
    pages.append([(13, "References"),
                  (10, "Smith J, Lee K. Blast resistance genes in rice. Plant Path. 2019;5:1-10."),
                  (10, "Rahman A. Fungicide timing for leaf blast. Crop Prot. 2020;7:22-31."),
                  (8, "Journal of Plant Protection 12 (2022)")])
    pages += [[] for _ in range(scanned_pages)]
    return build_pdf(pages, {"Title": "Rice Blast Resistance in Irrigated Fields", "Author": "A. Karim; B. Das"})
