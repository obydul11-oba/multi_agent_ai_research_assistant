"""Numbers in text, for the numeric checks of Ch.24.4 and Ch.12.4 ("numerical results must quote the table or
sentence"). No imports beyond the standard library, so agents may use it."""
import re

_NUMBER = re.compile(r"(?<![\w.])[-+]?\d+(?:[.,]\d+)*(?:\.\d+)?")


def numbers(text: str) -> set[str]:
    return {n.replace(",", "") for n in _NUMBER.findall(text)}
