import pytest

from agent_runtime.resilience import reset_breakers


@pytest.fixture(autouse=True)
def _fresh_circuit_breakers():
    """Breakers are process-wide; each test starts with all of them closed."""
    reset_breakers()
    yield
    reset_breakers()
