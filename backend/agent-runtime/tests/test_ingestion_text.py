"""Cleaning, chunking, metadata and the pure pipeline (blueprint Ch.22.1, Ch.22.3)."""
from agent_runtime.ingestion import chunker
from agent_runtime.ingestion.chunker import OVERLAP, TARGET_MAX, TARGET_MIN, chunk, embedding_text, sentences, tokens
from agent_runtime.ingestion.clean import clean, clean_text
from agent_runtime.ingestion.metadata import extract
from agent_runtime.ingestion.pipeline import process
from agent_runtime.schemas.ingestion import Block, BlockKind, PageInfo, ParsedDocument

K = BlockKind


def doc(blocks, pages=1, info=None, chars=1000, parser="test") -> ParsedDocument:
    return ParsedDocument(parser=parser, parser_version="1", page_count=pages,
                          pages=[PageInfo(number=n, chars=chars) for n in range(1, pages + 1)],
                          blocks=blocks, info=info or {})


def para(n_sentences: int, start: int = 0) -> str:
    return " ".join(f"Sentence number {i} reports that blast severity fell in plot {i} after spraying."
                    for i in range(start, start + n_sentences))


# ---- cleaning ---------------------------------------------------------------------------------------------------

def test_cleaning_fixes_ligatures_hyphenation_and_spacing_but_never_numbers():
    assert clean_text("The ﬁeld ef-\nfect was 3-\n4 and 12.5 %\n") == "The field effect was 3- 4 and 12.5 %"
    assert clean_text("soft­hyphen and zero​width") == "softhyphen and zerowidth"
    assert clean_text("Café") == "Café"


def test_cleaning_drops_running_headers_and_keeps_table_rows():
    blocks, report = clean(doc([Block(kind=K.HEADER_FOOTER, text="Journal 12", page=1),
                                Block(kind=K.TABLE, text="| a | b |\n|---|---|\n| 1 | 2 |", page=1, caption="Table 1"),
                                Block(kind=K.TEXT, text="  \n ", page=1)]))
    assert [b.kind for b in blocks] == [K.TABLE]
    assert blocks[0].text.count("\n") == 2
    assert (report.header_footer_removed, report.empty_dropped) == (1, 1)


# ---- chunking ---------------------------------------------------------------------------------------------------

def test_sentences_do_not_break_on_common_abbreviations():
    assert sentences("Smith et al. 2020 found this. See Fig. 3 for details. Done.") == [
        "Smith et al. 2020 found this.", "See Fig. 3 for details.", "Done."]


