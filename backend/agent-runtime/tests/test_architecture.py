"""Runs import-linter: the Python side of the layer rules (the Java side is ArchitectureTest)."""
import subprocess
import sys
from pathlib import Path


def test_import_contracts_hold():
    root = Path(__file__).resolve().parents[1]
    result = subprocess.run([sys.executable, "-m", "importlinter.cli", "lint-imports"], cwd=root,
                            capture_output=True, text=True)
    if result.returncode != 0:  # fall back to the console script if the module entry point differs
        result = subprocess.run(["lint-imports"], cwd=root, capture_output=True, text=True)
    assert result.returncode == 0, result.stdout + result.stderr
