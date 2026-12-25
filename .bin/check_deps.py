#!/usr/bin/env python3
"""
Melodist 依赖更新检查与同步工具。
支持 Maven Central、Google Maven、Gradle Plugin Portal、Gradle Wrapper 与 Android NDK。
"""

import argparse
import json
import re
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent.parent
TOML_PATH = PROJECT_ROOT / "gradle" / "libs.versions.toml"
WRAPPER_PROPS_PATH = PROJECT_ROOT / "gradle" / "wrapper" / "gradle-wrapper.properties"
ANDROID_REPO_URL = "https://dl.google.com/android/repository/repository2-3.xml"
MAX_WORKERS = 8

_PRERELEASE_RANK = {
    "snapshot": 0,
    "nightly": 0,
    "dev": 1,
    "alpha": 2,
    "a": 2,
    "beta": 3,
    "b": 3,
    "m": 4,
    "milestone": 4,
    "rc": 5,
    "cr": 5,
    "final": 6,
    "release": 6,
    "ga": 6,
}

_VERSION_RE = re.compile(r"^(\d+(?:\.\d+)*)(?:[-._+]?([A-Za-z0-9._-]+))?$")
_TOKEN_RE = re.compile(r"(\d+|[A-Za-z]+)")
_NDK_PATH_RE = re.compile(r"^ndk;(\d+\.\d+\.\d+)$")

DEPENDENCY_MAP = {
    "agp": [
        (
            "https://dl.google.com/android/maven2/com/android/tools/build/gradle/maven-metadata.xml",
            "google",
        )
    ],
    "kotlin": [
        (
            "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-gradle-plugin/maven-metadata.xml",
            "central",
        )
    ],
    "kotlinx-coroutines": [
        (
            "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/maven-metadata.xml",
            "central",
        )
    ],
    "kotlinx-serialization": [
        (
            "https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-serialization-json/maven-metadata.xml",
            "central",
        )
    ],
    "okhttp": [
        (
            "https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp/maven-metadata.xml",
            "central",
        )
    ],
    "media3": [
        (
            "https://dl.google.com/android/maven2/androidx/media3/media3-exoplayer/maven-metadata.xml",
            "google",
        )
    ],
    "coil": [
        (
            "https://repo1.maven.org/maven2/io/coil-kt/coil3/coil/maven-metadata.xml",
            "central",
        )
    ],
    "junit": [
        (
            "https://repo1.maven.org/maven2/org/junit/jupiter/junit-jupiter/maven-metadata.xml",
            "central",
        )
    ],
    "androidx-core-ktx": [
        (
            "https://dl.google.com/android/maven2/androidx/core/core-ktx/maven-metadata.xml",
            "google",
        )
    ],
    "androidx-lifecycle": [
        (
            "https://dl.google.com/android/maven2/androidx/lifecycle/lifecycle-runtime-ktx/maven-metadata.xml",
            "google",
        )
    ],
    "androidx-activity-compose": [
        (
            "https://dl.google.com/android/maven2/androidx/activity/activity-compose/maven-metadata.xml",
            "google",
        )
    ],
    "tv-material": [
        (
            "https://dl.google.com/android/maven2/androidx/tv/tv-material/maven-metadata.xml",
            "google",
        )
    ],
    "compose-bom": [
        (
            "https://dl.google.com/android/maven2/androidx/compose/compose-bom/maven-metadata.xml",
            "google",
        )
    ],
    "androidx-palette": [
        (
            "https://dl.google.com/android/maven2/androidx/palette/palette-ktx/maven-metadata.xml",
            "google",
        )
    ],
    "detekt": [
        (
            "https://repo1.maven.org/maven2/io/gitlab/arturbosch/detekt/detekt-gradle-plugin/maven-metadata.xml",
            "central",
        )
    ],
    "detekt-rules-compose": [
        (
            "https://repo1.maven.org/maven2/io/nlopez/compose/rules/detekt/maven-metadata.xml",
            "central",
        )
    ],
    "ktlint": [
        (
            "https://plugins.gradle.org/m2/org/jlleitschuh/gradle/ktlint/org.jlleitschuh.gradle.ktlint.gradle.plugin/maven-metadata.xml",
            "gradle",
        )
    ],
    "java-websocket": [
        (
            "https://repo1.maven.org/maven2/org/java-websocket/Java-WebSocket/maven-metadata.xml",
            "central",
        )
    ],
    "zxing": [
        (
            "https://repo1.maven.org/maven2/com/google/zxing/core/maven-metadata.xml",
            "central",
        )
    ],
    "camerax": [
        (
            "https://dl.google.com/android/maven2/androidx/camera/camera-core/maven-metadata.xml",
            "google",
        )
    ],
    "leakcanary": [
        (
            "https://repo1.maven.org/maven2/com/squareup/leakcanary/leakcanary-android/maven-metadata.xml",
            "central",
        )
    ],
    "baselineprofile": [
        (
            "https://dl.google.com/android/maven2/androidx/baselineprofile/androidx.baselineprofile.gradle.plugin/maven-metadata.xml",
            "google",
        )
    ],
    "benchmark": [
        (
            "https://dl.google.com/android/maven2/androidx/benchmark/benchmark-macro-junit4/maven-metadata.xml",
            "google",
        )
    ],
    "profileinstaller": [
        (
            "https://dl.google.com/android/maven2/androidx/profileinstaller/profileinstaller/maven-metadata.xml",
            "google",
        )
    ],
    "uiautomator": [
        (
            "https://dl.google.com/android/maven2/androidx/test/uiautomator/uiautomator/maven-metadata.xml",
            "google",
        )
    ],
    "androidx-test-ext": [
        (
            "https://dl.google.com/android/maven2/androidx/test/ext/junit/maven-metadata.xml",
            "google",
        )
    ],
    "androidx-test-runner": [
        (
            "https://dl.google.com/android/maven2/androidx/test/runner/maven-metadata.xml",
            "google",
        )
    ],
    "shizuku": [
        (
            "https://repo1.maven.org/maven2/dev/rikka/shizuku/api/maven-metadata.xml",
            "central",
        )
    ],
    "hiddenapibypass": [
        (
            "https://repo1.maven.org/maven2/org/lsposed/hiddenapibypass/hiddenapibypass/maven-metadata.xml",
            "central",
        )
    ],
}


