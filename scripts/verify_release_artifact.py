#!/usr/bin/env python3
"""Verify a built Minecraft Map release JAR and its sources JAR.

Only Python's standard library is used. The script is read-only: it reports the
SHA-256 digest but never edits the artifact or creates checksum files.
"""

from __future__ import annotations

import argparse
import hashlib
import ipaddress
import json
import re
import sys
import zipfile
from collections import Counter
from pathlib import Path, PurePosixPath
from typing import Any, Iterable


REQUIRED_LOCALES = ("en_us", "zh_cn")
PLACEHOLDER_PATTERN = re.compile(r"%(?:(\d+)\$)?([A-Za-z%])")
BANNED_PARTS = {".git", ".gradle", ".idea"}
BANNED_ROOTS = {
    "config",
    "crash-reports",
    "debug",
    "logs",
    "map-cache",
    "minecraft_map",
    "profiling",
    "resourcepacks",
    "run",
    "runs",
    "saves",
    "screenshots",
    "shaderpacks",
}
BANNED_NAMES = {
    ".DS_Store",
    ".git-credentials",
    ".netrc",
    ".npmrc",
    ".pypirc",
    "Thumbs.db",
    "credentials",
    "credentials.json",
    "id_ed25519",
    "id_rsa",
    "known_hosts",
    "launcher_accounts.json",
    "launcher_profiles.json",
    "options.txt",
    "server.properties",
    "servers.dat",
    "usercache.json",
}
BANNED_LOWER_NAMES = {candidate.lower() for candidate in BANNED_NAMES}
BANNED_SUFFIXES = (".jks", ".key", ".keystore", ".p12", ".pem", ".pfx")
DEPENDENCY_CLASS_PREFIXES = (
    "com/terraformersmc/",
    "net/fabricmc/",
    "net/minecraft/",
    "org/lwjgl/",
)
VERIFICATION_PREFIX = "com/zoyluo/minecraftmap/verification/"
MAX_SCANNED_ENTRY_BYTES = 64 * 1024 * 1024
ASCII_STRING_PATTERN = re.compile(rb"[\x20-\x7e]{4,}")
OPAQUE_BINARY_SUFFIXES = {
    ".gif",
    ".jpeg",
    ".jpg",
    ".mp3",
    ".ogg",
    ".png",
    ".webp",
    ".wav",
}
COMMON_MINECRAFT_HOST_PREFIXES = {"hub", "mc", "minecraft", "play", "server"}
NON_SERVER_HOST_PREFIXES = {
    "com",
    "context",
    "hud",
    "java",
    "javax",
    "key",
    "message",
    "modal",
    "net",
    "org",
    "preview",
    "screen",
    "value",
}
ABSOLUTE_USER_PATH_PATTERNS = (
    re.compile(r"/(?:Users|home)/[^/\s]+/"),
    re.compile(r"/(?:root|tmp|var/tmp)/"),
    re.compile(r"/private/var/folders/"),
    re.compile(r"(?<![A-Za-z0-9])[A-Za-z]:[\\/]"),
)
PRIVATE_KEY_PATTERN = re.compile(r"-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----")
PROVIDER_TOKEN_PATTERNS = (
    re.compile(r"\bAKIA[0-9A-Z]{16}\b"),
    re.compile(r"\bAIza[0-9A-Za-z_-]{35}\b"),
    re.compile(r"\bgithub_pat_[A-Za-z0-9_]{20,}\b"),
    re.compile(r"\bgh[pousr]_[A-Za-z0-9]{20,}\b"),
    re.compile(r"\bxox[baprs]-[A-Za-z0-9-]{20,}\b"),
    re.compile(r"\bsk-[A-Za-z0-9_-]{20,}\b"),
    re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/-]{20,}=*"),
)
CREDENTIAL_ASSIGNMENT_PATTERN = re.compile(
    r"(?i)\b(?:api[_-]?key|access[_-]?token|auth[_-]?token|client[_-]?secret|"
    r"private[_-]?key|password|passwd)\b\s*[:=]\s*[\"']?[A-Za-z0-9+/=_-]{16,}"
)
IPV4_PATTERN = re.compile(
    r"(?<![0-9.])(?P<host>[0-9]{1,3}(?:\.[0-9]{1,3}){3})(?::(?P<port>[0-9]{1,5}))?(?![0-9.])"
)
BRACKETED_IPV6_PATTERN = re.compile(
    r"(?<![0-9A-Fa-f:])\[(?P<host>[0-9A-Fa-f:]{2,})\](?::(?P<port>[0-9]{1,5}))?"
)
RAW_IPV6_PATTERN = re.compile(
    r"(?<![0-9A-Fa-f:])(?P<host>(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4})(?![0-9A-Fa-f:])"
)
HOSTNAME_PATTERN = re.compile(
    r"(?<![A-Za-z0-9_./:@-])"
    r"(?P<host>(?:[A-Za-z0-9-]{1,63}\.)+"
    r"(?:com|net|org|io|gg|dev|xyz|me|co|cn|de|uk|ru|us|ca|jp|fr|au|nl|eu|"
    r"info|online|site|top|club|game|games|network|world))"
    r"(?::(?P<port>[0-9]{1,5}))?"
    r"(?![A-Za-z0-9_.-])",
    re.IGNORECASE,
)


