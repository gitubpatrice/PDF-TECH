#!/usr/bin/env python3
"""Vérifie que le dex des APK de release n'appelle aucun journal Java, et n'imprime que là où c'est relu (R-25).

Pourquoi
--------
Aucun contenu de l'utilisateur (nom ou chemin de fichier, texte, mot de passe) ne doit atteindre logcat en release
(docs/03-ARCHITECTURE.md §11, R-25). Côté Java, les règles R8 de app/proguard-rules.pro retirent les appels de
journal, bibliothèques comprises (PdfBox-Android appelle android.util.Log dans 142 classes). Ce contrôle lit
l'artefact livré lui-même : une règle R8 cassée, une bibliothèque qui journalise par un autre chemin, et l'appel
revient sans que rien d'autre le voie.

Ce qui est refusé, dans chaque classes*.dex, par `dexdump -d` :
  - toute invocation d'une méthode de `android.util.Log` ;
  - toute invocation d'une méthode qui journalise de `java.util.logging.Logger` (log, severe, warning… ; pas
    `getLogger`, qui ne journalise rien) ;
  - tout `printStackTrace`, quelle que soit sa signature et la classe par laquelle il passe, et
    `Thread.dumpStack()` ;
  - toute lecture de `System.out` ou `System.err` hors des sites relus (STDIO_REVIEWED) : imprimer ainsi ne se
    retire pas sans risque par R8 (un PrintStream peut écrire dans un fichier), donc chaque site d'une bibliothèque
    est lu, son texte jugé, et compté ici. Le compte est EXACT : un site de plus ou de moins dans une classe relue
    arrête aussi le contrôle, et la liste se relit. Les noms viennent du fichier de correspondance de R8
    (`--mapping`). Une classe synthétique de R8 (lambdas fusionnées) change de nom au gré de ce qu'il fusionne :
    elle est reconnue au texte fixe relu qu'elle porte (STDIO_REVIEWED_SYNTHETIC, égalité exacte d'une chaîne
    du dex), et à son nom seulement si elle n'en porte aucun ; un texte changé fait échouer le contrôle, du côté
    sûr.

Il vérifie aussi que R8 a gardé, sous leur nom, les champs que le moteur lit par réflexion (REFLECTED_FIELDS) :
renommés, `:pdf` lèverait à la première page de texte lue, et en release seulement.

Le code natif (Tesseract, le pdfium d'Android) n'est pas concerné : un test sur la release relit logcat. Un crash
non rattrapé écrit aussi son message dans logcat : hors de portée de ce contrôle comme de R8.

Contrôles négatifs : `--self-test` sur des lignes de `dexdump` fabriquées (chaque forme d'appel, chaque branche,
et ce qui ne doit PAS être signalé) ; `--expect-logs` sur l'APK de debug, que R8 ne touche pas : il DOIT y trouver
des appels (AndroidX journalise), sinon c'est ce contrôle qui ne voit plus rien.

Usage
-----
    python3 tools/check-release-dex.py --self-test
    python3 tools/check-release-dex.py --dexdump <dexdump> --expect-logs <apk de debug>
    python3 tools/check-release-dex.py --dexdump <dexdump> --mapping <mapping.txt> <apk de release>...

Code de sortie : 0 si conforme à ce qui est attendu, 1 sinon, 2 en cas d'erreur d'usage.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import tempfile
import zipfile
from collections import Counter
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

# Impressions sur System.out ou System.err relues, par classe d'origine : (nombre exact de lectures, ce qui est
# imprimé). Relu le 2026-12-08 sur la release de l'étape 1 du socle (Compose BOM 2026.09.00) ; `FocusRequester`, que les
# champs de mot de passe utilisent, le 2026-12-27 : un `println` d'une chaîne constante du dex.
STDIO_REVIEWED: dict[str, tuple[int, str]] = {
    "androidx.compose.ui.focus.FocusOwnerImpl": (
        2, "Compose : avertissements « FocusRelatedWarning » à texte fixe, pour le développeur"),
    "androidx.compose.ui.focus.FocusRequester": (
        1, "Compose : avertissement « FocusRelatedWarning » à texte fixe, pour le développeur"),
    "androidx.compose.ui.platform.AndroidComposeView": (
        3, "Compose : avertissements « FocusRelatedWarning » à texte fixe, pour le développeur"),
}

# Classes synthétiques de R8, par le texte fixe relu qu'elles portent : (nombre exact de lectures, ce qui est
# imprimé). R8 fusionne des lambdas en une classe nommée d'après l'une d'elles, et ce nom suit ce qu'il fusionne :
# `PlaceableKt$$ExternalSyntheticLambda0` jusqu'à D-060 (décision 9, corrigé par `674dc7d`), puis
# `OwnerSnapshotObserver$$ExternalSyntheticLambda7`, puis `…Lambda6` sans changement de Compose. Site relu dans le
# dex le 2026-12-20 : `Locale.forLanguageTag`, puis « The language tag <étiquette> is not well-formed… » sur
# System.err ; l'étiquette est celle de la langue du système, pas un contenu de l'utilisateur.
SYNTHETIC = "$$ExternalSynthetic"
STDIO_REVIEWED_SYNTHETIC: dict[str, tuple[int, str]] = {
    " is not well-formed. Locale is resolved to Undetermined. Note that underscore '_' is not a valid subtag "
    "delimiter and must be replaced with '-'.": (
        1, "Compose (classe synthétique fusionnée par R8) : étiquette de langue du système mal formée, texte fixe"),
}


def synthetic_key(text: str) -> str:
    """Le nom sous lequel sont comptées les lectures d'une classe synthétique qui porte ce texte relu."""
    return f"classe synthétique de R8 portant « {text[:40].strip()}… »"


