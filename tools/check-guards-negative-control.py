#!/usr/bin/env python3
# Recopié de Read Files Tech (`gitubpatrice/READ-FILES-TECH`, commit `3f474a8`,
# `tools/check-guards-negative-control.py`), le 2026-12-08 (D-016). Adapté : paquet `com.pdftech.pdf_tech` ; manifeste
# sain de cette étape (une seule permission, MainActivity et ProfileInstallReceiver, ni tuiles, ni `<queries>`, ni
# WebView) ; FileProvider prouvé dans ses DEUX états — absent tant que FILE_PROVIDER_DECLARED est faux, puis sur une
# copie de la garde où il est vrai ; Syncfusion (et `odml` dans le manifeste) plantés dans le manifeste et le
# classpath (D-017), `project :engine` dans l'arbre des dépendances (D-050) ; APK : codes au-dessus de 15307, langues
# en BCP 47 (`pt-BR`) avec le `pt` des bibliothèques, cas `pt-BR` retiré et sélecteur en `pt` ; cas propres à RFT
# retirés (stockage, installation d'APK, READ_MEDIA_*, CAMERA, tuiles, PDF Tech dans `<queries>`, WebView).
"""NEGATIVE control of the CI guards — the proof that each can go red, and for the right reason.

Why this exists
---------------
A guard that returned 0 whatever happened would be worse than none: it would hand out a false
guarantee on every run. So every failure each guard claims to catch is REPRODUCED here, in a
throwaway directory, and two things are verified:
  - the guard returns 1, not 0;
  - its output names the RIGHT cause. Failing for another reason is a false green in disguise.

A POSITIVE WITNESS opens each series: a healthy input must return 0. Without it, a guard broken into
returning 1 on everything would pass the whole series.

Guards covered:
  - tools/check-manifest-permissions.py  (the "no internet permission" promise)
  - tools/check-manifest-shape.py        (backup off, nothing debuggable, the exported components)
  - tools/check-release-apks.py          (package and versionCode of every release APK)
  - tools/check-test-results.py          (a test run that executed zero tests)
  - tools/check-release-classpath.py     (nothing of Syncfusion, ML Kit, Play services, Firebase, Google's telemetry)

A guard constant that a later phase flips is proved in both states: the FileProvider, absent until
check-manifest-shape.py's FILE_PROVIDER_DECLARED, is checked as it is today against the guard, and as it will be
against a copy of the guard with the constant flipped (in the throwaway directory). Once the guard flips it, the
copy is the guard. The licences of check-release-apks.py (LEGAL_ASSETS) have their case from the day it names them.

Against REAL artefacts, which proves each guard reads what the build produces, not only a fixture:
  --real-manifest PATH         the manifest of a release APK (apkanalyzer): the permission guard
                               passes on it, and fails once INTERNET is injected into a copy; the shape
                               guard (--apk, where resource references are ids) passes on it, and fails
                               once an exported activity, allowBackup, a missing rule or a proprietary
                               component is injected.
  --real-merged-manifest PATH  the merged release manifest: the same, the shape guard as it is.
  --real-classpath PATH        the report of `:app:dependencies --configuration releaseRuntimeClasspath`:
                               the classpath guard passes on it, and fails once ML Kit, Play services
                               deep in the tree, or Syncfusion under a project module, is injected into a copy.

Adapted from App Manager Tech. No dependencies, never touches the repository.

    python3 tools/check-guards-negative-control.py [--real-manifest PATH | --real-merged-manifest PATH | --real-classpath PATH]
"""

from __future__ import annotations

import importlib.util
import os
import re
import shutil
import subprocess
import sys
import tempfile
from collections.abc import Callable

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
MANIFEST_CHECK = os.path.join(HERE, "check-manifest-permissions.py")
SHAPE_CHECK = os.path.join(HERE, "check-manifest-shape.py")
APKS_CHECK = os.path.join(HERE, "check-release-apks.py")
TESTS_CHECK = os.path.join(HERE, "check-test-results.py")
CLASSPATH_CHECK = os.path.join(HERE, "check-release-classpath.py")
VERSION_PROPERTIES = os.path.join(os.path.dirname(HERE), "version.properties")

# The guards print `::error::` annotations and write the job summary under GitHub Actions. The
# failures provoked here are EXPECTED: left in that environment, they would paint red annotations on a
# green run, and the positive witness would write a fake test count into the summary.
GUARD_ENV = {k: v for k, v in os.environ.items() if k not in ("GITHUB_ACTIONS", "GITHUB_STEP_SUMMARY")}

ISOLATED = "com.pdftech.pdf_tech.next"
FLUTTER = "com.pdftech.pdf_tech"
MAIN_ACTIVITY = "com.pdftech.pdf_tech.MainActivity"
# The engine's service as its manifest declares it (docs D-060, decision 9): written here, not read from the guard, so
# that a guard expecting something else fails its positive witness.
ENGINE_SERVICE = "com.pdftech.pdf_tech.engine.service.EngineService"
ENGINE_SERVICE_ELEMENT = (
    f'        <service android:name="{ENGINE_SERVICE}" android:exported="false" android:process=":pdf" />\n'
)


def guard_module(path: str):
    """A guard as a module, for the constants a later phase flips: they shape the healthy fixtures."""
    spec = importlib.util.spec_from_file_location(os.path.basename(path)[:-3].replace("-", "_"), path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


# --- Permission fixtures -------------------------------------------------------------------------


SHARED_STORAGE = "".join(
    f'    <uses-permission android:name="android.permission.{access}_EXTERNAL_STORAGE" android:maxSdkVersion="28" />\n'
    for access in ("READ", "WRITE")
)
ALL_FILES = '    <uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE" />\n'


def manifest(package: str) -> str:
    # The permission written across several lines, the shape the manifest merger produces: the positive
    # witness proves it is still READ.
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    package="{package}">\n'
        '    <uses-permission\n'
        f'        android:name="{package}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />\n'
        f'{SHARED_STORAGE}{ALL_FILES}'
        '    <application android:label="PDF Tech" />\n'
        '</manifest>\n'
    )


MANIFEST_OK = manifest(ISOLATED)


def permission(name: str) -> str:
    return f'    <uses-permission android:name="{name}" />\n'


INTERNET_MULTI_LINE = (
    '    <uses-permission\n'
    '        android:name="android.permission.INTERNET"\n'
    '        android:maxSdkVersion="99" />\n'
)
INTERNET_SDK_23 = '    <uses-permission-sdk-23 android:name="android.permission.INTERNET" />\n'
INTERNET_SDK_M = '    <uses-permission-sdk-m android:name="android.permission.INTERNET" />\n'