class ValidationError(Exception):
    """A deterministic validation failure with a user-facing message."""


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    try:
        with path.open("rb") as handle:
            for chunk in iter(lambda: handle.read(1024 * 1024), b""):
                digest.update(chunk)
    except OSError as exc:
        raise ValidationError(f"cannot hash {path}: {exc}") from exc
    return digest.hexdigest()


def parse_json_bytes(payload: bytes, source: str) -> Any:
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


def placeholder_signature(value: str) -> Counter[tuple[int, str]]:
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


def read_gradle_properties(project_root: Path) -> dict[str, str]:
    result: dict[str, str] = {}
    path = project_root / "gradle.properties"
    if not path.is_file():
        return result
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except OSError as exc:
        raise ValidationError(f"cannot read {path}: {exc}") from exc
    for raw_line in lines:
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        result[key.strip()] = value.strip()
    return result


def find_main_jar(project_root: Path) -> Path:
    lib_dir = project_root / "build/libs"
    candidates = sorted(
        path
        for path in lib_dir.glob("*.jar")
        if not any(marker in path.stem for marker in ("-sources", "-javadoc", "-dev"))
    )
    if not candidates:
        raise ValidationError(
            f"no release JAR found in {lib_dir}; run ./gradlew clean build first or pass a JAR path"
        )
    if len(candidates) > 1:
        rendered = ", ".join(str(path) for path in candidates)
        raise ValidationError(f"multiple release JARs found; pass one explicitly: {rendered}")
    return candidates[0]


def ensure_safe_entries(names: list[str], source: Path) -> list[str]:
    errors: list[str] = []
    duplicates = sorted(name for name, count in Counter(names).items() if count > 1)
    if duplicates:
        errors.append(f"{source}: duplicate ZIP entries: {', '.join(duplicates)}")

    for name in names:
        normalized_name = name.rstrip("/")
        pure_path = PurePosixPath(normalized_name)
        if name.startswith("/") or "\\" in name or ".." in pure_path.parts:
            errors.append(f"{source}: unsafe ZIP entry: {name}")
            continue
        lowered_name = pure_path.name.lower()
        lowered_parts = tuple(part.lower() for part in pure_path.parts)
        sensitive_name = (
            lowered_name in BANNED_LOWER_NAMES
            or lowered_name == ".env"
            or lowered_name.startswith(".env.")
            or lowered_name.endswith(BANNED_SUFFIXES)
        )
        sensitive_root = bool(lowered_parts) and lowered_parts[0] in BANNED_ROOTS
        if sensitive_name or sensitive_root or any(part in BANNED_PARTS for part in lowered_parts):
            errors.append(f"{source}: local/generated file must not be published: {name}")
    return errors


def valid_port(raw_port: str | None) -> bool:
    if raw_port is None:
        return True
    value = int(raw_port)
    return 1 <= value <= 65_535


