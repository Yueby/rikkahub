#!/usr/bin/env python3
"""Parse CI failures and publish GitHub Check Run Annotations & Step Summary.

Uses only the Python 3 standard library so it runs on any GitHub-hosted runner
without extra dependencies.
"""

from __future__ import annotations

import argparse
import os
import re
import xml.etree.ElementTree as ET
from pathlib import Path

MAX_ANNOTATIONS = 10
MAX_ANNOTATION_CHARS = 1000
MAX_TITLE_CHARS = 200
MAX_STACK_PREVIEW_LINES = 6
TAIL_LINE_COUNT = 25

ANSI_RE = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
TS_ERROR_RE = re.compile(r"error TS\d+:")
OXLINT_HEADER_RE = re.compile(r"^\s*(?:×|x)\s+\S+")
OXLINT_LOC_RE = re.compile(r"^\s*(?:╭─\[|,-\[)")
OXLINT_SUMMARY_RE = re.compile(r"Found\s+\d+\s+error", re.IGNORECASE)
OXFMT_SUMMARY_RE = re.compile(
    r"(?:Format issues found|Code style issues found|would be reformatted|files? need formatting)",
    re.IGNORECASE,
)
WEB_BUILD_ERROR_RE = re.compile(
    r"(?:error during build:|^\s*ERROR:|Build failed|\[vite[^\]]*\]\s*.*error|"
    r"SyntaxError:|ReferenceError:|TypeError:|ELIFECYCLE|Command failed with exit code)",
    re.IGNORECASE,
)
JAVAC_ERROR_RE = re.compile(r"^[^:\s]+:\d+:\s*error:")


def strip_ansi(text: str) -> str:
    return ANSI_RE.sub("", text)


def escape_data(value: str) -> str:
    return value.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def escape_property(value: str) -> str:
    return (
        value.replace("%", "%25")
        .replace("\r", "%0D")
        .replace("\n", "%0A")
        .replace(":", "%3A")
        .replace(",", "%2C")
    )


def truncate(text: str, max_len: int = MAX_ANNOTATION_CHARS) -> str:
    text = text.strip()
    if len(text) <= max_len:
        return text
    if max_len <= 3:
        return text[:max_len]
    return text[: max_len - 3].rstrip() + "..."


def emit_error_annotation(title: str, message: str) -> None:
    safe_title = escape_property(truncate(title, MAX_TITLE_CHARS))
    safe_message = escape_data(truncate(message, MAX_ANNOTATION_CHARS))
    print(f"::error title={safe_title}::{safe_message}")