def with_before_application(content: str, extra: str) -> str:
    return content.replace("    <application", extra + "    <application", 1)


# --- Shape fixtures ------------------------------------------------------------------------------

FILE_PROVIDER_ELEMENT = (
    f'        <provider android:name="androidx.core.content.FileProvider" android:authorities="{ISOLATED}.fileprovider"\n'
    '            android:exported="false" android:grantUriPermissions="true" />\n'
)
EMOJI_INITIALIZER = '<meta-data android:name="androidx.emoji2.text.EmojiCompatInitializer" android:value="androidx.startup" />'
EMOJI_FONT_QUERY = '        <intent><action android:name="androidx.content.action.LOAD_EMOJI_FONT" /></intent>\n'


def shape_manifest(file_provider: bool) -> str:
    """The healthy merged manifest of this step, with or without the FileProvider of a later phase."""
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
        f'    package="{ISOLATED}">\n'
        '    <application\n'
        '        android:allowBackup="false"\n'
        '        android:fullBackupContent="false"\n'
        '        android:dataExtractionRules="@xml/data_extraction_rules"\n'
        '        android:usesCleartextTraffic="false"\n'
        '        android:localeConfig="@xml/_generated_res_locale_config">\n'
        f'        <activity android:name="{MAIN_ACTIVITY}" android:exported="true" android:taskAffinity="">\n'
        '            <intent-filter><action android:name="android.intent.action.MAIN" /></intent-filter>\n'
        '        </activity>\n'
        '        <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver"\n'
        '            android:exported="true" android:permission="android.permission.DUMP">\n'
        '            <intent-filter><action android:name="androidx.profileinstaller.action.INSTALL_PROFILE" /></intent-filter>\n'
        '        </receiver>\n'
        '        <provider android:name="androidx.startup.InitializationProvider" android:exported="false" />\n'
        f'{ENGINE_SERVICE_ELEMENT}'
        f'{FILE_PROVIDER_ELEMENT if file_provider else ""}'
        '    </application>\n'
        '</manifest>\n'
    )


FILE_PROVIDER_DECLARED = guard_module(SHAPE_CHECK).FILE_PROVIDER_DECLARED
SHAPE_OK = shape_manifest(FILE_PROVIDER_DECLARED)
SHAPE_DECLARED_OK = shape_manifest(True)


def in_application(content: str, extra: str) -> str:
    return content.replace("    </application>", extra + "    </application>", 1)


def in_engine_service(content: str, change: Callable[[str], str]) -> str:
    """[content] with [change] applied to the opening tag of the engine's service alone, wherever its attributes sit
    (the merger and apkanalyzer order them differently). Absent, nothing changes: on a real manifest, mutated()
    refuses the case."""
    match = re.search(r"<service\b[^>]*\b" + re.escape(ENGINE_SERVICE) + r'"[^>]*>', content)
    if match is None:
        return content
    return content[:match.start()] + change(match.group(0)) + content[match.end():]


def engine_service_exported(content: str, value: str | None) -> str:
    """The engine's service with `android:exported` set to [value] (quoted), or without it."""
    def change(tag: str) -> str:
        unsaid = re.sub(r'\s*android:exported="[^"]*"', "", tag, count=1)
        return unsaid if value is None else unsaid.replace("<service", f"<service android:exported={value}", 1)
    return in_engine_service(content, change)


def queries(children: str) -> str:
    return "    <queries>\n" + children + "    </queries>\n"


def with_queries(content: str, children: str) -> str:
    return content.replace("    <application\n", queries(children) + "    <application\n", 1)


EXTRA_EXPORTED_ACTIVITY = '        <activity android:name="com.example.TestActivity" android:exported="true" />\n'
IMPLICITLY_EXPORTED = (
    '        <activity android:name="com.example.Implicit">\n'
    '            <intent-filter><action android:name="android.intent.action.VIEW" /></intent-filter>\n'
    '        </activity>\n'
)
EXPORTED_PROVIDER = '        <provider android:name="com.example.Provider" android:exported="true" />\n'
# What ML Kit brought into Read Files Tech's merged manifest, each NOT exported: the telemetry transport's
# scheduler, ML Kit's init provider, Firebase's component discovery and its registrars.
TELEMETRY_SERVICE = (
    '        <service android:name="com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService"\n'
    '            android:exported="false" android:permission="android.permission.BIND_JOB_SERVICE" />\n'
)
MLKIT_INIT_PROVIDER = (
    '        <provider android:name="com.google.mlkit.common.internal.MlKitInitProvider"\n'
    '            android:authorities="x.mlkitinitprovider" android:exported="false" />\n'
)
FIREBASE_DISCOVERY = (
    '        <service android:name="com.google.firebase.components.ComponentDiscoveryService" android:exported="false">\n'
    '            <meta-data android:name="com.google.firebase.components:com.google.mlkit.vision.text.internal.TextRegistrar"\n'
    '                android:value="com.google.firebase.components.ComponentRegistrar" />\n'
    '        </service>\n'
)
# Play services' version, as its libraries declare it: a meta-data, no component at all.
PLAY_SERVICES_VERSION = '        <meta-data android:name="com.google.android.gms.version" android:value="@integer/google_play_services_version" />\n'
# Planted names (docs D-017 refuses the group, not a list of classes): a component and a meta-data of Syncfusion, a
# component of ML Kit's on-device runtime.
SYNCFUSION_PROVIDER = (
    '        <provider android:name="com.syncfusion.example.LicenseProvider"\n'
    '            android:authorities="x.syncfusion" android:exported="false" />\n'
)
SYNCFUSION_META_DATA = '        <meta-data android:name="com.syncfusion.example.licence" android:value="x" />\n'
ODML_SERVICE = '        <service android:name="com.google.android.odml.example.Runtime" android:exported="false" />\n'
# Another library of Google's, not one of its services: not refused.
MATERIAL_ACTIVITY = '        <activity android:name="com.google.android.material.datepicker.Picker" android:exported="false" />\n'

# --- Release APK fixtures (aapt2 badging output) -------------------------------------------------

RANKS = {"universal": 0, "armeabi-v7a": 1, "arm64-v8a": 2, "x86_64": 3}


def version_base() -> int:
    with open(VERSION_PROPERTIES, encoding="utf-8") as f:
        for line in f:
            match = re.match(r"\s*versionCode\s*=\s*(\d+)\s*$", line)
            if match:
                return int(match.group(1))
    raise ValueError(f"no versionCode in {VERSION_PROPERTIES}")