def contains_server_address(value: str) -> bool:
    for match in IPV4_PATTERN.finditer(value):
        if valid_port(match.group("port")) and all(
            0 <= int(part) <= 255 for part in match.group("host").split(".")
        ):
            return True

    for match in BRACKETED_IPV6_PATTERN.finditer(value):
        if not valid_port(match.group("port")):
            continue
        try:
            ipaddress.IPv6Address(match.group("host"))
            return True
        except ipaddress.AddressValueError:
            pass

    for match in RAW_IPV6_PATTERN.finditer(value):
        host = match.group("host")
        # Java method references and random binary strings commonly contain bare
        # "::"; an address candidate must contain at least one numeric nibble.
        if not any(character.isdigit() for character in host):
            continue
        normalized_value = value.strip().strip("\"'")
        if normalized_value != host:
            continue
        try:
            ipaddress.IPv6Address(host)
            return True
        except ipaddress.AddressValueError:
            pass

    normalized_value = value.strip().strip("\"'")
    for match in HOSTNAME_PATTERN.finditer(value):
        port = match.group("port")
        host = match.group("host")
        first_label = host.split(".", 1)[0].lower()
        if not valid_port(port):
            continue
        if port is not None or first_label in COMMON_MINECRAFT_HOST_PREFIXES:
            return True
        if normalized_value == host and first_label not in NON_SERVER_HOST_PREFIXES:
            return True
    return False


def scan_sensitive_archive_contents(
    archive: zipfile.ZipFile, names: Iterable[str], source: Path
) -> list[str]:
    errors: list[str] = []
    for name in sorted(names):
        info = archive.getinfo(name)
        if info.is_dir():
            continue
        if info.file_size > MAX_SCANNED_ENTRY_BYTES:
            errors.append(
                f"{source}: entry is too large for the mandatory sensitive-content scan: {name}"
            )
            continue
        try:
            payload = archive.read(info)
        except (KeyError, OSError, RuntimeError) as exc:
            errors.append(f"{source}: cannot scan {name}: {exc}")
            continue

        findings: set[str] = set()
        scan_textual_locations = PurePosixPath(name).suffix.lower() not in OPAQUE_BINARY_SUFFIXES
        for raw_value in ASCII_STRING_PATTERN.findall(payload):
            value = raw_value.decode("ascii")
            if scan_textual_locations and any(
                pattern.search(value) for pattern in ABSOLUTE_USER_PATH_PATTERNS
            ):
                findings.add("absolute local user path")
            if PRIVATE_KEY_PATTERN.search(value):
                findings.add("private-key material")
            if any(pattern.search(value) for pattern in PROVIDER_TOKEN_PATTERNS):
                findings.add("provider credential token")
            if CREDENTIAL_ASSIGNMENT_PATTERN.search(value):
                findings.add("credential-like assignment")
            if scan_textual_locations and contains_server_address(value):
                findings.add("raw server address")

        for finding in sorted(findings):
            errors.append(f"{source}: {name}: contains {finding}")
    return errors


def validate_mit_license(
    archive: zipfile.ZipFile, names: Iterable[str], artifact_label: str
) -> list[str]:
    license_entries = [
        name
        for name in names
        if PurePosixPath(name).parent == PurePosixPath(".")
        and PurePosixPath(name).name.upper().startswith("LICENSE")
    ]
    if not license_entries:
        return [f"{artifact_label} does not contain a root LICENSE file"]
    if not any(b"MIT License" in archive.read(name) for name in license_entries):
        return [f"{artifact_label} LICENSE does not contain the MIT License text"]
    return []


def entrypoint_class_names(metadata: dict[str, Any]) -> list[str]:
    result: list[str] = []
    entrypoints = metadata.get("entrypoints", {})
    if not isinstance(entrypoints, dict):
        return result
    for definitions in entrypoints.values():
        values = definitions if isinstance(definitions, list) else [definitions]
        for definition in values:
            value: Any = definition
            if isinstance(definition, dict):
                value = definition.get("value")
            if isinstance(value, str) and value:
                result.append(value.split("::", 1)[0])
    return result


def referenced_mixin_configs(metadata: dict[str, Any]) -> list[str]:
    result: list[str] = []
    mixins = metadata.get("mixins", [])
    values = mixins if isinstance(mixins, list) else [mixins]
    for value in values:
        config: Any = value
        if isinstance(value, dict):
            config = value.get("config")
        if isinstance(config, str) and config:
            result.append(config)
    return result


