#!/usr/bin/env python3
"""Validate Minecraft Map's required localization resources.

The verifier intentionally uses only the Python standard library so it can run
in a clean checkout and in CI without installing packages.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from pathlib import Path
from typing import Any, Iterable


REQUIRED_LOCALES = ("en_us", "zh_cn")
PLACEHOLDER_PATTERN = re.compile(r"%(?:(\d+)\$)?([A-Za-z%])")
JAVA_TRANSLATION_LITERAL_PATTERN = re.compile(
    r'"((?:key(?:\.categories)?|message|hud|screen)\.minecraft_map[^"\\]*)"'
)
SETTING_CONSTANT_PATTERN = re.compile(
    r'private\s+static\s+final\s+String\s+(SETTING_[A-Z0-9_]+)\s*=\s*"([^"]+)"'
)


class ValidationError(Exception):
    """A deterministic validation failure with a user-facing message."""


def parse_json_bytes(payload: bytes, source: str) -> Any:
    """Decode strict UTF-8 JSON and reject duplicate object keys."""

    def reject_duplicate_keys(pairs: Iterable[tuple[str, Any]]) -> dict[str, Any]:
        result: dict[str, Any] = {}
        duplicates: list[str] = []
        for key, value in pairs:
            if key in result:
                duplicates.append(key)
            result[key] = value
        if duplicates:
            duplicate_list = ", ".join(sorted(set(duplicates)))
            raise ValidationError(f"{source}: duplicate JSON keys: {duplicate_list}")
        return result

    try:
        text = payload.decode("utf-8")
    except UnicodeDecodeError as exc:
        raise ValidationError(f"{source}: not valid UTF-8: {exc}") from exc

    try:
        return json.loads(text, object_pairs_hook=reject_duplicate_keys)
    except ValidationError:
        raise
    except json.JSONDecodeError as exc:
        raise ValidationError(
            f"{source}:{exc.lineno}:{exc.colno}: invalid JSON: {exc.msg}"
        ) from exc


def read_json(path: Path) -> Any:
    try:
        payload = path.read_bytes()
    except OSError as exc:
        raise ValidationError(f"cannot read {path}: {exc}") from exc
    return parse_json_bytes(payload, str(path))


def placeholder_signature(value: str) -> Counter[tuple[int, str]]:
    """Return a position-aware signature while allowing explicit reordering."""

    signature: Counter[tuple[int, str]] = Counter()
    implicit_index = 1
    for match in PLACEHOLDER_PATTERN.finditer(value):
        placeholder_type = match.group(2)
        if placeholder_type == "%":
            continue
        explicit_index = match.group(1)
        position = int(explicit_index) if explicit_index else implicit_index
        if explicit_index is None:
            implicit_index += 1
        signature[(position, placeholder_type.lower())] += 1
    return signature


def validate_translation_map(locale: str, value: Any, source: Path) -> dict[str, str]:
    if not isinstance(value, dict):
        raise ValidationError(f"{source}: top-level JSON value must be an object")

    errors: list[str] = []
    validated: dict[str, str] = {}
    for key, translation in value.items():
        if not isinstance(key, str) or not key.strip():
            errors.append(f"{locale}: translation key must be a non-empty string: {key!r}")
            continue
        if key != key.strip():
            errors.append(f"{locale}: translation key has surrounding whitespace: {key!r}")
        if not isinstance(translation, str):
            errors.append(f"{locale}: {key!r} must map to a string")
            continue
        if not translation.strip():
            errors.append(f"{locale}: {key!r} has an empty translation")
        validated[key] = translation

    if errors:
        raise ValidationError("\n".join(errors))
    return validated


def expected_java_translation_keys(project_root: Path) -> set[str]:
    source_root = project_root / "src/main/java"
    if not source_root.is_dir():
        raise ValidationError(f"missing Java source directory: {source_root}")

    sources: dict[Path, str] = {}
    for path in sorted(source_root.rglob("*.java")):
        try:
            sources[path] = path.read_text(encoding="utf-8")
        except (OSError, UnicodeError) as exc:
            raise ValidationError(f"cannot read Java source {path}: {exc}") from exc

    combined = "\n".join(sources.values())
    expected = {
        match.group(1)
        for match in JAVA_TRANSLATION_LITERAL_PATTERN.finditer(combined)
        if not match.group(1).endswith(".")
    }

    setting_ids = {
        symbol: setting_id
        for symbol, setting_id in SETTING_CONSTANT_PATTERN.findall(combined)
    }
    for setting_id in setting_ids.values():
        expected.add(f"screen.minecraft_map.setting.{setting_id}.label")
        expected.add(f"screen.minecraft_map.setting.{setting_id}.description")

    for call in re.findall(r"entries\.add\(choice\((.*?)\)\);", combined, re.DOTALL):
        symbol_match = re.search(r"\b(SETTING_[A-Z0-9_]+)\b", call)
        if symbol_match is None or symbol_match.group(1) not in setting_ids:
            continue
        setting_id = setting_ids[symbol_match.group(1)]
        for choice in re.findall(r'"([^"\\]+)"', call):
            expected.add(f"screen.minecraft_map.setting.{setting_id}.choice.{choice}")

    for diagnostic_id in re.findall(r'\bmetric\("([^"\\]+)"\s*,', combined):
        expected.add(f"screen.minecraft_map.diagnostic.{diagnostic_id}")

    for suffix in re.findall(r'\boption\([^,]+,\s*"([^"\\]+)"\s*,', combined):
        expected.add(f"screen.minecraft_map.waypoint.option.{suffix}")

    return expected


def discover_mod_id(project_root: Path) -> str:
    metadata_path = project_root / "src/main/resources/fabric.mod.json"
    if not metadata_path.is_file():
        raise ValidationError(
            f"missing {metadata_path}; pass --mod-id and --resources-dir for a non-standard layout"
        )
    metadata = read_json(metadata_path)
    if not isinstance(metadata, dict) or not isinstance(metadata.get("id"), str):
        raise ValidationError(f"{metadata_path}: missing string field 'id'")
    mod_id = metadata["id"].strip()
    if not mod_id:
        raise ValidationError(f"{metadata_path}: field 'id' is empty")
    return mod_id


def verify(project_root: Path, resources_dir: Path | None, mod_id: str | None) -> int:
    resolved_mod_id = mod_id or discover_mod_id(project_root)
    resolved_resources = resources_dir or project_root / "src/main/resources"
    lang_dir = resolved_resources / "assets" / resolved_mod_id / "lang"

    translations: dict[str, dict[str, str]] = {}
    errors: list[str] = []
    for locale in REQUIRED_LOCALES:
        path = lang_dir / f"{locale}.json"
        if not path.is_file():
            errors.append(f"missing required locale: {path}")
            continue
        try:
            translations[locale] = validate_translation_map(locale, read_json(path), path)
        except ValidationError as exc:
            errors.append(str(exc))

    if not errors and len(translations) == len(REQUIRED_LOCALES):
        english_keys = set(translations["en_us"])
        chinese_keys = set(translations["zh_cn"])
        missing_chinese = sorted(english_keys - chinese_keys)
        missing_english = sorted(chinese_keys - english_keys)
        if missing_chinese:
            errors.append("missing from zh_cn: " + ", ".join(missing_chinese))
        if missing_english:
            errors.append("missing from en_us: " + ", ".join(missing_english))

        for key in sorted(english_keys & chinese_keys):
            english_signature = placeholder_signature(translations["en_us"][key])
            chinese_signature = placeholder_signature(translations["zh_cn"][key])
            if english_signature != chinese_signature:
                errors.append(
                    f"placeholder mismatch for {key!r}: "
                    f"en_us={dict(english_signature)}, zh_cn={dict(chinese_signature)}"
                )

        try:
            expected_keys = expected_java_translation_keys(project_root)
            missing_runtime_keys = sorted(expected_keys - english_keys)
            if missing_runtime_keys:
                errors.append(
                    "player-facing Java translation keys missing from both locales: "
                    + ", ".join(missing_runtime_keys)
                )
        except ValidationError as exc:
            errors.append(str(exc))

    if errors:
        for message in errors:
            print(f"[localization] ERROR: {message}", file=sys.stderr)
        return 1

    key_count = len(translations["en_us"])
    print(
        f"[localization] OK: {key_count} keys match across "
        f"{', '.join(REQUIRED_LOCALES)} for mod {resolved_mod_id!r}."
    )
    return 0


def build_parser() -> argparse.ArgumentParser:
    default_root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(
        description="Validate en_us.json/zh_cn.json syntax, key parity, values, and placeholders."
    )
    parser.add_argument(
        "--project-root",
        type=Path,
        default=default_root,
        help=f"project root (default: {default_root})",
    )
    parser.add_argument(
        "--resources-dir",
        type=Path,
        help="resources root containing assets/ (default: <project>/src/main/resources)",
    )
    parser.add_argument(
        "--mod-id",
        help="mod id (default: read from src/main/resources/fabric.mod.json)",
    )
    return parser


def main() -> int:
    args = build_parser().parse_args()
    project_root = args.project_root.expanduser().resolve()
    resources_dir = args.resources_dir.expanduser().resolve() if args.resources_dir else None
    try:
        return verify(project_root, resources_dir, args.mod_id)
    except ValidationError as exc:
        print(f"[localization] ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