def translated_languages() -> list[str]:
    """The languages besides English, by the rule of app/build.gradle.kts (folder form: pt-rBR): what a healthy
    APK carries."""
    res = os.path.join(os.path.dirname(HERE), "app", "src", "main", "res")
    return sorted(
        d[len("values-"):] for d in os.listdir(res)
        if re.fullmatch(r"values-(?!car$)[a-z]{2,3}(?:-r[A-Z]{2})?", d) and os.path.isfile(os.path.join(res, d, "strings.xml"))
    )


def bcp47(language: str) -> str:
    return language.replace("-r", "-", 1)


def apk_locales(languages: list[str]) -> list[str]:
    """What aapt2's badging prints for these languages: BCP 47 (pt-BR), and the bare language a filter with a region
    keeps from the libraries (pt) — both measured on Agenda Tech 1.5.1, 2026-12-08."""
    return sorted({bcp47(lang) for lang in languages} | {lang.split("-r")[0] for lang in languages if "-r" in lang})


def badging(package: str, code: int, locales: list[str] | None = None) -> str:
    shipped = apk_locales(translated_languages()) if locales is None else locales
    return (f"package: name='{package}' versionCode='{code}' versionName='2.0.0' platformBuildVersionName='17'\n"
            "locales: '--_--' " + " ".join(f"'{lang}'" for lang in shipped) + "\n")


def locale_config(offered: list[str] | None = None) -> str:
    """`aapt2 dump xmltree` of the generated locale config, both variants (default and v35), as AGP writes it."""
    names = ["en"] + [bcp47(lang) for lang in translated_languages()] if offered is None else offered
    entries = "".join(
        f"      E: locale (line={i + 2})\n"
        f'        A: http://schemas.android.com/apk/res/android:name(0x01010003)="{lang}" (Raw: "{lang}")\n'
        for i, lang in enumerate(names)
    )
    return ("N: android=http://schemas.android.com/apk/res/android (line=1)\n  E: locale-config (line=1)\n" + entries) * 2


# The paths of an APK that matter to the check: the licences, among the others, once the guard names them.
LEGAL_ASSETS = guard_module(APKS_CHECK).LEGAL_ASSETS
LEGAL_ENTRIES = "AndroidManifest.xml\nclasses.dex\n" + "".join(f"{asset}\n" for asset in LEGAL_ASSETS)


def badgings(package: str = ISOLATED, codes: dict[str, int] | None = None) -> dict[str, str]:
    base = version_base()
    codes = {abi: base * 10 + rank for abi, rank in RANKS.items()} | (codes or {})
    files = {f"app-{abi}-release.apk.badging.txt": badging(package, code) for abi, code in codes.items()}
    files |= {f"app-{abi}-release.apk.entries.txt": LEGAL_ENTRIES for abi in codes}
    return files | {f"app-{abi}-release.apk.localeconfig.txt": locale_config() for abi in codes}


# --- Test report fixtures ------------------------------------------------------------------------

def report(name: str, tests: int, skipped: int = 0) -> str:
    cases = "".join(f'  <testcase name="t{i}" classname="{name}" time="0.001"/>\n' for i in range(tests))
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<testsuite name="{name}" tests="{tests}" skipped="{skipped}" failures="0" errors="0">\n'
        f"{cases}</testsuite>\n"
    )


def report_skips_marked_in_cases_only(name: str, tests: int) -> str:
    """Every test skipped, marked by a <skipped/> element while the suite attribute says 0 — the shape
    an instrumented report may take for failed assumptions."""
    cases = "".join(
        f'  <testcase name="t{i}" classname="{name}" time="0.001"><skipped/></testcase>\n'
        for i in range(tests)
    )
    return (
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        f'<testsuite name="{name}" tests="{tests}" skipped="0" failures="0" errors="0">\n'
        f"{cases}</testsuite>\n"
    )


REPORTS_OK = {
    "TEST-com.example.ATest.xml": report("com.example.ATest", 3),
    "TEST-com.example.BTest.xml": report("com.example.BTest", 2, skipped=1),
}


# --- Release classpath fixtures (`:app:dependencies --configuration releaseRuntimeClasspath`) ------

CLASSPATH_HEADER = (
    "------------------------------------------------------------\n"
    "Project ':app'\n"
    "------------------------------------------------------------\n"
    "\n"
    "releaseRuntimeClasspath - Runtime classpath of '/release'.\n"
)
# `:engine` is a project dependency of `:app` (docs D-050): its own dependencies are listed under it.
CLASSPATH_TREE = (
    "+--- org.jetbrains.kotlin:kotlin-stdlib:2.4.10\n"
    "|    +--- org.jetbrains:annotations:13.0 -> 23.0.0\n"
    "|    \\--- org.jetbrains.kotlin:kotlin-stdlib-common:2.4.10 (c)\n"
    "+--- androidx.core:core-ktx:1.19.1\n"
    "|    \\--- androidx.core:core:1.19.1\n"
    "|         \\--- androidx.annotation:annotation:1.10.0\n"
    "+--- project :engine\n"
    "|    \\--- com.tom-roush:pdfbox-android:2.0.27.0\n"
    "+--- org.bouncycastle:bcutil-jdk15to18:1.72 -> org.bouncycastle:bcutil-jdk18on:1.86 (*)\n"
    "\\--- cz.adaptech.tesseract4android:tesseract4android:4.9.0\n"
    "     \\--- androidx.annotation:annotation:1.3.0 -> 1.10.0 (*)\n"
)
CLASSPATH_LEGEND = (
    "\n"
    "(c) - A dependency constraint, not a dependency. The dependency affected by the constraint occurs elsewhere in the tree.\n"
    "(*) - Indicates repeated occurrences of a transitive dependency subtree.\n"
)
CLASSPATH_OK = CLASSPATH_HEADER + CLASSPATH_TREE + CLASSPATH_LEGEND


def classpath_with(lines: str) -> str:
    """The healthy report with [lines] as the first dependencies of the tree."""
    return CLASSPATH_HEADER + lines + CLASSPATH_TREE + CLASSPATH_LEGEND


# --- Harness -------------------------------------------------------------------------------------

def write(path: str, content: str) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(content)


def run(script: str, target: str, extra: list[str]) -> tuple[int, str]:
    r = subprocess.run(
        [sys.executable, script, *extra, target],
        capture_output=True, text=True, encoding="utf-8", errors="replace", env=GUARD_ENV,
    )
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def mutated(real: str, content: str) -> str:
    """A REAL manifest changed by a case. Unchanged — an attribute only another manifest carries, a text that
    moved — the case would measure the healthy manifest, and its "detected" would prove nothing."""
    if content == real:
        raise SystemExit("NEGATIVE CONTROL BROKEN: a mutation of the real manifest changed nothing.")
    return content


