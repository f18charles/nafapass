"""Tests for image_state.py"""

from pathlib import Path

import image_state


def test_source_hash_changes_when_source_changes(tmp_path: Path) -> None:
    context = tmp_path / "svc"
    (context / "src").mkdir(parents=True)
    (context / "src" / "main.rs").write_text("fn main() {}", encoding="utf-8")

    first = image_state.source_hash("svc", base=tmp_path)
    again = image_state.source_hash("svc", base=tmp_path)
    assert first == again

    (context / "src" / "main.rs").write_text("fn main() { println!(); }", encoding="utf-8")
    assert image_state.source_hash("svc", base=tmp_path) != first


def test_source_hash_ignores_generated_dirs_and_dockerignore(tmp_path: Path) -> None:
    context = tmp_path / "svc"
    (context / "src").mkdir(parents=True)
    (context / "src" / "main.rs").write_text("fn main() {}", encoding="utf-8")
    (context / ".dockerignore").write_text("tests/\n*.md\n", encoding="utf-8")
    baseline = image_state.source_hash("svc", base=tmp_path)

    for ignored_dir in ("node_modules", "target", "dist", "coverage"):
        path = context / ignored_dir
        path.mkdir()
        (path / "artifact.bin").write_text("generated", encoding="utf-8")
    (context / "tests").mkdir()
    (context / "tests" / "service_test.rs").write_text("test", encoding="utf-8")
    (context / "README.md").write_text("docs", encoding="utf-8")

    assert image_state.source_hash("svc", base=tmp_path) == baseline


def test_stale_check_compares_label_to_source_hash(monkeypatch) -> None:
    spec = image_state.ImageSpec("booking", "img:latest", "services/booking", "services/booking/Dockerfile", "services/booking")
    monkeypatch.setattr(image_state, "source_hash", lambda _root: "new-hash")
    monkeypatch.setattr(image_state, "_image_label", lambda _image: (True, "old-hash"))
    assert image_state._is_stale(spec) == (True, True)

    monkeypatch.setattr(image_state, "_image_label", lambda _image: (True, "new-hash"))
    assert image_state._is_stale(spec) == (False, True)

    monkeypatch.setattr(image_state, "_image_label", lambda _image: (False, None))
    assert image_state._is_stale(spec) == (True, False)


def test_build_rebuilds_only_stale_images(monkeypatch) -> None:
    stale_spec = image_state.ImageSpec(
        "booking", "img-booking:latest", "services/booking", "services/booking/Dockerfile", "services/booking"
    )
    fresh_spec = image_state.ImageSpec(
        "web", "img-web:latest", "web", "web/Dockerfile", "web"
    )
    calls: list[list[str]] = []
    results = iter([(True, True), (False, True)])

    monkeypatch.setattr(image_state, "image_specs", lambda: [stale_spec, fresh_spec])
    monkeypatch.setattr(image_state, "_is_stale", lambda _spec: next(results))
    monkeypatch.setattr(image_state, "_image_label", lambda _image: (True, "old"))
    monkeypatch.setattr(image_state, "source_hash", lambda _root: "new")
    monkeypatch.setattr(
        image_state,
        "_run_docker",
        lambda args, check=False: calls.append(args) or image_state.subprocess.CompletedProcess(args, 0, "", ""),
    )

    assert image_state.build() == 0
    assert len(calls) == 1
    assert "img-booking:latest" in calls[0]
    assert "img-web:latest" not in calls[0]


def test_push_skips_images_matching_remote_label(monkeypatch) -> None:
    same_spec = image_state.ImageSpec(
        "booking", "img-booking:latest", "services/booking", "services/booking/Dockerfile", "services/booking"
    )
    changed_spec = image_state.ImageSpec(
        "web", "img-web:latest", "web", "web/Dockerfile", "web"
    )
    fake_spec = image_state.ImageSpec(
        "fake-payment-provider",
        "nafapass-fake-payment-provider:latest",
        ".",
        "tools/fake_payment_provider/Dockerfile",
        "tools/fake_payment_provider",
    )
    pushed: list[str] = []
    remote = {"img-booking:latest": "new-hash", "img-web:latest": "old-hash"}

    monkeypatch.setattr(
        image_state, "image_specs", lambda: [same_spec, changed_spec, fake_spec]
    )
    monkeypatch.setattr(image_state, "_image_label", lambda _image: (True, "new-hash"))
    monkeypatch.setattr(image_state, "source_hash", lambda _root: "new-hash")
    monkeypatch.setattr(image_state, "_remote_label", lambda image: remote[image])
    monkeypatch.setattr(
        image_state,
        "_push_image",
        lambda image: pushed.append(image) or 0,
    )

    assert image_state.push() == 0
    assert pushed == ["img-web:latest"]


def test_push_refuses_stale_local_images(monkeypatch) -> None:
    spec = image_state.ImageSpec(
        "booking", "img-booking:latest", "services/booking", "services/booking/Dockerfile", "services/booking"
    )
    pushed: list[str] = []
    monkeypatch.setattr(image_state, "image_specs", lambda: [spec])
    monkeypatch.setattr(image_state, "_image_label", lambda _image: (True, "old-hash"))
    monkeypatch.setattr(image_state, "source_hash", lambda _root: "new-hash")
    monkeypatch.setattr(
        image_state,
        "_push_image",
        lambda image: pushed.append(image) or 0,
    )

    assert image_state.push() == 1
    assert pushed == []