def test_body_text_is_split_into_400_to_600_token_chunks_with_overlap_inside_a_section():
    blocks = [Block(kind=K.HEADING, text="2 Methods", page=1, level=1)]
    blocks += [Block(kind=K.TEXT, text=para(8, i * 8), page=1 + i // 4) for i in range(12)]
    chunks = chunk(blocks)
    assert len(chunks) >= 3
    assert all(c.chunk_type == "TEXT" and c.section_path == "2 Methods" for c in chunks)
    assert all(tokens(c.content) <= TARGET_MAX for c in chunks)
    assert all(tokens(c.content) >= TARGET_MIN for c in chunks[:-1])
    first, second = sentences(chunks[0].content), sentences(chunks[1].content)
    shared = [x for x in second if x in first]
    assert shared and shared == first[-len(shared):] and second[:len(shared)] == shared
    assert 0 < tokens(" ".join(shared)) <= OVERLAP
    assert [c.ordinal for c in chunks] == list(range(len(chunks)))
    assert chunks[-1].page_end == 3 and chunks[0].locator["pages"][0] == 1


def test_no_overlap_across_sections_and_section_paths_nest():
    blocks = [Block(kind=K.HEADING, text="2 Methods", page=1, level=1), Block(kind=K.TEXT, text=para(3), page=1),
              Block(kind=K.HEADING, text="2.1 Sites", page=1, level=2), Block(kind=K.TEXT, text=para(2, 10), page=1),
              Block(kind=K.HEADING, text="3 Results", page=2, level=1), Block(kind=K.TEXT, text=para(2, 20), page=2)]
    chunks = chunk(blocks)
    assert [c.section_path for c in chunks] == ["2 Methods", "2 Methods > 2.1 Sites", "3 Results"]
    assert "Sentence number 2 " not in chunks[1].content


def test_abstract_is_one_chunk_references_are_reference_chunks_and_captions_stand_alone():
    blocks = [Block(kind=K.TITLE, text="A paper", page=1, level=0),
              Block(kind=K.HEADING, text="Abstract", page=1, level=1),
              Block(kind=K.TEXT, text=para(3), page=1), Block(kind=K.TEXT, text=para(2, 3), page=1),
              Block(kind=K.HEADING, text="1 Introduction", page=1, level=1),
              Block(kind=K.TEXT, text=para(2, 9), page=1),
              Block(kind=K.CAPTION, text="Figure 1: Disease map.", page=2),
              Block(kind=K.HEADING, text="References", page=3, level=1),
              Block(kind=K.TEXT, text="Smith J. Rice. 2019.", page=3), Block(kind=K.TEXT, text="Lee K. Blast.", page=3)]
    types = [(c.chunk_type, c.section_path) for c in chunk(blocks)]
    # a caption is emitted at once, while the body text around it is still collecting into its chunk
    assert types == [("ABSTRACT", "Abstract"), ("CAPTION", "1 Introduction"), ("TEXT", "1 Introduction"),
                     ("REFERENCE", "References"), ("REFERENCE", "References")]


def test_table_is_one_chunk_with_caption_and_header_repeated_when_split():
    rows = "\n".join(f"| site {i} | {i}.5 | resistant cultivar number {i} with notes |" for i in range(200))
    table = Block(kind=K.TABLE, text="| Site | Severity | Notes |\n|---|---|---|\n" + rows, page=4,
                  caption="Table 2: Severity by site.")
    small = Block(kind=K.TABLE, text="| a | b |\n|---|---|\n| 1 | 2 |", page=4, caption="Table 1: Small.")
    chunks = chunk([small, table])
    assert chunks[0].content == "Table 1: Small.\n\n| a | b |\n|---|---|\n| 1 | 2 |"
    parts = chunks[1:]
    assert len(parts) > 1 and all(c.chunk_type == "TABLE" for c in parts)
    assert all(c.content.startswith("Table 2: Severity by site.\n\n| Site | Severity | Notes |\n|---|---|---|")
               for c in parts)
    assert all(tokens(c.content) <= TARGET_MAX + 50 for c in parts)
    assert sum(c.content.count("| site ") for c in parts) == 200


def test_a_huge_sentence_is_hard_split_and_chunking_is_deterministic():
    blocks = [Block(kind=K.TEXT, text=" ".join(["word"] * 2000), page=1)]
    a, b = chunk(blocks), chunk(blocks)
    assert [c.content for c in a] == [c.content for c in b]
    assert all(c.token_count <= TARGET_MAX for c in a) and len(a) >= 4


def test_embedding_text_is_prefixed_with_title_and_section():
    c = chunker.Chunk(0, "TEXT", "2 Methods", 1, 1, "Body.", 2)
    assert embedding_text("Rice blast", c) == "Rice blast\n2 Methods\n\nBody."
    assert embedding_text(None, chunker.Chunk(0, "TEXT", None, 1, 1, "Body.", 2)) == "Body."


# ---- metadata and pipeline --------------------------------------------------------------------------------------

def test_metadata_from_the_first_page_and_document_information():
    blocks = [Block(kind=K.TITLE, text="Rice Blast Resistance in Irrigated Fields", page=1, level=0),
              Block(kind=K.TEXT, text="https://doi.org/10.1016/j.cropro.2021.105432. Received 2020, published 2021, "
                                      "online 2021.", page=1),
              Block(kind=K.TEXT, text="Abstract — " + para(3), page=1)]
    meta = extract(doc(blocks, info={"Author": "A. Karim; B. Das and C. Roy"}), blocks)
    assert meta["title"] == "Rice Blast Resistance in Irrigated Fields"
    assert meta["authors"] == ["A. Karim", "B. Das", "C. Roy"]
    assert meta["doi"] == "10.1016/j.cropro.2021.105432"
    assert meta["year"] == 2021
    assert meta["abstract"].startswith("Sentence number 0")


def test_metadata_ignores_useless_info_titles():
    blocks = [Block(kind=K.TEXT, text="A study of blast on rice", page=1)]
    assert extract(doc(blocks, info={"Title": "Microsoft Word - draft3.docx"}), blocks)["title"] == \
        "A study of blast on rice"


def test_pipeline_is_ready_for_a_clean_document_and_partial_with_textless_pages():
    blocks = [Block(kind=K.HEADING, text="1 Introduction", page=1, level=1), Block(kind=K.TEXT, text=para(3), page=1)]
    ok = process(doc(blocks, pages=1))
    assert ok.outcome == "READY" and ok.warnings == [] and ok.quality["chunkTypes"] == {"TEXT": 1}
    scanned = ParsedDocument(parser="t", parser_version="1", page_count=3, blocks=blocks,
                             pages=[PageInfo(number=1, chars=900), PageInfo(number=2, chars=3),
                                    PageInfo(number=3, chars=0, images=1)])
    partial = process(scanned)
    assert partial.outcome == "PARTIAL" and partial.quality["pagesWithoutText"] == [2, 3]
    assert "2 pages have no extractable text" in partial.warnings[0]