def declared_shape_guard(work: str) -> str:
    """The shape guard as it will be once FILE_PROVIDER_DECLARED is flipped: the guard itself if it already is,
    else a copy with the constant flipped, in the throwaway directory."""
    if FILE_PROVIDER_DECLARED:
        return SHAPE_CHECK
    with open(SHAPE_CHECK, encoding="utf-8") as f:
        content = f.read()
    flipped = content.replace("\nFILE_PROVIDER_DECLARED = False\n", "\nFILE_PROVIDER_DECLARED = True\n", 1)
    if flipped == content:
        raise SystemExit("NEGATIVE CONTROL BROKEN: FILE_PROVIDER_DECLARED = False not found in the shape guard.")
    path = os.path.join(work, "declared", "check-manifest-shape.py")
    write(path, flipped)
    return path


def manifest_case(work: str, content: str | None) -> str:
    """Writes the manifest (None = no file at all) and returns its path."""
    path = os.path.join(work, "manifest", "AndroidManifest.xml")
    shutil.rmtree(os.path.dirname(path), ignore_errors=True)
    if content is not None:
        write(path, content)
    return path


def report_case(work: str, content: str | None) -> str:
    """Writes a dependency report (None = no file at all) and returns its path."""
    path = os.path.join(work, "classpath", "release-runtime-classpath.txt")
    shutil.rmtree(os.path.dirname(path), ignore_errors=True)
    if content is not None:
        write(path, content)
    return path


def files_case(work: str, name: str, files: dict[str, str] | None) -> str:
    """Writes the files into a fresh directory (None = no directory at all) and returns it."""
    path = os.path.join(work, name)
    shutil.rmtree(path, ignore_errors=True)
    if files is not None:
        # Gradle always writes a `binary/` directory next to the test reports: an empty run keeps it.
        os.makedirs(os.path.join(path, "binary"))
        for file_name, content in files.items():
            write(os.path.join(path, file_name), content)
    return path


def without(files: dict[str, str], name: str) -> dict[str, str]:
    return {k: v for k, v in files.items() if k != name}


def permission_cases(work: str) -> list[tuple]:
    network = "NETWORK permission in the release manifest"
    wrong_package = "is not the release manifest of"
    return [
        ("permissions: POSITIVE WITNESS (multi-line element)", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK), 0, "OK: no network permission"),
        ("permissions: POSITIVE WITNESS, replacing build (--replace)", MANIFEST_CHECK, ["--replace"],
         lambda: manifest_case(work, manifest(FLUTTER)), 0, "OK: no network permission"),
        ("permissions: INTERNET on one line", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(MANIFEST_OK, permission("android.permission.INTERNET"))),
         1, network),
        ("permissions: INTERNET across several lines", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(MANIFEST_OK, INTERNET_MULTI_LINE)), 1, network),
        ("permissions: INTERNET via uses-permission-sdk-23", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(MANIFEST_OK, INTERNET_SDK_23)), 1, network),
        ("permissions: INTERNET via uses-permission-sdk-m", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(MANIFEST_OK, INTERNET_SDK_M)), 1, network),
        ("permissions: ACCESS_NETWORK_STATE (androidx.work's)", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(
             MANIFEST_OK, permission("android.permission.ACCESS_NETWORK_STATE"))), 1, network),
        ("permissions: ACCESS_WIFI_STATE", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(
             MANIFEST_OK, permission("android.permission.ACCESS_WIFI_STATE"))), 1, network),
        ("permissions: replacing build read as the isolated one", MANIFEST_CHECK, [],
         lambda: manifest_case(work, manifest(FLUTTER)), 1, wrong_package + " " + ISOLATED),
        ("permissions: isolated build read with --replace", MANIFEST_CHECK, ["--replace"],
         lambda: manifest_case(work, MANIFEST_OK), 1, wrong_package + " " + FLUTTER),
        ("permissions: no package attribute", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace(f'\n    package="{ISOLATED}"', "")), 1, "(package=None)"),
        ("permissions: permission outside the reviewed list", MANIFEST_CHECK, [],
         lambda: manifest_case(work, with_before_application(
             MANIFEST_OK, permission("android.permission.READ_CONTACTS"))), 1, "outside the reviewed list"),
        ("permissions: reviewed permission absent", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace(
             "DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION", "OTHER_PERMISSION")), 1, "absent from the manifest"),
        ("permissions: shared storage asked on every Android version", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace(' android:maxSdkVersion="28"', "")),
         1, "WRITE_EXTERNAL_STORAGE: maxSdkVersion is None, expected '28'"),
        ("permissions: all-files access lost (D-066 E4)", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace(ALL_FILES, "")), 1, "absent from the manifest"),
        ("permissions: no permission at all", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.split("    <uses-permission")[0]
                               + '    <application android:label="x" />\n</manifest>\n'),
         1, "no permission found"),
        ("permissions: not an application manifest", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace('    <application android:label="PDF Tech" />\n', "")),
         1, "is not an application manifest"),
        ("permissions: file missing", MANIFEST_CHECK, [],
         lambda: manifest_case(work, None), 1, "merged manifest not found"),
        ("permissions: malformed XML", MANIFEST_CHECK, [],
         lambda: manifest_case(work, MANIFEST_OK.replace("</manifest>", "")), 1, "merged manifest unreadable"),
    ]