def append_step_summary(markdown: str) -> None:
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if not summary_path:
        return
    path = Path(summary_path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as fh:
        fh.write(markdown)
        if not markdown.endswith("\n"):
            fh.write("\n")


def markdown_code_block(content: str, lang: str = "") -> str:
    fence = "```"
    while fence in content:
        fence += "`"
    return f"{fence}{lang}\n{content.rstrip()}\n{fence}"


def dedupe_preserve_order(items: list[str]) -> list[str]:
    seen: set[str] = set()
    result: list[str] = []
    for item in items:
        normalized = item.strip()
        if not normalized or normalized in seen:
            continue
        seen.add(normalized)
        result.append(normalized)
    return result


def read_log_text(log_path: Path) -> str:
    if not log_path.is_file():
        return ""
    raw = log_path.read_text(encoding="utf-8", errors="replace")
    return strip_ansi(raw)


def collect_junit_failures(root: Path) -> list[dict[str, str]]:
    failures: list[dict[str, str]] = []
    xml_files = sorted(root.glob("**/build/test-results/**/*.xml"))
    for xml_file in xml_files:
        try:
            tree = ET.parse(xml_file)
        except (ET.ParseError, OSError):
            continue
        xml_root = tree.getroot()
        for testcase in xml_root.iter("testcase"):
            classname = (testcase.attrib.get("classname") or "").strip()
            name = (testcase.attrib.get("name") or "").strip()
            if classname and name:
                title = f"{classname}.{name}"
            else:
                title = classname or name or "Unit Test Failed"

            for tag in ("failure", "error"):
                for elem in testcase.findall(tag):
                    err_type = (elem.attrib.get("type") or "").strip()
                    message = strip_ansi((elem.attrib.get("message") or "").strip())
                    body = strip_ansi((elem.text or "").strip())

                    body_lines = [line.rstrip() for line in body.splitlines() if line.strip()]
                    if not message and body_lines:
                        message = body_lines[0].strip()

                    stack_lines = body_lines
                    if stack_lines and message and stack_lines[0].strip() == message:
                        stack_lines = stack_lines[1:]
                    preview_lines = stack_lines[:MAX_STACK_PREVIEW_LINES]

                    parts: list[str] = []
                    if err_type and err_type not in message:
                        parts.append(f"{err_type}: {message}" if message else err_type)
                    elif message:
                        parts.append(message)
                    else:
                        parts.append(f"Test {tag}")
                    if preview_lines:
                        parts.append("\n".join(preview_lines))

                    try:
                        rel_source = str(xml_file.relative_to(root))
                    except ValueError:
                        rel_source = str(xml_file)

                    failures.append(
                        {
                            "title": title,
                            "kind": tag,
                            "type": err_type,
                            "message": message,
                            "annotation": "\n".join(parts),
                            "body": body or message or f"Test {tag}",
                            "source": rel_source,
                        }
                    )
    return failures


def extract_android_log_errors(log_text: str) -> tuple[list[str], list[str]]:
    lines = [line.rstrip() for line in log_text.splitlines()]
    non_empty = [line for line in lines if line.strip()]
    tail_lines = non_empty[-TAIL_LINE_COUNT:]

    errors: list[str] = []
    i = 0
    total = len(lines)
    while i < total:
        line = lines[i]
        stripped = line.strip()

        # Kotlin compiler errors (`e: ...`) or javac errors (`File.java:10: error: ...`)
        if stripped.startswith("e: ") or JAVAC_ERROR_RE.match(stripped):
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 5:
                nxt = lines[j]
                if nxt.startswith((" ", "\t")) and nxt.strip():
                    block.append(nxt.rstrip())
                    j += 1
                else:
                    break
            errors.append("\n".join(block))
            i = j
            continue

        # Gradle failure summary block (`FAILURE: ...` / `* What went wrong:` up to `* Try:`)
        if stripped.startswith("FAILURE:") or stripped == "* What went wrong:":
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 25:
                nxt_stripped = lines[j].strip()
                if nxt_stripped.startswith(("* Try:", "* Exception is:", "* Get more help", "BUILD FAILED")):
                    break
                if nxt_stripped:
                    block.append(lines[j].rstrip())
                j += 1
            errors.append("\n".join(block))
            i = j
            continue

        # Spotless format violation listing outside `* What went wrong:`
        if "The following files had format violations:" in stripped:
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 20:
                nxt_stripped = lines[j].strip()
                if not nxt_stripped or nxt_stripped.startswith(("* Try:", "BUILD FAILED")):
                    break
                block.append(lines[j].rstrip())
                j += 1
            errors.append("\n".join(block))
            i = j
            continue

        i += 1

    errors = dedupe_preserve_order(errors)
    if not errors and tail_lines:
        errors.append("\n".join(tail_lines))
    return errors, tail_lines


def extract_web_ui_log_errors(log_text: str) -> tuple[list[str], list[str]]:
    lines = [line.rstrip() for line in log_text.splitlines()]
    non_empty = [line for line in lines if line.strip()]
    tail_lines = non_empty[-TAIL_LINE_COUNT:]

    errors: list[str] = []
    i = 0
    total = len(lines)
    while i < total:
        line = lines[i]
        stripped = line.strip()

        # TypeScript compiler errors (`error TS2300: ...`)
        if TS_ERROR_RE.search(stripped):
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 5:
                nxt = lines[j]
                if nxt.startswith((" ", "\t")) and nxt.strip() and not TS_ERROR_RE.search(nxt):
                    block.append(nxt.rstrip())
                    j += 1
                else:
                    break
            errors.append("\n".join(block))
            i = j
            continue

        # oxlint diagnostic block (`× rule: message` + location line `╭─[file:line:col]`)
        if OXLINT_HEADER_RE.match(line):
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 6:
                nxt_stripped = lines[j].strip()
                if not nxt_stripped:
                    j += 1
                    break
                if OXLINT_HEADER_RE.match(lines[j]):
                    break
                if OXLINT_LOC_RE.match(lines[j]) or nxt_stripped.startswith("help:"):
                    block.append(nxt_stripped)
                j += 1
            errors.append("\n".join(block))
            i = j
            continue

        if OXLINT_SUMMARY_RE.search(stripped):
            errors.append(stripped)
            i += 1
            continue

        # oxfmt format check summary and preceding unformatted file list
        if OXFMT_SUMMARY_RE.search(stripped):
            block: list[str] = []
            # Look back a few lines for listed file paths
            k = i - 1
            preceding: list[str] = []
            while k >= 0 and len(preceding) < 10:
                prev = lines[k].strip()
                if not prev or prev.startswith(("Checking formatting", ">", "$")):
                    break
                preceding.append(prev)
                k -= 1
            if preceding:
                block.extend(reversed(preceding))
            block.append(stripped)
            errors.append("\n".join(block))
            i += 1
            continue

        # Vite / React Router / Rollup / esbuild / Node build errors
        if WEB_BUILD_ERROR_RE.search(stripped):
            block = [stripped]
            j = i + 1
            while j < total and len(block) < 5:
                nxt = lines[j]
                nxt_stripped = nxt.strip()
                if not nxt_stripped:
                    break
                if nxt.startswith((" ", "\t")) or nxt_stripped.startswith(("file:", "at ", "Caused by:")):
                    block.append(nxt.rstrip())
                    j += 1
                else:
                    break
            errors.append("\n".join(block))
            i = j
            continue

        i += 1

    errors = dedupe_preserve_order(errors)
    if not errors and tail_lines:
        errors.append("\n".join(tail_lines))
    return errors, tail_lines


def handle_android(log_path: Path, test_results_root: Path) -> None:
    junit_failures = collect_junit_failures(test_results_root)
    if junit_failures:
        for failure in junit_failures[:MAX_ANNOTATIONS]:
            emit_error_annotation(failure["title"], failure["annotation"])

        md_lines = [f"## Android Unit Test Failures ({len(junit_failures)})", ""]
        if len(junit_failures) > MAX_ANNOTATIONS:
            md_lines.append(
                f"> Showing first {MAX_ANNOTATIONS} failures as Check Run Annotations; "
                f"full list ({len(junit_failures)} total) is below."
            )
            md_lines.append("")

        for idx, failure in enumerate(junit_failures, start=1):
            md_lines.append(f"### {idx}. `{failure['title']}`")
            meta_parts = [f"Type: `{failure['kind']}`"]
            if failure["type"]:
                meta_parts.append(f"Exception: `{failure['type']}`")
            meta_parts.append(f"Report: `{failure['source']}`")
            md_lines.append("- " + " | ".join(meta_parts))
            if failure["message"]:
                md_lines.append(f"- Message: `{failure['message']}`")
            md_lines.append("")
            md_lines.append(markdown_code_block(failure["body"]))
            md_lines.append("")

        append_step_summary("\n".join(md_lines))
        return

    log_text = read_log_text(log_path)
    if not log_text.strip():
        msg = f"Android CI failed, but no JUnit XML failures were found and log file `{log_path}` is missing or empty."
        emit_error_annotation("Gradle Build/Check Failed", msg)
        append_step_summary(f"## Android Build / Check Failure Summary\n\n{msg}\n")
        return

    errors, tail_lines = extract_android_log_errors(log_text)
    for err in errors[:MAX_ANNOTATIONS]:
        emit_error_annotation("Gradle Build/Check Failed", err)

    md_lines = [
        "## Android Build / Check Failure Summary",
        "",
        f"No JUnit XML test failures were detected. Extracted {len(errors)} key error block(s) from `{log_path}`:",
        "",
    ]
    for idx, err in enumerate(errors, start=1):
        md_lines.append(f"### {idx}. Error")
        md_lines.append(markdown_code_block(err))
        md_lines.append("")

    if tail_lines and (len(errors) > 1 or "\n".join(tail_lines) != errors[0]):
        md_lines.append("<details>")
        md_lines.append(f"<summary>Last {len(tail_lines)} non-empty log lines</summary>")
        md_lines.append("")
        md_lines.append(markdown_code_block("\n".join(tail_lines)))
        md_lines.append("")
        md_lines.append("</details>")
        md_lines.append("")

    append_step_summary("\n".join(md_lines))


def handle_web_ui(log_path: Path) -> None:
    log_text = read_log_text(log_path)
    if not log_text.strip():
        msg = f"Web UI CI failed, but log file `{log_path}` is missing or empty."
        emit_error_annotation("Web UI Check Failed", msg)
        append_step_summary(f"## Web UI Check Failure Summary\n\n{msg}\n")
        return

    errors, tail_lines = extract_web_ui_log_errors(log_text)
    for err in errors[:MAX_ANNOTATIONS]:
        emit_error_annotation("Web UI Check Failed", err)

    md_lines = [
        "## Web UI Check Failure Summary",
        "",
        f"Extracted {len(errors)} key error block(s) from `{log_path}`:",
        "",
    ]
    for idx, err in enumerate(errors, start=1):
        md_lines.append(f"### {idx}. Error")
        md_lines.append(markdown_code_block(err))
        md_lines.append("")

    if tail_lines and (len(errors) > 1 or "\n".join(tail_lines) != errors[0]):
        md_lines.append("<details>")
        md_lines.append(f"<summary>Last {len(tail_lines)} non-empty log lines</summary>")
        md_lines.append("")
        md_lines.append(markdown_code_block("\n".join(tail_lines)))
        md_lines.append("")
        md_lines.append("</details>")
        md_lines.append("")

    append_step_summary("\n".join(md_lines))


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Publish CI failure annotations and GitHub Step Summary."
    )
    subparsers = parser.add_subparsers(dest="mode", required=True)

    android_parser = subparsers.add_parser("android", help="Parse Android JUnit XML / Gradle logs")
    android_parser.add_argument(
        "--log",
        type=Path,
        default=Path("/tmp/android-ci.log"),
        help="Path to Android CI log file",
    )
    android_parser.add_argument(
        "--test-results-root",
        type=Path,
        default=Path("."),
        help="Root directory to scan for **/build/test-results/**/*.xml",
    )

    web_parser = subparsers.add_parser("web-ui", help="Parse Web UI check logs")
    web_parser.add_argument(
        "--log",
        type=Path,
        default=Path("/tmp/web-ui-ci.log"),
        help="Path to Web UI CI log file",
    )

    args = parser.parse_args()
    if args.mode == "android":
        handle_android(args.log, args.test_results_root)
    elif args.mode == "web-ui":
        handle_web_ui(args.log)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
