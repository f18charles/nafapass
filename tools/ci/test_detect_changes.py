"""Tests for detect_changes.py"""

import sys
from pathlib import Path
from unittest.mock import MagicMock, patch

sys.path.insert(0, str(Path(__file__).parent.parent))
import detect_changes


def test_detect_changes_services_only():
    """Changes in services/booking only should return booking in services."""
    changed_files = [
        "services/booking/src/main.rs",
        "services/booking/Cargo.toml",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["services"] == ["booking"]
    assert result["contracts"] is False
    assert result["infra"] is False
    assert result["tools"] is False


def test_detect_changes_contracts():
    """Changes in contracts/ should set contracts=True."""
    changed_files = [
        "contracts/http/booking.yaml",
        "contracts/events/order.created.json",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["contracts"] is True
    assert result["services"] == []
    assert result["infra"] is False
    assert result["tools"] is False


def test_detect_changes_multiple_services():
    """Changes across multiple services should list all (sorted alphabetically)."""
    changed_files = [
        "services/booking/src/lib.rs",
        "services/billing/src/main/java/Main.java",
        "services/events/internal/handler.go",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert set(result["services"]) == {"booking", "billing", "events"}
    assert result["contracts"] is False
    assert result["infra"] is False
    assert result["tools"] is False


def test_detect_changes_infra():
    """Changes in infra/ should set infra=True."""
    changed_files = [
        "infra/compose.yaml",
        "infra/README.md",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["infra"] is True
    assert result["services"] == []
    assert result["contracts"] is False
    assert result["tools"] is False


def test_detect_changes_tools():
    """Changes in tools/ should set tools=True."""
    changed_files = [
        "tools/ci/detect_changes.py",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["tools"] is True
    assert result["services"] == []
    assert result["contracts"] is False
    assert result["infra"] is False


def test_detect_changes_web():
    """Changes in web/ should set web=True."""
    changed_files = [
        "web/src/main.tsx",
        "web/package.json",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["web"] is True
    assert result["services"] == []
    assert result["contracts"] is False
    assert result["infra"] is False
    assert result["tools"] is False


def test_detect_changes_mixed():
    """Mixed changes should flag all components."""
    changed_files = [
        "services/booking/src/main.rs",
        "contracts/http/booking.yaml",
        "infra/compose.yaml",
        "tools/ci/check_hygiene.py",
    ]
    result = detect_changes.detect_changed_components(changed_files)
    assert result["services"] == ["booking"]
    assert result["contracts"] is True
    assert result["infra"] is True
    assert result["tools"] is True


def test_detect_changes_empty():
    """Empty list should return all False (no changes)."""
    result = detect_changes.detect_changed_components([])
    assert result["services"] == []
    assert result["contracts"] is False
    assert result["infra"] is False
    assert result["tools"] is False


def test_run_git_diff_mock():
    """Mock git diff to return a known list."""
    mock_result = MagicMock()
    mock_result.returncode = 0
    mock_result.stdout = "services/booking/src/main.rs\ncontracts/http/booking.yaml\n"
    mock_result.stderr = ""

    with patch("detect_changes.subprocess.run", return_value=mock_result):
        files = detect_changes.run_git_diff("main", "HEAD")
        assert files == ["services/booking/src/main.rs", "contracts/http/booking.yaml"]