def parse_version(raw):
    """
    Parse Maven, Gradle, CalVer, and NDK versions using stdlib only.
    Returns (sort_key, is_prerelease) supporting -M1, -milestone-3, -alpha-9, -Beta1, -rc02, etc.
    """
    s = raw.strip()
    m = _VERSION_RE.match(s)
    if not m:
        raise ValueError(f"Unrecognized version format: {raw!r}")

    core_parts = [int(p) for p in m.group(1).split(".")]
    while len(core_parts) > 1 and core_parts[-1] == 0:
        core_parts.pop()
    core = tuple(core_parts)

    suffix = m.group(2)
    if not suffix:
        return (core, 6, ()), False

    raw_tokens = _TOKEN_RE.findall(suffix)
    if not raw_tokens:
        return (core, 6, ()), False

    first = raw_tokens[0].lower()
    if first in _PRERELEASE_RANK:
        stage_rank = _PRERELEASE_RANK[first]
        rest = raw_tokens[1:]
    else:
        stage_rank = 6
        rest = raw_tokens

    # Numeric tuples use (0, int) and text tokens use (1, str) to avoid str/int comparison errors.
    norm_tokens = tuple(
        (0, int(tok)) if tok.isdigit() else (1, tok.lower()) for tok in rest
    )
    if stage_rank == 6 and not first.isdigit() and first not in ("final", "release", "ga"):
        # Unknown qualifier (e.g. "jre", "android", "b01") keeps original lexical tail.
        norm_tokens = ((1, first),) + norm_tokens

    is_pre = stage_rank < 6
    return (core, stage_rank, norm_tokens), is_pre


def compare_key(raw):
    return parse_version(raw)[0]


