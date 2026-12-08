"""Layout-aware parser on Docling (Ch.22.2 primary: layout, tables, reading order; MIT licence).

Needs the ``docling`` extra and its layout and table models, fetched once with ``scripts/fetch-models.sh`` (the
sandbox runs offline). OCR is off: scanned pages are reported, not read (Ch.22.1 MVP). Tables become Markdown with
their caption; page headers and footers are labelled by the layout model as furniture, which ``iterate_items`` skips.
"""
import os
from importlib.metadata import version

from agent_runtime.schemas.ingestion import Block, BlockKind, PageInfo, ParsedDocument

_TEXT_LABELS = {"text", "paragraph", "list_item", "formula", "code", "reference", "document_index"}


def _converter():
    from docling.datamodel.base_models import InputFormat
    from docling.datamodel.pipeline_options import PdfPipelineOptions
    from docling.document_converter import DocumentConverter, PdfFormatOption

    options = PdfPipelineOptions(do_ocr=False, do_table_structure=True, generate_page_images=False,
                                 generate_picture_images=False, enable_remote_services=False)
    artifacts = os.environ.get("DOCLING_ARTIFACTS_PATH")
    if artifacts:
        options.artifacts_path = artifacts
    return DocumentConverter(format_options={InputFormat.PDF: PdfFormatOption(pipeline_options=options)})


def _level(text: str, reported: int | None) -> int:
    """Docling reports most section headers at level 1; the numbering ("2.1 Data") is the better guide."""
    from agent_runtime.ingestion.parsers.pypdf_parser import NUMBERED
    m = NUMBERED.match(text.strip())
    if m:
        return m.group("num").count(".") + 1
    return max(1, reported or 1)


def parse(path: str) -> ParsedDocument:
    from docling_core.types.doc import PictureItem, SectionHeaderItem, TableItem, TextItem

    from agent_runtime.ingestion.parsers.pypdf_parser import document_info

    info = document_info(path)
    pdf_title = info.get("Title", "").strip().lower()
    doc = _converter().convert(path).document
    page_count = doc.num_pages()
    chars = {n: 0 for n in range(1, page_count + 1)}
    images = {n: 0 for n in range(1, page_count + 1)}
    table_captions: set[str] = set()
    for item, _ in doc.iterate_items():
        if isinstance(item, TableItem):
            table_captions.update(ref.cref for ref in item.captions)

    blocks: list[Block] = []
    for item, _ in doc.iterate_items():
        page = item.prov[0].page_no if getattr(item, "prov", None) else 1
        label = str(getattr(item.label, "value", item.label))
        if isinstance(item, PictureItem):
            images[page] = images.get(page, 0) + 1
            continue
        if isinstance(item, TableItem):
            markdown = item.export_to_markdown(doc=doc).strip()
            caption = item.caption_text(doc) or None
            if markdown:
                chars[page] = chars.get(page, 0) + len(markdown)
                blocks.append(Block(kind=BlockKind.TABLE, text=markdown, page=page, caption=caption))
            continue
        if not isinstance(item, TextItem) or not item.text.strip():
            continue
        chars[page] = chars.get(page, 0) + len(item.text)
        if label == "title" or (page == 1 and pdf_title and item.text.strip().lower() == pdf_title):
            blocks.append(Block(kind=BlockKind.TITLE, text=item.text, page=page, level=0))
        elif isinstance(item, SectionHeaderItem) or label == "section_header":
            blocks.append(Block(kind=BlockKind.HEADING, text=item.text, page=page,
                                level=_level(item.text, getattr(item, "level", 1))))
        elif label == "title":
            blocks.append(Block(kind=BlockKind.TITLE, text=item.text, page=page, level=0))
        elif label == "caption":
            if item.self_ref not in table_captions:   # table captions travel with their table
                blocks.append(Block(kind=BlockKind.CAPTION, text=item.text, page=page))
        elif label in ("page_header", "page_footer"):
            blocks.append(Block(kind=BlockKind.HEADER_FOOTER, text=item.text, page=page))
        elif label == "footnote":
            blocks.append(Block(kind=BlockKind.FOOTNOTE, text=item.text, page=page))
        elif label in _TEXT_LABELS:
            blocks.append(Block(kind=BlockKind.TEXT, text=item.text, page=page))

    pages = [PageInfo(number=n, chars=chars.get(n, 0), images=images.get(n, 0)) for n in range(1, page_count + 1)]
    return ParsedDocument(parser="docling", parser_version=version("docling"), page_count=page_count, pages=pages,
                          blocks=blocks, info=info)