def shape_cases(work: str, declared_guard: str) -> list[tuple]:
    def case(label: str, content: str | None, code: int, text: str, extra: list[str] | None = None) -> tuple:
        return (f"shape: {label}", SHAPE_CHECK, extra or [], lambda: manifest_case(work, content), code, text)

    def declared(label: str, content: str, code: int, text: str, extra: list[str] | None = None) -> tuple:
        return (f"shape, FileProvider declared: {label}", declared_guard, extra or [],
                lambda: manifest_case(work, content), code, text)

    proprietary = "Proprietary component in the manifest: "
    cases = [
        case("POSITIVE WITNESS", SHAPE_OK, 0, "OK: backup off"),
        case("allowBackup=\"true\"", SHAPE_OK.replace('allowBackup="false"', 'allowBackup="true"'),
             1, "android:allowBackup> is 'true'"),
        case("allowBackup absent (its default is true)", SHAPE_OK.replace('        android:allowBackup="false"\n', ""),
             1, "android:allowBackup> is None"),
        case("fullBackupContent absent", SHAPE_OK.replace('        android:fullBackupContent="false"\n', ""),
             1, "android:fullBackupContent> is None"),
        case("dataExtractionRules absent",
             SHAPE_OK.replace('        android:dataExtractionRules="@xml/data_extraction_rules"\n', ""),
             1, "android:dataExtractionRules> is None"),
        case("usesCleartextTraffic=\"true\"", SHAPE_OK.replace('usesCleartextTraffic="false"', 'usesCleartextTraffic="true"'),
             1, "android:usesCleartextTraffic> is 'true'"),
        case("debuggable=\"true\"", SHAPE_OK.replace("<application\n", '<application\n        android:debuggable="true"\n'),
             1, "android:debuggable='true'"),
        case("debuggable by resource reference", SHAPE_OK.replace("<application\n", '<application\n        android:debuggable="@bool/dbg"\n'),
             1, "android:debuggable='@bool/dbg'"),
        case("an activity exported by resource reference",
             in_application(SHAPE_OK, '        <activity android:name="com.example.ByRef" android:exported="@bool/x" />\n'),
             1, "outside the reviewed list: com.example.ByRef"),
        case("MainActivity without taskAffinity", SHAPE_OK.replace(' android:taskAffinity=""', ""),
             1, "android:taskAffinity is None"),
        case("an extra exported activity", in_application(SHAPE_OK, EXTRA_EXPORTED_ACTIVITY),
             1, "outside the reviewed list: com.example.TestActivity"),
        case("an activity exported by its intent filter alone", in_application(SHAPE_OK, IMPLICITLY_EXPORTED),
             1, "outside the reviewed list: com.example.Implicit"),
        case("an exported provider", in_application(SHAPE_OK, EXPORTED_PROVIDER),
             1, "outside the reviewed list: com.example.Provider"),
        case("the telemetry transport's scheduler, not exported", in_application(SHAPE_OK, TELEMETRY_SERVICE),
             1, proprietary + "<service> com.google.android.datatransport."),
        case("ML Kit's init provider, not exported", in_application(SHAPE_OK, MLKIT_INIT_PROVIDER),
             1, proprietary + "<provider> com.google.mlkit.common.internal.MlKitInitProvider"),
        case("Firebase's component discovery, not exported", in_application(SHAPE_OK, FIREBASE_DISCOVERY),
             1, proprietary + "<service> com.google.firebase.components.ComponentDiscoveryService"),
        case("an ML Kit registrar named in a meta-data", in_application(SHAPE_OK, FIREBASE_DISCOVERY.replace(
             "com.google.firebase.components.ComponentDiscoveryService", "com.example.Discovery")),
             1, proprietary + "<meta-data> com.google.firebase.components:com.google.mlkit."),
        case("Play services' version, a meta-data alone", in_application(SHAPE_OK, PLAY_SERVICES_VERSION),
             1, proprietary + "<meta-data> com.google.android.gms.version"),
        case("a Syncfusion provider, not exported", in_application(SHAPE_OK, SYNCFUSION_PROVIDER),
             1, proprietary + "<provider> com.syncfusion.example.LicenseProvider"),
        case("a Syncfusion meta-data alone", in_application(SHAPE_OK, SYNCFUSION_META_DATA),
             1, proprietary + "<meta-data> com.syncfusion.example.licence"),
        case("ML Kit's on-device runtime (odml), not exported", in_application(SHAPE_OK, ODML_SERVICE),
             1, proprietary + "<service> com.google.android.odml.example.Runtime"),
        case("another library of Google's (Material) is not refused", in_application(SHAPE_OK, MATERIAL_ACTIVITY),
             0, "OK: backup off"),
        case("ProfileInstallReceiver without its permission",
             SHAPE_OK.replace(' android:permission="android.permission.DUMP"', ""),
             1, "ProfileInstallReceiver is guarded by None"),
        case("MainActivity renamed", SHAPE_OK.replace(MAIN_ACTIVITY, "com.pdftech.other.MainActivity"),
             1, "reviewed exported component absent: " + MAIN_ACTIVITY),
        case("localeConfig absent (no per-app language picker)",
             SHAPE_OK.replace('\n        android:localeConfig="@xml/_generated_res_locale_config"', ""),
             1, "android:localeConfig> is None"),
        case("a package queried beyond the reviewed ones",
             with_queries(SHAPE_OK, '        <package android:name="com.whatsapp" />\n'),
             1, "<queries> packages are"),
        case("an intent queried (every emoji-font provider made visible)", with_queries(SHAPE_OK, EMOJI_FONT_QUERY),
             1, "<queries> declares an <intent>"),
        case("replacing build read as the isolated one", SHAPE_OK.replace(f'package="{ISOLATED}"', f'package="{FLUTTER}"'),
             1, "is not the release manifest of " + ISOLATED),
        # The package everywhere, the FileProvider's authority included.
        case("POSITIVE WITNESS, replacing build (--replace)",
             SHAPE_OK.replace(ISOLATED, FLUTTER), 0, "OK: backup off", ["--replace"]),
        case("file missing", None, 1, "merged manifest not found"),
        case("malformed XML", SHAPE_OK.replace("</manifest>", ""), 1, "merged manifest unreadable"),
        case("EmojiCompat's initializer back under androidx.startup",
             SHAPE_OK.replace('<provider android:name="androidx.startup.InitializationProvider" android:exported="false" />',
                              '<provider android:name="androidx.startup.InitializationProvider" android:exported="false">'
                              + EMOJI_INITIALIZER + '</provider>'),
             1, "meta-data androidx.emoji2.text.EmojiCompatInitializer in the manifest"),
    ]
    service = f"{ENGINE_SERVICE}: android:"
    cases += [
        case("the engine's service absent", SHAPE_OK.replace(ENGINE_SERVICE_ELEMENT, ""),
             1, f"{ENGINE_SERVICE} found 0 times, expected once"),
        case("the engine's service declared twice", in_application(SHAPE_OK, ENGINE_SERVICE_ELEMENT),
             1, f"{ENGINE_SERVICE} found 2 times, expected once"),
        case("the engine's service in the app's main process", SHAPE_OK.replace(' android:process=":pdf"', ""),
             1, service + "process is None"),
        case("the engine's service in another private process", SHAPE_OK.replace('":pdf"', '":other"'),
             1, service + "process is ':other'"),
        case("the engine's service in a global process (no colon)", SHAPE_OK.replace('":pdf"', '"pdf"'),
             1, service + "process is 'pdf'"),
        case("the engine's service exported", engine_service_exported(SHAPE_OK, '"true"'),
             1, service + "exported is 'true'"),
        case("the engine's service exported by a resource reference", engine_service_exported(SHAPE_OK, '"@bool/x"'),
             1, service + "exported is '@bool/x'"),
        case("the engine's service without its exported attribute (unsaid, though false by default)",
             engine_service_exported(SHAPE_OK, None), 1, service + "exported is None"),
        case("the engine's service with an intent filter",
             SHAPE_OK.replace(ENGINE_SERVICE_ELEMENT, ENGINE_SERVICE_ELEMENT.replace(
                 " />\n", '>\n            <intent-filter><action android:name="x.ENGINE" /></intent-filter>\n'
                          '        </service>\n')),
             1, f"{ENGINE_SERVICE} has an intent filter"),
        case("a shared user id (other apps of the signature in the engine's uid)",
             SHAPE_OK.replace(f'package="{ISOLATED}">', f'package="{ISOLATED}" android:sharedUserId="x.shared">'),
             1, "<manifest android:sharedUserId='x.shared'>"),
    ]
    if not FILE_PROVIDER_DECLARED:
        cases.append(case("a FileProvider before its phase", in_application(SHAPE_OK, FILE_PROVIDER_ELEMENT),
                          1, "FileProvider found 1 times, expected none yet"))
    # The FileProvider once declared: on the guard itself if it is, else on its copy with the constant flipped.
    cases += [
        declared("POSITIVE WITNESS", SHAPE_DECLARED_OK, 0, "OK: backup off"),
        declared("POSITIVE WITNESS, replacing build (--replace)",
                 SHAPE_DECLARED_OK.replace(ISOLATED, FLUTTER), 0, "OK: backup off", ["--replace"]),
        declared("the FileProvider exported",
                 SHAPE_DECLARED_OK.replace('android:exported="false" android:grantUriPermissions="true"',
                                           'android:exported="true" android:grantUriPermissions="true"'),
                 1, "outside the reviewed list: androidx.core.content.FileProvider"),
        declared("the FileProvider under another authority",
                 SHAPE_DECLARED_OK.replace(f'"{ISOLATED}.fileprovider"', f'"{ISOLATED}.provider"'),
                 1, "FileProvider: authorities is"),
        declared("the FileProvider without per-URI grants",
                 SHAPE_DECLARED_OK.replace(' android:grantUriPermissions="true"', ""),
                 1, "android:grantUriPermissions is None"),
        declared("the FileProvider absent",
                 SHAPE_DECLARED_OK.replace("androidx.core.content.FileProvider", "com.example.OtherProvider"),
                 1, "FileProvider found 0 times, expected once"),
    ]
    return cases


