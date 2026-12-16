#!/usr/bin/env python3
"""Version arithmetic for the release pipeline.

The last ``v*`` tag is the base, not the POM: ``main`` carries a ``-SNAPSHOT``
development version that is never published by itself, so the bump input moves
the number that was actually released.

    release  ""    1.0.0-SNAPSHOT  patch  ->  1.0.0    (no tag yet: the first release)
    release  1.0.0 1.0.1-SNAPSHOT  patch  ->  1.0.1
    release  1.0.0 1.0.1-SNAPSHOT  minor  ->  1.1.0
    release  1.4.2 1.4.3-SNAPSHOT  major  ->  2.0.0
    snapshot 1.1.0                        ->  1.1.1-SNAPSHOT
    beta     1.0.0 minor 0              ->  1.1.0-beta.1
    beta     1.0.0 minor 1              ->  1.1.0-beta.2
    beta     ""    minor 0              ->  0.1.0-beta.1  (no stable tag yet: base 0.0.0)

Printing only, no file writes: the workflow applies the result with
``mvn versions:set`` so every module and the parent reference move together.

Exit codes: 0 on success, 2 on a bad argument combination (the message goes to
stderr), so a mistyped dispatch fails before anything is built.
"""
from __future__ import annotations

import sys
from typing import NoReturn

BUMPS = ("major", "minor", "patch")


def _die(message: str) -> NoReturn:
    print(message, file=sys.stderr)
    raise SystemExit(2)


def _parts(version: str) -> list[int]:
    """``1.2.3`` / ``1.2`` / ``1`` -> exactly three integers, lower parts as 0."""
    base = version.strip().split("-", 1)[0]
    if not base:
        _die("no version to parse")
    nums: list[int] = []
    for part in base.split("."):
        if not part.isdigit():
            _die(f"not a numeric version: {version!r}")
        nums.append(int(part))
    while len(nums) < 3:
        nums.append(0)
    return nums[:3]


def _bumped(last_tag: str, bump: str) -> str:
    """Move a released version by ``bump``; the caller handles the no-tag case."""
    if bump not in BUMPS:
        _die(f"unknown bump type: {bump} (expected one of {', '.join(BUMPS)})")
    major, minor, patch = _parts(last_tag)
    if bump == "major":
        return f"{major + 1}.0.0"
    if bump == "minor":
        return f"{major}.{minor + 1}.0"
    return f"{major}.{minor}.{patch + 1}"


def release_version(last_tag: str, pom_version: str, bump: str) -> str:
    """The version this dispatch publishes.

    * no tag yet — the POM's own base version is the first release; there is no
      released number for ``bump`` to move (patch/minor/major all mean "ship
      what main already declares");
    * otherwise the tag is moved, so the result is independent of whatever
      development number ``main`` happens to carry.
    """
    if bump not in BUMPS:
        _die(f"unknown bump type: {bump} (expected one of {', '.join(BUMPS)})")

    tag = last_tag.strip()
    if not tag:
        return pom_version.strip().removesuffix("-SNAPSHOT")

    return _bumped(tag, bump)


def beta_version(last_stable_tag: str, bump: str, existing_count: int) -> str:
    """The pre-release version for a feature-branch beta dispatch.

    The base is the next stable version the bump would produce (from 0.0.0 when no
    stable tag exists yet), suffixed with ``-beta.<n>`` where ``n`` counts the betas
    already cut for that base. Beta versions never feed stable versioning: callers
    must derive ``last_stable_tag`` excluding ``*-beta.*`` tags.
    """
    if bump not in BUMPS:
        _die(f"unknown bump type: {bump} (expected one of {', '.join(BUMPS)})")
    if existing_count < 0:
        _die(f"beta count cannot be negative: {existing_count}")
    tag = last_stable_tag.strip()
    base = _bumped(tag, bump) if tag else _bumped("0.0.0", bump)
    return f"{base}-beta.{existing_count + 1}"


def next_snapshot(released: str) -> str:
    """The development version to leave on the branch after publishing."""
    major, minor, patch = _parts(released)
    return f"{major}.{minor}.{patch + 1}-SNAPSHOT"


def main(argv: list[str]) -> int:
    if len(argv) == 5 and argv[1] == "release":
        print(release_version(argv[2], argv[3], argv[4].strip().lower()))
        return 0
    if len(argv) == 5 and argv[1] == "beta":
        try:
            count = int(argv[4])
        except ValueError:
            _die(f"beta count is not an integer: {argv[4]!r}")
        print(beta_version(argv[2], argv[3].strip().lower(), count))
        return 0
    if len(argv) == 3 and argv[1] == "snapshot":
        print(next_snapshot(argv[2]))
        return 0
    print(__doc__.strip(), file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