REVIEWED = STDIO_REVIEWED | {synthetic_key(text): entry for text, entry in STDIO_REVIEWED_SYNTHETIC.items()}

# Les champs de PdfBox que `PdfBoxCaches` vide par réflexion (D-062, D.2.1), et leur classe, gardés par
# engine/consumer-rules.pro. L'APK les porte sous leur nom d'origine, ou `:pdf` lève.
REFLECTED_FIELDS = [
    ("com.tom_roush.pdfbox.contentstream.operator.Operator", "operators"),
    ("com.tom_roush.pdfbox.pdmodel.font.CMapManager", "CMAP_CACHE"),
    ("com.tom_roush.pdfbox.pdmodel.font.encoding.GlyphList", "uniNameToUnicodeCache"),
    ("com.tom_roush.pdfbox.text.LegacyPDFStreamEngine", "GLYPHLIST"),
]

INVOKE = r"invoke-[a-z]+(?:/range)? \{[^}]*\}, "
FORBIDDEN_CALLS = [
    ("android.util.Log", re.compile(INVOKE + r"(Landroid/util/Log;\.\w+:\S+)")),
    ("java.util.logging", re.compile(
        INVOKE + r"(Ljava/util/logging/Logger;\.(?:log|logp|logrb|severe|warning|info|config|fine|finer|finest"
        r"|entering|exiting|throwing):\S+)")),
    ("printStackTrace", re.compile(INVOKE + r"(L[\w/$]+;\.printStackTrace:\S+)")),
    ("dumpStack", re.compile(INVOKE + r"(Ljava/lang/Thread;\.dumpStack:\S+)")),
]
STDIO_READ = re.compile(r"sget-object v\d+, (Ljava/lang/System;\.(?:out|err):Ljava/io/PrintStream;)")
CONST_STRING = re.compile(r'const-string(?:/jumbo)? v\d+, "(.*)" // string@')
CLASS_DESCRIPTOR = re.compile(r"^\s*Class descriptor\s*:\s*'L([^']+);'")

