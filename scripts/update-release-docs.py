#!/usr/bin/env python3
"""Update CHANGELOG.md, docs, and homepage references for a new stable release.

Usage:
    scripts/update-release-docs.py <version> [--central-published] [--dry-run] [--date YYYY-MM-DD]

Maven Central may lag GitHub Releases: pass --central-published (or set CENTRAL_ENABLED=true)
only when the release actually published to Maven Central.
"""

from __future__ import annotations

import argparse
import datetime
import os
import re
import sys
from pathlib import Path

CENTRAL_SNIPPET_RE = re.compile(
    r"(<groupId>io\.github\.rohithv16</groupId>\s*"
    r"<artifactId>aem-job-manager\.(?:all|core)</artifactId>\s*"
    r"<version>)[^<]+(</version>)"
)
CENTRAL_SNIPPET_FILES = (
    "README.md",
    "docs/reference/library-consumers.md",
    "docs/getting-started/install.md",
    "site/src/pages/index.astro",
)
RELEASE_DOCS_RE = re.compile(
    r"`\d+\.\d+\.\d+` is (?:the current tagged release(?: \(\d{4}-\d{2}-\d{2}\))?|tagged)"
)
CENTRAL_DOCS_RE = re.compile(
    r"`\d+\.\d+\.\d+` is the latest Maven Central release"
)
RELEASE_POINTER_FILES = (
    "docs/architecture/modules.md",
    "docs/reference/library-consumers.md",
)
INSTALL_SCRIPT_EXAMPLE_RE = re.compile(r"`-v \d+\.\d+\.\d+` / `-v v\d+\.\d+\.\d+`")
PINNED_SCRIPT_URL_RE = re.compile(
    r"(raw\.githubusercontent\.com/RohithV16/aem-job-manager/)v\d+\.\d+\.\d+"
    r"(/scripts/install-job-manager-package\.sh)",
    re.IGNORECASE,
)
PINNED_SCRIPT_URL_FILES = (
    "README.md",
    "docs/getting-started/install.md",
    "site/src/pages/index.astro",
)
SITE_PIN_EXAMPLE_RE = re.compile(r"(pin with <code>-v )\d+\.\d+\.\d+(</code>)")
SITE_CENTRAL_LABEL_RE = re.compile(
    r"(<b>Option 1 — Cloud Manager dependency</b><span>Maven Central · )"
    r"\d+\.\d+\.\d+(</span>)"
)
SITE_CENTRAL_COPY_RE = re.compile(r"(latest Maven Central release \()\d+\.\d+\.\d+(\))")


def write_or_skip(path: Path, text: str, dry_run: bool) -> None:
    if dry_run:
        print(f"[dry-run] would update {path}")
    else:
        path.write_text(text)


def update_release_docs(
    version: str,
    *,
    central_published: bool = False,
    dry_run: bool = False,
    today: str | None = None,
    root: Path | None = None,
) -> None:
    version = version.lstrip("v")
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise SystemExit(f"expected X.Y.Z version, got {version!r}")

    today = today or datetime.datetime.now(datetime.timezone.utc).date().isoformat()
    base = root or Path(".")

    if central_published:
        for name in CENTRAL_SNIPPET_FILES:
            path = base / name
            text = path.read_text()
            text, count = CENTRAL_SNIPPET_RE.subn(rf"\g<1>{version}\g<2>", text)
            if count == 0:
                raise SystemExit(
                    f"missing dependency snippet in {name} (central={count})"
                )
            write_or_skip(path, text, dry_run)

    changelog = base / "CHANGELOG.md"
    text = changelog.read_text()
    heading = f"## {version} — {today}"
    unreleased = re.search(
        r"(^## Unreleased\s*$)(.*?)(?=(?:^## )|\Z)",
        text,
        flags=re.MULTILINE | re.DOTALL,
)
    if unreleased is None:
        raise SystemExit("CHANGELOG.md has no ## Unreleased heading to cut")
    body = unreleased.group(2).strip()
    if not body:
        body = "_No unreleased changes yet._"
    text = text[:unreleased.start()] + f"## Unreleased\n\n_No unreleased changes yet._\n\n{heading}\n\n{body}\n\n" + text[unreleased.end():]
    write_or_skip(changelog, text, dry_run)

    for name in RELEASE_POINTER_FILES:
        path = base / name
        text = path.read_text()
        replacement = (
            f"`{version}` is the current tagged release ({today})"
            if name.endswith("modules.md")
            else f"`{version}` is the current tagged release"
        )
        text, count = RELEASE_DOCS_RE.subn(replacement, text)
        if count == 0:
            raise SystemExit(f"missing current tagged release reference in {name}")
        if central_published:
            text, count = CENTRAL_DOCS_RE.subn(
                f"`{version}` is the latest Maven Central release", text
            )
            if count == 0:
                raise SystemExit(
                    f"missing latest Maven Central release reference in {name}"
                )
        write_or_skip(path, text, dry_run)

    readme = base / "README.md"
    text = readme.read_text()
    text, count = INSTALL_SCRIPT_EXAMPLE_RE.subn(
        f"`-v {version}` / `-v v{version}`",
        text,
    )
    if count == 0:
        raise SystemExit("missing install-script version example in README.md")
    write_or_skip(readme, text, dry_run)

    for name in PINNED_SCRIPT_URL_FILES:
        path = base / name
        text = path.read_text()
        text, count = PINNED_SCRIPT_URL_RE.subn(rf"\g<1>v{version}\g<2>", text)
        if count == 0:
            raise SystemExit(f"missing pinned install-script URL in {name}")
        write_or_skip(path, text, dry_run)

    site_index = base / "site/src/pages/index.astro"
    text = site_index.read_text()
    text, count = SITE_PIN_EXAMPLE_RE.subn(rf"\g<1>{version}\g<2>", text)
    if count == 0:
        raise SystemExit("missing pinned -v example in site/src/pages/index.astro")
    if central_published:
        text, count = SITE_CENTRAL_LABEL_RE.subn(rf"\g<1>{version}\g<2>", text)
        if count == 0:
            raise SystemExit("missing Maven Central label in site/src/pages/index.astro")
        text, count = SITE_CENTRAL_COPY_RE.subn(rf"\g<1>{version}\g<2>", text)
        if count == 0:
            raise SystemExit("missing Maven Central release copy in site/src/pages/index.astro")
    write_or_skip(site_index, text, dry_run)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", help="Release version (X.Y.Z or vX.Y.Z)")
    parser.add_argument(
        "--central-published",
        action="store_true",
        default=os.environ.get("CENTRAL_ENABLED") == "true",
        help="Also advance Maven Central snippets and latest-Central notes.",
    )
    parser.add_argument(
        "--dry-run",
        action="store_true",
        help="Verify all patterns match without writing files.",
    )
    parser.add_argument(
        "--date",
        default=None,
        help="Override ISO release date (YYYY-MM-DD, defaults to UTC today).",
    )
    args = parser.parse_args(argv)
    update_release_docs(
        args.version,
        central_published=args.central_published,
        dry_run=args.dry_run,
        today=args.date,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