def is_prerelease(raw):
    return parse_version(raw)[1]


def parse_toml_versions():
    versions = {}
    with open(TOML_PATH, "r", encoding="utf-8") as f:
        in_versions = False
        for line in f:
            stripped = line.strip()
            if stripped.startswith("[versions]"):
                in_versions = True
                continue
            if stripped.startswith("[") and in_versions:
                break
            if in_versions and "=" in stripped and not stripped.startswith("#"):
                k, v = stripped.split("=", 1)
                versions[k.strip()] = v.strip().strip('"').strip("'")
    return versions


def fetch_versions(url):
    req = urllib.request.Request(url, headers={"User-Agent": "Mozilla/5.0"})
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            root = ET.fromstring(resp.read())
            raw_versions = [v.text for v in root.findall(".//version") if v.text]
            parsed = []
            for rv in raw_versions:
                try:
                    parsed.append((compare_key(rv), rv))
                except ValueError as e:
                    print(f"  [warn] skipped unparseable version {rv!r} from {url}: {e}", file=sys.stderr)
            parsed.sort(key=lambda x: x[0])
            return [x[1] for x in parsed]
    except Exception as e:
        print(f"  [warn] failed to fetch {url}: {e}", file=sys.stderr)
        return []


def fetch_versions_for(key):
    for url, _ in DEPENDENCY_MAP[key]:
        vers = fetch_versions(url)
        if vers:
            return vers
    return []


def check_android_ndk(current_version):
    """
    Query Google's official Android SDK repository XML (sdkmanager upstream) for NDK releases.
    Distinguishes stable (channel-0 / stable) from preview channels (beta/dev/canary).
    """
    if not current_version:
        return None
    try:
        req = urllib.request.Request(ANDROID_REPO_URL, headers={"User-Agent": "Mozilla/5.0"})
        with urllib.request.urlopen(req, timeout=20) as resp:
            root = ET.fromstring(resp.read())

        channels = {
            ch.attrib["id"]: (ch.text or "").strip().lower()
            for ch in root.findall(".//channel")
            if ch.attrib.get("id")
        }

        channel_rank = {"stable": 0, "beta": 1, "dev": 2, "canary": 3, "unknown": 9}
        entries = {}
        for pkg in root.findall(".//remotePackage"):
            m = _NDK_PATH_RE.match(pkg.attrib.get("path", ""))
            if not m:
                continue
            ver = m.group(1)
            ch_el = pkg.find("channelRef")
            ch_name = channels.get(ch_el.attrib.get("ref", ""), "unknown") if ch_el is not None else "unknown"
            # Prefer the most stable channel if a version appears in multiple entries.
            prev_ch = entries.get(ver)
            if prev_ch is None or channel_rank.get(ch_name, 9) < channel_rank.get(prev_ch, 9):
                entries[ver] = ch_name

        if not entries:
            return current_version, "Not Found", "Not Found", "Query Failed", None

        all_sorted = sorted(entries.items(), key=lambda item: compare_key(item[0]))
        stable_sorted = [item for item in all_sorted if item[1] == "stable"]

        latest_all, latest_all_ch = all_sorted[-1]
        latest_stable = stable_sorted[-1][0] if stable_sorted else "-"

        curr_key = compare_key(current_version)
        latest_key = compare_key(latest_all)

        if current_version == latest_all:
            status = "Latest"
        elif latest_key > curr_key:
            suffix = f" ({latest_all_ch})" if latest_all_ch and latest_all_ch != "stable" else ""
            status = f"Update Available -> {latest_all}{suffix}"
        else:
            status = "Up-to-date"

        return current_version, latest_stable, latest_all, status, latest_all_ch
    except Exception as e:
        print(f"  [warn] failed to fetch Android NDK metadata: {e}", file=sys.stderr)
        return current_version, "Query Failed", "Query Failed", "Query Failed", None