def validate_language_payloads(
    archive: zipfile.ZipFile, names: set[str], mod_id: str
) -> list[str]:
    errors: list[str] = []
    translations: dict[str, dict[str, str]] = {}
    for locale in REQUIRED_LOCALES:
        path = f"assets/{mod_id}/lang/{locale}.json"
        if path not in names:
            errors.append(f"missing required locale in JAR: {path}")
            continue
        try:
            value = parse_json_bytes(archive.read(path), path)
        except (KeyError, OSError, ValidationError) as exc:
            errors.append(str(exc))
            continue
        if not isinstance(value, dict):
            errors.append(f"{path}: top-level JSON value must be an object")
            continue
        invalid_keys = [key for key in value if not isinstance(key, str) or not key.strip()]
        invalid_values = [
            key
            for key, translation in value.items()
            if not isinstance(translation, str) or not translation.strip()
        ]
        if invalid_keys:
            errors.append(f"{path}: contains empty or non-string keys: {invalid_keys}")
        if invalid_values:
            errors.append(f"{path}: contains empty or non-string translations: {invalid_values}")
        if not invalid_keys and not invalid_values:
            translations[locale] = value

    if len(translations) == len(REQUIRED_LOCALES):
        english_keys = set(translations["en_us"])
        chinese_keys = set(translations["zh_cn"])
        if english_keys != chinese_keys:
            errors.append(
                "JAR locale key mismatch: "
                f"missing zh_cn={sorted(english_keys - chinese_keys)}, "
                f"missing en_us={sorted(chinese_keys - english_keys)}"
            )
        for key in sorted(english_keys & chinese_keys):
            english_signature = placeholder_signature(translations["en_us"][key])
            chinese_signature = placeholder_signature(translations["zh_cn"][key])
            if english_signature != chinese_signature:
                errors.append(
                    f"JAR placeholder mismatch for {key!r}: "
                    f"en_us={dict(english_signature)}, zh_cn={dict(chinese_signature)}"
                )
    return errors