SECTION = re.compile(r"^  (\w+) (fields|methods)\s*-")
MEMBER_NAME = re.compile(r"^\s+name\s+: '(.*)'")

SHOWN = 20


def read_mapping(path: Path | None) -> dict[str, str]:
    """Nom obscurci -> nom d'origine des classes, lu dans le mapping.txt de R8."""
    if path is None:
        return {}
    names: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line and not line.startswith(("#", " ")) and line.endswith(":") and " -> " in line:
            original, obfuscated = line[:-1].split(" -> ", 1)
            names[obfuscated] = original
    return names


def scan(lines: list[str], names: dict[str, str]) -> tuple[list[str], Counter[str]]:
    """Les appels refusés, et les lectures de System.out et System.err par classe relue (voir `reviewed_as`)."""
    calls: list[str] = []
    reads: Counter[str] = Counter()
    strings: dict[str, set[str]] = {}
    current = "?"
    for line in lines:
        if match := CLASS_DESCRIPTOR.match(line):
            obfuscated = match.group(1).replace("/", ".")
            current = names.get(obfuscated, obfuscated)
            continue
        if match := CONST_STRING.search(line):
            strings.setdefault(current, set()).add(match.group(1))
            continue
        if match := STDIO_READ.search(line):
            reads[current] += 1
            continue
        for kind, pattern in FORBIDDEN_CALLS:
            if match := pattern.search(line):
                calls.append(f"{kind} dans {current} : {match.group(1)}")
                break
    stdio: Counter[str] = Counter()
    for cls, count in reads.items():
        stdio[reviewed_as(cls, strings.get(cls, set()))] += count
    return calls, stdio


def missing_fields(lines: list[str]) -> list[str]:
    """Les champs de REFLECTED_FIELDS que le dex ne déclare pas sous leur nom, dans leur classe."""
    declared: set[tuple[str, str]] = set()
    current, in_fields = "?", False
    for line in lines:
        if match := CLASS_DESCRIPTOR.match(line):
            current, in_fields = match.group(1).replace("/", "."), False
        elif match := SECTION.match(line):
            in_fields = match.group(2) == "fields"
        elif in_fields and (match := MEMBER_NAME.match(line)):
            declared.add((current, match.group(1)))
    return [f"champ lu par réflexion, absent sous son nom : {cls}.{field}"
            for cls, field in REFLECTED_FIELDS if (cls, field) not in declared]


def reviewed_as(cls: str, strings: set[str]) -> str:
    """Le nom sous lequel compter les lectures d'une classe : son texte relu si c'est une classe synthétique de R8 qui
    en porte un, son nom sinon. Deux textes relus dans une même classe la laissent à son nom : elle se relit."""
    texts = [text for text in STDIO_REVIEWED_SYNTHETIC if text in strings] if SYNTHETIC in cls else []
    return synthetic_key(texts[0]) if len(texts) == 1 else cls


def stdio_problems(stdio: Counter[str]) -> list[str]:
    """Les écarts entre les lectures de System.out et System.err trouvées et la liste relue, dans les deux sens."""
    problems = []
    for cls in sorted(set(stdio) | set(REVIEWED)):
        found = stdio.get(cls, 0)
        expected = REVIEWED.get(cls, (0, ""))[0]
        if found != expected:
            problems.append(f"System.out/err dans {cls} : {found} lecture(s), {expected} relue(s) dans la liste")
    return problems


def dump_apk(dexdump: Path, apk: Path) -> tuple[int, list[str]]:
    """Le nombre de fichiers dex de l'APK et les lignes de leur `dexdump -d`."""
    lines: list[str] = []
    with zipfile.ZipFile(apk) as archive, tempfile.TemporaryDirectory() as scratch:
        dex_names = sorted(n for n in archive.namelist() if re.fullmatch(r"classes\d*\.dex", n))
        for name in dex_names:
            target = Path(scratch) / name
            target.write_bytes(archive.read(name))
            result = subprocess.run([str(dexdump), "-d", str(target)], capture_output=True, text=True,
                                    encoding="utf-8", errors="replace", check=False)
            if result.returncode != 0:
                raise RuntimeError(f"dexdump a échoué sur {apk.name}/{name} ({result.returncode}) : "
                                   f"{result.stderr.strip()[:300]}")
            lines.extend(result.stdout.splitlines())
    return len(dex_names), lines