def apk_cases(work: str) -> list[tuple]:
    base = version_base()
    universal = "app-universal-release.apk.badging.txt"
    universal_config = "app-universal-release.apk.localeconfig.txt"
    languages = translated_languages()
    regional = [lang for lang in languages if "-r" in lang]
    if not regional:
        raise SystemExit("NEGATIVE CONTROL BROKEN: no values-xx-rYY/strings.xml in app/src/main/res - the cases of a "
                         "language with a region (pt-BR, docs D-009) cannot run.")
    region = bcp47(regional[0])
    shipped = apk_locales(languages)
    offered = ["en"] + [bcp47(lang) for lang in languages]

    def case(label: str, files: dict[str, str] | None, code: int, text: str, extra: list[str] | None = None) -> tuple:
        return (f"apks: {label}", APKS_CHECK, (extra or []) + ["--from-badging"],
                lambda: files_case(work, "badging", files), code, text)

    cases = [
        case("POSITIVE WITNESS (four APKs, the libraries' bare pt beside pt-BR)", badgings(), 0, "OK: four release APKs"),
        case("POSITIVE WITNESS, replacing build (--replace)", badgings(FLUTTER), 0, "OK: four release APKs", ["--replace"]),
        case("universal APK left at the bare base", badgings(codes={"universal": base}),
             1, f"app-universal-release.apk: versionCode {base}, expected {base * 10}"),
        case("one ABI with the rank of another", badgings(codes={"x86_64": base * 10 + 2}),
             1, f"app-x86_64-release.apk: versionCode {base * 10 + 2}, expected {base * 10 + 3}"),
        case("a code not above Flutter 1.13.7", badgings(codes={"universal": 15307}),
             1, "versionCode 15307 is not above 15307"),
        case("isolated APKs released as the replacing build", badgings(), 1,
             f"package {ISOLATED}, expected {FLUTTER}", ["--replace"]),
        case("replacing APKs read as the isolated build", badgings(FLUTTER), 1, f"package {FLUTTER}, expected {ISOLATED}"),
        case("an APK missing", without(badgings(), universal), 1, "release APK missing: app-universal-release.apk"),
        case("an unexpected APK", badgings() | {"app-riscv64-release.apk.badging.txt": badging(ISOLATED, base * 10 + 4)},
             1, "unexpected release APK: app-riscv64-release.apk"),
        case("unreadable badging", badgings() | {universal: "ERROR: not an APK\n"}, 1, "no package line"),
        case("a translated language stripped from one APK",
             badgings() | {universal: badging(ISOLATED, base * 10, apk_locales(languages[1:]))},
             1, f"translated but not in the APK: {bcp47(languages[0])}"),
        case(f"{region} stripped, the libraries' bare language left (the region not derived)",
             badgings() | {universal: badging(ISOLATED, base * 10, [lang for lang in shipped if lang != region])},
             1, f"translated but not in the APK: {region}"),
        case("the libraries' languages left in (localeFilters gone)",
             badgings() | {universal: badging(ISOLATED, base * 10, shipped + ["ar", "ja"])},
             1, "languages no translation of this app ships: ar, ja"),
        case("a library's regional variant of a plain language (fr-CA) is not tolerated",
             badgings() | {universal: badging(ISOLATED, base * 10, shipped + ["fr-CA"])},
             1, "languages no translation of this app ships: fr-CA"),
        case("no locales line", badgings() | {universal: badging(ISOLATED, base * 10).split("locales:")[0]},
             1, "no locales line"),
        case("no unqualified resources (English gone)",
             badgings() | {universal: badging(ISOLATED, base * 10).replace("'--_--' ", "")},
             1, "English, the fallback, is missing"),
        case("the picker offers a language no translation ships (a module's values-ja)",
             badgings() | {universal_config: locale_config(offered[:1] + ["ja"] + offered[1:])},
             1, "the language picker offers ja"),
        case("the picker does not offer a translated language",
             badgings() | {universal_config: locale_config(offered[:1] + offered[2:])},
             1, f"the language picker does not offer {offered[1]}"),
        case(f"the picker offers the bare language for {region}",
             badgings() | {universal_config: locale_config([lang for lang in offered if lang != region]
                                                          + [region.split("-")[0]])},
             1, f"the language picker does not offer {region}"),
        case("no generated locale config", without(badgings(), universal_config),
             1, "no generated locale config"),
        case("directory missing", None, 1, "directory not found"),
    ]
    if LEGAL_ASSETS:
        cases.append(case("the licences left out of one APK (the copying task not wired)",
                          badgings() | {"app-universal-release.apk.entries.txt":
                                        LEGAL_ENTRIES.replace(LEGAL_ASSETS[0] + "\n", "")},
                          1, f"{LEGAL_ASSETS[0]} missing"))
    return cases


