"""A run's tabular data file as the Core returns it (U19, FR-18): shared by the Core client and the data tools."""
from dataclasses import dataclass


@dataclass(frozen=True)
class DataFile:
    """The run's data file as the Core returns it: profile and text."""
    data_file_id: str
    filename: str
    row_count: int
    delimiter: str
    columns: list[dict]          # {name, type, missing, distinct}
    text: str

    def types(self) -> dict[str, str]:
        return {c["name"]: c["type"] for c in self.columns}