def validate_main_jar(
    jar_path: Path, expected_id: str, expected_version: str | None
) -> tuple[list[str], str, str]:
    errors: list[str] = []
    if not jar_path.is_file():
        raise ValidationError(f"release JAR does not exist: {jar_path}")
    if "-sources" in jar_path.stem or "-javadoc" in jar_path.stem or "-dev" in jar_path.stem:
        errors.append(f"main artifact has a non-release classifier: {jar_path.name}")
    if jar_path.stat().st_size == 0:
        errors.append(f"release JAR is empty: {jar_path}")

    try:
        with zipfile.ZipFile(jar_path) as archive:
            bad_entry = archive.testzip()
            if bad_entry:
                errors.append(f"{jar_path}: corrupt ZIP entry: {bad_entry}")
            entry_names = archive.namelist()
            errors.extend(ensure_safe_entries(entry_names, jar_path))
            names = set(entry_names)
            errors.extend(scan_sensitive_archive_contents(archive, names, jar_path))
            nested_jars = sorted(name for name in names if name.lower().endswith(".jar"))
            if nested_jars:
                errors.append(
                    "production JAR must not bundle nested dependencies: "
                    + ", ".join(nested_jars)
                )
            dependency_classes = sorted(
                name
                for name in names
                if name.endswith(".class")
                and name.startswith(DEPENDENCY_CLASS_PREFIXES)
            )
            if dependency_classes:
                errors.append(
                    "production JAR contains dependency classes: "
                    + ", ".join(dependency_classes[:20])
                )
            verification_entries = sorted(
                name for name in names if name.startswith(VERIFICATION_PREFIX)
            )
            if verification_entries:
                errors.append(
                    "production JAR contains verification-only classes/resources: "
                    + ", ".join(verification_entries[:20])
                )
            modmenu_resources = sorted(
                name
                for name in names
                if name.startswith("assets/modmenu/")
                or name.startswith("com/terraformersmc/")
                or "mixins.modmenu" in name
            )
            if modmenu_resources:
                errors.append(
                    "production JAR accidentally bundles Mod Menu content: "
                    + ", ".join(modmenu_resources[:20])
                )

            if "fabric.mod.json" not in names:
                errors.append("missing fabric.mod.json")
                return errors, expected_id, expected_version or "unknown"
            try:
                metadata = parse_json_bytes(archive.read("fabric.mod.json"), "fabric.mod.json")
            except ValidationError as exc:
                errors.append(str(exc))
                return errors, expected_id, expected_version or "unknown"
            if not isinstance(metadata, dict):
                errors.append("fabric.mod.json: top-level JSON value must be an object")
                return errors, expected_id, expected_version or "unknown"

            actual_id = metadata.get("id")
            actual_version = metadata.get("version")
            if metadata.get("schemaVersion") != 1:
                errors.append("fabric.mod.json: schemaVersion must be 1")
            if actual_id != expected_id:
                errors.append(
                    f"fabric.mod.json: expected id {expected_id!r}, found {actual_id!r}"
                )
            if not isinstance(actual_version, str) or not actual_version.strip():
                errors.append("fabric.mod.json: version must be a non-empty string")
                actual_version = "unknown"
            elif "${" in actual_version:
                errors.append(f"fabric.mod.json: unexpanded version placeholder: {actual_version}")
            if expected_version and actual_version != expected_version:
                errors.append(
                    f"fabric.mod.json: expected version {expected_version!r}, found {actual_version!r}"
                )
            if metadata.get("environment") != "client":
                errors.append("fabric.mod.json: environment must be 'client'")
            license_value = metadata.get("license")
            licenses = license_value if isinstance(license_value, list) else [license_value]
            if "MIT" not in licenses:
                errors.append("fabric.mod.json: license must include 'MIT'")
            if not isinstance(metadata.get("name"), str) or not metadata["name"].strip():
                errors.append("fabric.mod.json: name must be a non-empty string")

            dependencies = metadata.get("depends")
            if not isinstance(dependencies, dict):
                errors.append("fabric.mod.json: depends must be an object")
            else:
                for dependency in ("fabricloader", "fabric-api", "minecraft", "java"):
                    if dependency not in dependencies:
                        errors.append(f"fabric.mod.json: missing dependency constraint {dependency!r}")
                if "modmenu" in dependencies:
                    errors.append(
                        "fabric.mod.json: Mod Menu must be optional (use suggests, not depends)"
                    )

            suggestions = metadata.get("suggests")
            if not isinstance(suggestions, dict) or "modmenu" not in suggestions:
                errors.append("fabric.mod.json: optional Mod Menu integration must be in suggests")
            elif suggestions.get("modmenu") != ">=12.0.1 <13.0.0":
                errors.append(
                    "fabric.mod.json: Mod Menu suggestion must stay within the reviewed 12.x range"
                )

            entrypoints = metadata.get("entrypoints")
            if not isinstance(entrypoints, dict) or not entrypoints.get("client"):
                errors.append("fabric.mod.json: a client entrypoint is required")
            elif "main" in entrypoints or "server" in entrypoints:
                errors.append(
                    "fabric.mod.json: pure client artifact must not define main/server entrypoints"
                )

            icon_path = metadata.get("icon")
            if not isinstance(icon_path, str) or icon_path not in names:
                errors.append(f"fabric.mod.json: referenced icon is missing: {icon_path!r}")

            for config in referenced_mixin_configs(metadata):
                if config not in names:
                    errors.append(f"fabric.mod.json: referenced mixin config is missing: {config}")

            for class_name in entrypoint_class_names(metadata):
                class_path = class_name.replace(".", "/") + ".class"
                if class_path not in names:
                    errors.append(
                        f"fabric.mod.json: entrypoint class is missing from JAR: {class_name}"
                    )

            errors.extend(validate_mit_license(archive, names, "release JAR"))

            errors.extend(validate_language_payloads(archive, names, str(actual_id)))
    except (OSError, zipfile.BadZipFile) as exc:
        raise ValidationError(f"cannot read release JAR {jar_path}: {exc}") from exc

    return errors, str(actual_id), str(actual_version)


def validate_sources_jar(sources_path: Path) -> list[str]:
    errors: list[str] = []
    if not sources_path.is_file():
        return [f"sources JAR does not exist: {sources_path}"]
    try:
        with zipfile.ZipFile(sources_path) as archive:
            bad_entry = archive.testzip()
            if bad_entry:
                errors.append(f"{sources_path}: corrupt ZIP entry: {bad_entry}")
            names = archive.namelist()
            errors.extend(ensure_safe_entries(names, sources_path))
            errors.extend(scan_sensitive_archive_contents(archive, names, sources_path))
            if not any(name.endswith(".java") for name in names):
                errors.append(f"{sources_path}: contains no Java source files")
            class_files = [name for name in names if name.endswith(".class")]
            if class_files:
                errors.append(f"{sources_path}: must not contain .class files")
            verification_sources = [
                name for name in names if name.startswith(VERIFICATION_PREFIX)
            ]
            if verification_sources:
                errors.append(
                    f"{sources_path}: contains verification-only sources/resources: "
                    + ", ".join(verification_sources[:20])
                )
            errors.extend(validate_mit_license(archive, names, "sources JAR"))
    except (OSError, zipfile.BadZipFile) as exc:
        errors.append(f"cannot read sources JAR {sources_path}: {exc}")
    return errors