def test_cases(work: str) -> list[tuple]:
    def case(label: str, files: dict[str, str] | None, code: int, text: str) -> tuple:
        return (f"tests: {label}", TESTS_CHECK, [], lambda: files_case(work, "test-results", files), code, text)

    return [
        case("POSITIVE WITNESS (4 executed, 1 skipped)", REPORTS_OK, 0, "Tests executed: 4 (1 skipped, 2 reports)"),
        case("no report at all (the JUnit 6 symptom)", {}, 1, "no TEST-*.xml report"),
        case("directory missing", None, 1, "test results directory not found"),
        case("suites that count zero tests", {"TEST-com.example.ATest.xml": report("com.example.ATest", 0)},
             1, "0 tests executed in"),
        case("every test skipped, marked in the cases only",
             {"TEST-device-_app-.xml": report_skips_marked_in_cases_only("com.example.ATest", 3)}, 1, "0 tests executed in"),
        case("every test skipped", {"TEST-com.example.ATest.xml": report("com.example.ATest", 3, skipped=3)},
             1, "0 tests executed in"),
        case("malformed report", {"TEST-com.example.ATest.xml": "<testsuite tests="}, 1, "test report unreadable"),
        case("not a JUnit report", {"TEST-com.example.ATest.xml": "<coverage/>\n"}, 1, "no <testsuite> element"),
    ]


def classpath_cases(work: str) -> list[tuple]:
    def case(label: str, content: str | None, code: int, text: str) -> tuple:
        return (f"classpath: {label}", CLASSPATH_CHECK, [], lambda: report_case(work, content), code, text)

    found = "Proprietary artefact in the release classpath: "
    return [
        case("POSITIVE WITNESS", CLASSPATH_OK, 0, "OK: nothing of Syncfusion"),
        case("a Syncfusion artefact, declared", classpath_with("+--- com.syncfusion:example:1.0\n"),
             1, found + "com.syncfusion:example:1.0"),
        case("Syncfusion under the :engine module",
             classpath_with("+--- project :engine\n|    \\--- com.syncfusion.example:pdf:1.0\n"),
             1, found + "com.syncfusion.example:pdf:1.0"),
        case("ML Kit's text recognition, declared", classpath_with("+--- com.google.mlkit:text-recognition:16.0.1\n"),
             1, found + "com.google.mlkit:text-recognition:16.0.1"),
        case("Play services, three levels down, its version raised",
             classpath_with("+--- com.example:lib:1.0\n|    \\--- com.example:inner:1.0\n"
                            "|         \\--- com.google.android.gms:play-services-basement:18.4.0 -> 18.5.0 (*)\n"),
             1, found + "com.google.android.gms:play-services-basement:18.5.0"),
        case("the telemetry transport", classpath_with("+--- com.google.android.datatransport:transport-backend-cct:3.1.9\n"),
             1, found + "com.google.android.datatransport:transport-backend-cct:3.1.9"),
        case("Firebase's components", classpath_with("+--- com.google.firebase:firebase-components:16.1.0\n"),
             1, found + "com.google.firebase:firebase-components:16.1.0"),
        case("ML Kit's on-device runtime (odml)", classpath_with("+--- com.google.android.odml:image:1.0.0-beta1\n"),
             1, found + "com.google.android.odml:image:1.0.0-beta1"),
        case("a sub-group of a forbidden group", classpath_with("+--- com.google.firebase.example:lib:1.0\n"),
             1, found + "com.google.firebase.example:lib:1.0"),
        case("a module SUBSTITUTED by one of Play services",
             classpath_with("+--- com.example:stub:1.0 -> com.google.android.gms:play-services-base:18.5.0\n"),
             1, found + "com.google.android.gms:play-services-base:18.5.0"),
        case("a rich version (strictly)", classpath_with("+--- com.google.mlkit:vision-common:{strictly 17.3.0} -> 17.3.0\n"),
             1, found + "com.google.mlkit:vision-common:17.3.0"),
        case("a constraint alone, not a dependency, is not counted",
             classpath_with("+--- com.google.android.gms:play-services-base:18.5.0 (c)\n"), 0, "OK: nothing of Syncfusion"),
        case("another library of Google's (Material) is not refused",
             classpath_with("+--- com.google.android.material:material:1.12.0\n"), 0, "OK: nothing of Syncfusion"),
        case("a report of another configuration",
             CLASSPATH_OK.replace("releaseRuntimeClasspath - Runtime classpath of '/release'.", "debugRuntimeClasspath - x"),
             1, "is not a report of releaseRuntimeClasspath"),
        case("a resolution FAILED", classpath_with("+--- com.example:missing:1.0 FAILED\n"), 1, "a resolution FAILED"),
        case("no dependency at all", CLASSPATH_HEADER + "No dependencies\n", 1, "lists no dependency"),
        case("file missing", None, 1, "dependency report not found"),
    ]