SELF_TEST_DUMP = """\
  Class descriptor  : 'La;'
    |0000: invoke-static {v0, v1}, Landroid/util/Log;.d:(Ljava/lang/String;Ljava/lang/String;)I // method@0001
    |0004: invoke-static/range {v0 .. v2}, Landroid/util/Log;.w:(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Throwable;)I
    |0008: invoke-static {}, Ljava/lang/Thread;.dumpStack:()V // method@0002
  Class descriptor  : 'Lb;'
    |0000: invoke-virtual {v0, v1, v2}, Ljava/util/logging/Logger;.log:(Ljava/util/logging/Level;Ljava/lang/String;)V
    |0004: invoke-static {v0}, Ljava/util/logging/Logger;.getLogger:(Ljava/lang/String;)Ljava/util/logging/Logger;
    |0008: invoke-virtual {v3}, Ljava/lang/Exception;.printStackTrace:()V // method@0003
    |000c: invoke-virtual {v3, v4}, Ljava/lang/Throwable;.printStackTrace:(Ljava/io/PrintStream;)V
    |0010: invoke-virtual {v3}, Ljava/lang/Throwable;.getMessage:()Ljava/lang/String; // method@0004
  Class descriptor  : 'Lc;'
    |0000: sget-object v1, Ljava/lang/System;.out:Ljava/io/PrintStream; // field@0005
    |0002: invoke-virtual {v1, v0}, Ljava/io/PrintStream;.println:(Ljava/lang/Object;)V // method@0006
  Class descriptor  : 'Ld;'
    |0000: sget-object v1, Ljava/lang/System;.err:Ljava/io/PrintStream; // field@0007
"""
SELF_TEST_TEXT = next(iter(STDIO_REVIEWED_SYNTHETIC))
SELF_TEST_DUMP += "".join(f"""\
  Class descriptor  : 'L{cls};'
    |0000: const-string v2, "{text}" // string@0008
    |0002: sget-object v1, Ljava/lang/System;.err:Ljava/io/PrintStream; // field@0007
""" for cls, text in [("e", SELF_TEST_TEXT), ("f", "autre texte"), ("g", SELF_TEST_TEXT)])
SELF_TEST_MAPPING = {
    "c": "androidx.compose.ui.focus.FocusOwnerImpl",
    "d": "com.example.Unreviewed",
    "e": "com.example.Merged$$ExternalSyntheticLambda3",  # synthétique, texte relu : acceptée
    "f": "com.example.Other$$ExternalSyntheticLambda1",  # synthétique, autre texte : pas relue
    "g": "com.example.NotSynthetic",  # texte relu, mais classe ordinaire : pas relue
}
SELF_TEST_CALLS = [
    "android.util.Log dans a",
    "android.util.Log dans a",
    "dumpStack dans a",
    "java.util.logging dans b",
    "printStackTrace dans b",
    "printStackTrace dans b",
]


# Un champ gardé ; un renommé ; un nom porté par une méthode seulement ; le quatrième, dans une autre classe.
SELF_TEST_FIELDS = "".join(f"""\
  Class descriptor  : 'L{cls.replace(".", "/")};'
  Static fields     -
    #0              : (in L{cls.replace(".", "/")};)
      name          : '{field}'
  Direct methods    -
    #0              : (in L{cls.replace(".", "/")};)
      name          : '{method}'
""" for cls, field, method in [
    (*REFLECTED_FIELDS[0], "a"),
    (REFLECTED_FIELDS[1][0], "a", "b"),
    (REFLECTED_FIELDS[2][0], "a", REFLECTED_FIELDS[2][1]),
    ("com.example.Other", REFLECTED_FIELDS[3][1], "a"),
])