def check_gradle_wrapper():
    current_version = None
    if WRAPPER_PROPS_PATH.exists():
        with open(WRAPPER_PROPS_PATH, "r", encoding="utf-8") as f:
            for line in f:
                if line.startswith("distributionUrl"):
                    m = re.search(r"gradle-([0-9A-Za-z._-]+)-(?:bin|all)\.zip", line)
                    if m:
                        current_version = m.group(1)
                    break
    if not current_version:
        return None

    try:
        req = urllib.request.Request(
            "https://services.gradle.org/versions/all",
            headers={"User-Agent": "Mozilla/5.0"},
        )
        with urllib.request.urlopen(req, timeout=20) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            releases = [
                v
                for v in data
                if not v.get("snapshot") and not v.get("nightly") and not v.get("broken")
            ]
            stables = [
                v["version"]
                for v in releases
                if not v.get("rcFor") and not v.get("milestoneFor") and "milestone" not in v["version"]
            ]

            parsed_stables = []
            for v in stables:
                try:
                    parsed_stables.append((compare_key(v), v))
                except ValueError as e:
                    print(f"  [warn] skipped Gradle stable {v!r}: {e}", file=sys.stderr)
            parsed_stables.sort(key=lambda x: x[0])
            latest_stable = parsed_stables[-1][1] if parsed_stables else current_version

            parsed_all = []
            for v in releases:
                try:
                    parsed_all.append((compare_key(v["version"]), v["version"]))
                except ValueError as e:
                    print(f"  [warn] skipped Gradle release {v['version']!r}: {e}", file=sys.stderr)
            parsed_all.sort(key=lambda x: x[0])
            latest_all = parsed_all[-1][1] if parsed_all else current_version

            curr_key = compare_key(current_version)
            latest_key = compare_key(latest_all)

            if current_version == latest_all:
                status = "Latest"
            elif latest_key > curr_key:
                status = f"Update Available -> {latest_all}"
            else:
                status = "Up-to-date"

            return current_version, latest_stable, latest_all, status
    except Exception as e:
        print(f"  [warn] failed to fetch Gradle wrapper metadata: {e}", file=sys.stderr)
        return current_version, "Query Failed", "Query Failed", "Query Failed"