def checksum_matches(jar_path: Path, checksum_path: Path) -> list[str]:
    if not checksum_path.is_file():
        return [f"checksum file does not exist: {checksum_path}"]
    candidates: list[tuple[str, str | None]] = []
    try:
        for line in checksum_path.read_text(encoding="utf-8").splitlines():
            parts = line.strip().split()
            if not parts:
                continue
            candidate = parts[0].lower()
            if not re.fullmatch(r"[0-9a-f]{64}", candidate):
                continue
            referenced_name = parts[-1].lstrip("*") if len(parts) > 1 else None
            candidates.append((candidate, referenced_name))
    except (OSError, UnicodeError) as exc:
        return [f"cannot read checksum file {checksum_path}: {exc}"]
    if not candidates:
        return [f"checksum file contains no SHA-256 digest: {checksum_path}"]

    matching = [
        digest
        for digest, referenced_name in candidates
        if referenced_name is None or Path(referenced_name).name == jar_path.name
    ]
    if not matching:
        return [f"checksum file has no entry for {jar_path.name}: {checksum_path}"]
    if len(set(matching)) != 1:
        return [f"checksum file has conflicting entries for {jar_path.name}: {checksum_path}"]

    expected_digest = matching[0]
    try:
        actual_digest = sha256_file(jar_path)
    except ValidationError as exc:
        return [str(exc)]
    if expected_digest != actual_digest:
        return [
            f"SHA-256 mismatch for {jar_path.name}: expected {expected_digest}, found {actual_digest}"
        ]
    return []


def build_parser() -> argparse.ArgumentParser:
    default_root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(
        description="Verify the main JAR, sources JAR, metadata, resources, and optional checksum."
    )
    parser.add_argument("jar", nargs="?", type=Path, help="main release JAR")
    parser.add_argument(
        "--project-root",
        type=Path,
        default=default_root,
        help=f"project root (default: {default_root})",
    )
    parser.add_argument("--sources", type=Path, help="sources JAR (auto-detected by default)")
    parser.add_argument("--checksum", type=Path, help="SHA-256 checksum file to verify")
    parser.add_argument("--expected-id", default="minecraft_map", help="expected Fabric mod id")
    parser.add_argument(
        "--expected-version",
        help="expected version (default: mod_version from gradle.properties)",
    )
    return parser


def main() -> int:
    args = build_parser().parse_args()
    project_root = args.project_root.expanduser().resolve()
    try:
        properties = read_gradle_properties(project_root)
        expected_version = args.expected_version or properties.get("mod_version")
        jar_path = args.jar.expanduser().resolve() if args.jar else find_main_jar(project_root)
        sources_path = (
            args.sources.expanduser().resolve()
            if args.sources
            else jar_path.with_name(jar_path.stem + "-sources.jar")
        )

        errors, mod_id, version = validate_main_jar(
            jar_path, args.expected_id, expected_version
        )
        errors.extend(validate_sources_jar(sources_path))
        if args.checksum:
            checksum_path = args.checksum.expanduser().resolve()
            errors.extend(checksum_matches(jar_path, checksum_path))
            errors.extend(checksum_matches(sources_path, checksum_path))

        if errors:
            for message in errors:
                print(f"[artifact] ERROR: {message}", file=sys.stderr)
            return 1

        digest = sha256_file(jar_path)
        sources_digest = sha256_file(sources_path)
        print(f"[artifact] OK: {jar_path}")
        print(f"[artifact] OK: {sources_path}")
        print(f"[artifact] metadata: id={mod_id}, version={version}, environment=client")
        print(f"[artifact] sha256: {digest}  {jar_path.name}")
        print(f"[artifact] sha256: {sources_digest}  {sources_path.name}")
        return 0
    except ValidationError as exc:
        print(f"[artifact] ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