def self_test() -> int:
    """Chaque forme d'appel est vue, et rien de ce qui ne journalise pas ; la liste relue joue dans les deux sens."""
    calls, stdio = scan(SELF_TEST_DUMP.splitlines(), SELF_TEST_MAPPING)
    seen = [call.split(" : ")[0] for call in calls]
    problems = stdio_problems(stdio)
    in_dump = {"androidx.compose.ui.focus.FocusOwnerImpl", synthetic_key(SELF_TEST_TEXT)}
    expected_problems = {
        "androidx.compose.ui.focus.FocusOwnerImpl : 1 lecture(s), 2",  # relue, mais pas au bon compte
        "com.example.Unreviewed : 1 lecture(s), 0",  # pas relue
        "com.example.Other$$ExternalSyntheticLambda1 : 1 lecture(s), 0",
        "com.example.NotSynthetic : 1 lecture(s), 0",
    } | {  # relue, absente : chaque autre entrée de la liste, sans recopier ses noms, que R8 change
        f"{cls} : 0 lecture(s), {count}" for cls, (count, _) in REVIEWED.items() if cls not in in_dump}
    ok = seen == SELF_TEST_CALLS and len(problems) == len(expected_problems) and all(
        any(fragment in problem for problem in problems) for fragment in expected_problems)
    missing = missing_fields(SELF_TEST_FIELDS.splitlines())
    ok = ok and [each.split(" : ")[1] for each in missing] == [f"{cls}.{field}" for cls, field in REFLECTED_FIELDS[1:]]
    for line in seen + problems + missing:
        print(f"  {line}")
    print(f"auto-test : {'RÉUSSI' if ok else 'ÉCHEC'}")
    return 0 if ok else 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Aucun appel de journal Java dans le dex de la release (R-25).")
    parser.add_argument("--self-test", action="store_true", help="contrôle négatif sur des lignes fabriquées")
    parser.add_argument("--dexdump", type=Path, help="chemin de dexdump (build-tools du SDK)")
    parser.add_argument("--mapping", type=Path, help="mapping.txt de R8, pour nommer les classes obscurcies")
    parser.add_argument("--expect-logs", action="store_true",
                        help="contrôle négatif : l'APK (de debug) DOIT porter des appels de journal")
    parser.add_argument("apks", nargs="*", type=Path)
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if args.dexdump is None or not args.apks:
        parser.error("--dexdump et au moins un APK sont nécessaires (ou --self-test)")
    for path in [args.dexdump, *args.apks, *([args.mapping] if args.mapping else [])]:
        if not path.is_file():
            print(f"ERROR: introuvable : {path}")
            return 2

    names = read_mapping(args.mapping)
    failed = False
    for apk in args.apks:
        dex_count, lines = dump_apk(args.dexdump, apk)
        calls, stdio = scan(lines, names)
        print(f"{apk.name} : {dex_count} fichier(s) dex, {len(calls)} appel(s) de journal, "
              f"{sum(stdio.values())} lecture(s) de System.out/err")
        if dex_count == 0:
            print(f"ERROR: aucun classes*.dex dans {apk}")
            failed = True
        elif args.expect_logs:
            if not calls:
                print("ERROR: contrôle négatif : aucun appel trouvé dans un APK qui en porte ; le contrôle est aveugle")
                failed = True
            else:
                print(f"  vu, comme attendu : {calls[0]}")
        else:
            problems = [f"appel de journal : {call}" for call in calls] + stdio_problems(stdio) + missing_fields(lines)
            for problem in problems[:SHOWN]:
                print(f"ERROR: {problem}")
            if len(problems) > SHOWN:
                print(f"ERROR: … et {len(problems) - SHOWN} autre(s)")
            failed = failed or bool(problems)
    if not failed:
        print("OK")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