def real_cases(work: str, path: str, merged: bool) -> list[tuple] | None:
    with open(path, encoding="utf-8") as f:
        real = f.read()
    if "<application" not in real or "</application>" not in real:
        return None
    internet = permission("android.permission.INTERNET").strip()
    cases = [
        ("REAL manifest: permissions POSITIVE WITNESS", MANIFEST_CHECK, [],
         lambda: manifest_case(work, real), 0, "OK: no network permission"),
        ("REAL manifest + INTERNET", MANIFEST_CHECK, [],
         lambda: manifest_case(work, mutated(real, real.replace("<application", internet + "\n    <application", 1))),
         1, "NETWORK permission in the release manifest"),
    ]
    # The shape guard reads both: the merged manifest as it is, the APK's with --apk (S8), where a
    # resource reference is an id.
    shape = [] if merged else ["--apk"]
    kind = "merged manifest" if merged else "APK manifest"
    cases += [
        (f"REAL {kind}: shape POSITIVE WITNESS", SHAPE_CHECK, shape,
         lambda: manifest_case(work, real), 0, "OK: backup off"),
        (f"REAL {kind} + an exported activity", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", EXTRA_EXPORTED_ACTIVITY + "    </application>", 1))),
         1, "outside the reviewed list: com.example.TestActivity"),
        (f"REAL {kind} with allowBackup=\"true\"", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace('android:allowBackup="false"', 'android:allowBackup="true"', 1))),
         1, "android:allowBackup> is 'true'"),
        (f"REAL {kind} without its data extraction rules", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, re.sub(r'\s*android:dataExtractionRules="[^"]*"', "", real, count=1))),
         1, "android:dataExtractionRules> is None"),
        (f"REAL {kind} without its per-app language list", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, re.sub(r'\s*android:localeConfig="[^"]*"', "", real, count=1))),
         1, "android:localeConfig> is None"),
        (f"REAL {kind}, the engine's service in the app's main process", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, in_engine_service(
             real, lambda tag: re.sub(r'\s*android:process="[^"]*"', "", tag, count=1)))),
         1, f"{ENGINE_SERVICE}: android:process is None"),
        (f"REAL {kind}, the engine's service exported", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, engine_service_exported(real, '"true"'))),
         1, f"{ENGINE_SERVICE}: android:exported is 'true'"),
        (f"REAL {kind} with a shared user id", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("<manifest", '<manifest android:sharedUserId="x.shared"', 1))),
         1, "<manifest android:sharedUserId='x.shared'>"),
        (f"REAL {kind} + the telemetry transport's scheduler", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", TELEMETRY_SERVICE + "    </application>", 1))),
         1, "Proprietary component in the manifest: <service> com.google.android.datatransport."),
        (f"REAL {kind} + ML Kit's init provider", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", MLKIT_INIT_PROVIDER + "    </application>", 1))),
         1, "Proprietary component in the manifest: <provider> com.google.mlkit."),
        (f"REAL {kind} + a Syncfusion provider", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", SYNCFUSION_PROVIDER + "    </application>", 1))),
         1, "Proprietary component in the manifest: <provider> com.syncfusion."),
        (f"REAL {kind} + EmojiCompat's initializer", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", EMOJI_INITIALIZER + "</application>", 1))),
         1, "meta-data androidx.emoji2.text.EmojiCompatInitializer in the manifest"),
        (f"REAL {kind} + Play services' version", SHAPE_CHECK, shape,
         lambda: manifest_case(work, mutated(real, real.replace("</application>", PLAY_SERVICES_VERSION + "    </application>", 1))),
         1, "Proprietary component in the manifest: <meta-data> com.google.android.gms.version"),
    ]
    return cases


def real_classpath_cases(work: str, path: str) -> list[tuple] | None:
    with open(path, encoding="utf-8") as f:
        real = f.read()
    if "\n\\--- " not in real and "\n+--- " not in real:
        return None
    # Appended as the tree's first dependencies: ML Kit directly, Play services three levels down, Syncfusion under
    # a project module.
    head, sep, tail = real.partition("releaseRuntimeClasspath - Runtime classpath of '/release'.\n")
    if not sep:
        return None

    def injected(lines: str) -> str:
        return head + sep + lines + tail

    return [
        ("REAL classpath: POSITIVE WITNESS", CLASSPATH_CHECK, [], lambda: report_case(work, real), 0, "OK: nothing of Syncfusion"),
        ("REAL classpath + ML Kit's text recognition", CLASSPATH_CHECK, [],
         lambda: report_case(work, injected("+--- com.google.mlkit:text-recognition:16.0.1\n")),
         1, "Proprietary artefact in the release classpath: com.google.mlkit:text-recognition:16.0.1"),
        ("REAL classpath + Play services deep in the tree", CLASSPATH_CHECK, [],
         lambda: report_case(work, injected(
             "+--- androidx.example:lib:1.0\n|    \\--- androidx.example:inner:1.0\n"
             "|         \\--- com.google.android.gms:play-services-basement:18.4.0 -> 18.5.0 (*)\n")),
         1, "Proprietary artefact in the release classpath: com.google.android.gms:play-services-basement:18.5.0"),
        ("REAL classpath + Syncfusion under a project module", CLASSPATH_CHECK, [],
         lambda: report_case(work, injected("+--- project :example\n|    \\--- com.syncfusion:example:1.0\n")),
         1, "Proprietary artefact in the release classpath: com.syncfusion:example:1.0"),
    ]


def main(argv: list[str]) -> int:
    real_path, merged = None, False
    if len(argv) == 3 and argv[1] in ("--real-manifest", "--real-merged-manifest", "--real-classpath"):
        real_path, merged = argv[2], argv[1] == "--real-merged-manifest"
    elif len(argv) != 1:
        print(__doc__)
        return 2

    for script in (MANIFEST_CHECK, SHAPE_CHECK, APKS_CHECK, TESTS_CHECK, CLASSPATH_CHECK):
        if not os.path.isfile(script):
            print(f"ERROR: {script} not found.")
            return 2
    if real_path is not None and not os.path.isfile(real_path):
        # Asked for and absent is a failure, never a skip: a skipped case would pass for a green one.
        print(f"ERROR: {argv[1]} {real_path} not found. Build it first.")
        return 1

    work = tempfile.mkdtemp(prefix="ci-guards-")
    cases = (permission_cases(work) + shape_cases(work, declared_shape_guard(work)) + apk_cases(work)
             + test_cases(work) + classpath_cases(work))
    if real_path is not None:
        classpath = argv[1] == "--real-classpath"
        extra = real_classpath_cases(work, real_path) if classpath else real_cases(work, real_path, merged)
        if extra is None:
            print(f"ERROR: {real_path} has no {'dependency tree' if classpath else '<application> element'} to inject into.")
            shutil.rmtree(work, ignore_errors=True)
            return 1
        cases += extra

    failures = []
    try:
        for label, guard, extra_args, setup, expected_code, expected_text in cases:
            code, output = run(guard, setup(), extra_args)
            if code != expected_code:
                verdict = "NOT DETECTED" if expected_code else "REFUSED a healthy input"
                print(f"  FAIL  {label:62s} code={code} (expected {expected_code}) {verdict}")
                print("        " + output.strip().replace("\n", "\n        "))
                failures.append(label)
            elif expected_text not in output:
                print(f"  FAIL  {label:62s} right code, but for ANOTHER reason")
                print(f"        expected: {expected_text}")
                print("        " + output.strip().replace("\n", "\n        "))
                failures.append(label)
            else:
                print(f"  OK    {label:62s} {'passes' if expected_code == 0 else 'detected, right cause'}")
    finally:
        shutil.rmtree(work, ignore_errors=True)

    print()
    if failures:
        print(f"NEGATIVE CONTROL: {len(cases) - len(failures)}/{len(cases)} -- FAILED: {', '.join(failures)}")
        return 1
    print(f"NEGATIVE CONTROL: {len(cases)}/{len(cases)} -- every defect is detected, and for the right reason.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