def main():
    parser = argparse.ArgumentParser(
        description="Check and update Gradle version catalog dependencies, wrapper, and Android NDK."
    )
    parser.add_argument(
        "--update",
        action="store_true",
        help="Automatically write latest versions into libs.versions.toml and update wrapper (excludes ndk unless --include-ndk is passed)",
    )
    parser.add_argument(
        "--include-ndk",
        action="store_true",
        help="Also update the ndk version key in libs.versions.toml when using --update",
    )
    args = parser.parse_args()

    current_versions = parse_toml_versions()
    results = []
    updates = {}
    ndk_current = current_versions.get("ndk")

    mapped = {k: v for k, v in current_versions.items() if k in DEPENDENCY_MAP}
    unmapped = {
        k: v
        for k, v in current_versions.items()
        if k not in DEPENDENCY_MAP and k != "ndk"
    }

    extra_tasks = ["wrapper"] + (["ndk"] if ndk_current else [])
    print(
        f"Querying {len(mapped)} dependencies, {', '.join(extra_tasks)} with {MAX_WORKERS} workers...",
        file=sys.stderr,
    )

    fetched = {}
    with ThreadPoolExecutor(max_workers=MAX_WORKERS) as pool:
        futures = {pool.submit(fetch_versions_for, key): key for key in mapped}
        wrapper_future = pool.submit(check_gradle_wrapper)
        ndk_future = pool.submit(check_android_ndk, ndk_current) if ndk_current else None

        done = 0
        for fut in as_completed(futures):
            key = futures[fut]
            done += 1
            try:
                fetched[key] = fut.result()
            except Exception as e:
                print(f"  [warn] {key} query failed: {e}", file=sys.stderr)
                fetched[key] = []
            print(f"  [{done}/{len(mapped)}] {key}", file=sys.stderr)

        try:
            wrapper_info = wrapper_future.result()
        except Exception as e:
            print(f"  [warn] wrapper query failed: {e}", file=sys.stderr)
            wrapper_info = None

        ndk_info = None
        if ndk_future is not None:
            try:
                ndk_info = ndk_future.result()
            except Exception as e:
                print(f"  [warn] ndk query failed: {e}", file=sys.stderr)

    wrapper_update = None
    if wrapper_info:
        w_curr, w_stable, w_latest, w_status = wrapper_info
        if "Update Available" in w_status:
            wrapper_update = w_latest
        results.append(("gradle-wrapper", w_curr, w_stable, w_latest, w_status))
    print("  wrapper done", file=sys.stderr)
    if ndk_current:
        print("  ndk done", file=sys.stderr)

    ndk_update = None
    if ndk_info:
        n_curr, n_stable, n_latest, n_status, _ = ndk_info
        if "Update Available" in n_status:
            ndk_update = n_latest

    for key, curr in current_versions.items():
        if key == "ndk":
            if ndk_info:
                n_curr, n_stable, n_latest, n_status, _ = ndk_info
                results.append(("ndk", n_curr, n_stable, n_latest, n_status))
            else:
                results.append((key, curr, "-", "-", "Not Mapped"))
            continue

        if key in unmapped:
            results.append((key, curr, "-", "-", "Not Mapped"))
            continue

        vers = fetched.get(key, [])
        if not vers:
            results.append((key, curr, "Not Found", "Not Found", "Query Failed"))
            continue

        parsed = [(compare_key(v), v) for v in vers]
        parsed.sort(key=lambda x: x[0])

        stable = [v for _, v in parsed if not is_prerelease(v)]
        latest_all = parsed[-1][1]
        latest_stable = stable[-1] if stable else "-"

        curr_key = compare_key(curr)
        latest_key = compare_key(latest_all)

        if curr == latest_all:
            status = "Latest"
        elif latest_key > curr_key:
            status = f"Update Available -> {latest_all}"
            updates[key] = latest_all
        else:
            status = "Up-to-date"

        results.append((key, curr, latest_stable, latest_all, status))

    if args.update and args.include_ndk and ndk_update:
        updates["ndk"] = ndk_update

    print(
        f"{'Dependency Key':<26} | {'Current':<16} | {'Latest Stable':<16} | {'Latest Release':<18} | {'Status'}"
    )
    print("=" * 110)
    for key, curr, stable, latest, status in results:
        flag = " *" if "Update Available" in status else "  "
        print(f"{flag}{key:<24} | {curr:<16} | {stable:<16} | {latest:<18} | {status}")

    if ndk_update and not (args.update and args.include_ndk):
        print(
            f'\nNote: NDK {ndk_update} is available (not auto-updated without --include-ndk). '
            f'Install locally via: sdkmanager "ndk;{ndk_update}"'
        )

    if args.update and updates:
        print(f"\nApplying {len(updates)} update(s) to {TOML_PATH}...")
        with open(TOML_PATH, "r", encoding="utf-8") as f:
            lines = f.readlines()

        new_lines = []
        in_versions = False
        for line in lines:
            if line.strip().startswith("[versions]"):
                in_versions = True
                new_lines.append(line)
                continue
            if line.strip().startswith("[") and in_versions:
                in_versions = False
            if in_versions and "=" in line and not line.strip().startswith("#"):
                k, _ = line.split("=", 1)
                k = k.strip()
                if k in updates:
                    new_lines.append(f'{k} = "{updates[k]}"\n')
                    continue
            new_lines.append(line)

        with open(TOML_PATH, "w", encoding="utf-8") as f:
            f.writelines(new_lines)
        print("Updated gradle/libs.versions.toml successfully.")

    if args.update and wrapper_update:
        print(f"\nUpdating Gradle Wrapper to {wrapper_update}...")
        gradlew = PROJECT_ROOT / "gradlew"
        if gradlew.exists():
            subprocess.run(
                [str(gradlew), "wrapper", "--gradle-version", wrapper_update],
                cwd=PROJECT_ROOT,
                check=True,
            )
            print(f"Updated Gradle Wrapper to {wrapper_update} successfully.")


if __name__ == "__main__":
    main()
