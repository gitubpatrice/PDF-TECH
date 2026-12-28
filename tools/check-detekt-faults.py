#!/usr/bin/env python3
"""Les règles de detekt, chacune vue échouer (R-26 ; D-064, C).

Un detekt vert ne prouve rien si une règle a cessé de tourner : désactivée, renommée par une montée, ou d'un plugin qui
ne se charge plus. `config/detekt/fautes/` porte donc un fichier fautif par règle, que la tâche `detektFaults` analyse
avec la configuration du dépôt ; ceci confronte son rapport à ce que chaque fichier annonce, à l'identique :

    // attendu : MagicNumber          une ou plusieurs règles, séparées par des virgules

Un fichier fautif n'est jamais sans faute : detekt ne nomme pas un fichier où il n'a rien vu, et « lu, rien à dire »
passerait pour « pas lu ». `Silence.kt`, qui porte ce que nos réglages permettent, a donc une faute lui aussi. Et toute
règle réglée dans `detekt.yml` doit avoir la sienne : un réglage ajouté sans preuve échoue ici.

    ./gradlew detektFaults
    python3 tools/check-detekt-faults.py
    python3 tools/check-detekt-faults.py --self-test     contrôle négatif, sur des rapports fabriqués
"""

import argparse
import re
import sys
import xml.etree.ElementTree as ElementTree
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FAULTS = ROOT / "config" / "detekt" / "fautes"
CONFIG = ROOT / "config" / "detekt" / "detekt.yml"
REPORT = ROOT / "build" / "reports" / "detekt" / "faults.xml"

HEADER = re.compile(r"// attendu : (\w+(?:, \w+)*)")


def announced(sources: dict[str, str]) -> tuple[dict[str, set[str]], list[str]]:
    """Ce que chaque fichier fautif annonce dans sa première ligne ; et les fichiers qui n'annoncent rien."""
    rules, problems = {}, []
    for name, text in sources.items():
        header = HEADER.fullmatch(text.split("\n", 1)[0].strip())
        if header is None:
            problems.append(f"{name} : la première ligne ne dit pas ce qui est attendu")
            continue
        rules[name] = set(header.group(1).split(", "))
    return rules, problems


def reported(report: str) -> dict[str, set[str]]:
    """Les règles que detekt a signalées, par nom de fichier (rapport au format checkstyle)."""
    found: dict[str, set[str]] = {}
    for file in ElementTree.fromstring(report).iter("file"):
        name = re.split(r"[/\\]", file.get("name", ""))[-1]
        found.setdefault(name, set()).update(error.get("source", "").removeprefix("detekt.") for error in file.iter("error"))
    return found


def configured(config: str) -> set[str]:
    """Les règles que la configuration règle sans les éteindre : deux espaces, un nom, et leurs réglages dessous."""
    rules, current = set(), None
    for line in config.splitlines():
        line = re.sub(r"\s+#.*$", "", line).rstrip()
        rule = re.fullmatch(r"  ([A-Z]\w+):", line)
        if rule:
            current = rule.group(1)
            rules.add(current)
        elif re.fullmatch(r"\S.*", line):
            current = None
        elif current and line.strip() == "active: false":
            rules.discard(current)
    return rules


def compare(sources: dict[str, str], report: str, config: str) -> list[str]:
    expected, problems = announced(sources)
    found = reported(report)
    for name, rules in expected.items():
        seen = found.get(name, set())
        problems += [f"{name} : {rule} n'a pas signalé la faute" for rule in sorted(rules - seen)]
        problems += [f"{name} : {rule} n'était pas attendue" for rule in sorted(seen - rules)]
    problems += [f"{name} : signalé, mais absent des fichiers fautifs" for name in sorted(found.keys() - sources.keys())]
    proved = set().union(*expected.values())
    problems += [f"{rule} : réglée dans detekt.yml, sans fichier fautif" for rule in sorted(configured(config) - proved)]
    return problems


def self_test() -> int:
    """Chaque façon d'échouer, provoquée ; et d'abord un cas sain, sans lequel tout échouer passerait pour juste."""
    config = "style:\n  active: true\n  MagicNumber:\n    active: true\n  Off:\n    active: false\nformatting:\n  Wrapping:\n    max: 1\n"
    sources = {"A.kt": "// attendu : MagicNumber, Wrapping\n", "Silence.kt": "// attendu : MagicNumber\n"}

    def report(**files: list[str]) -> str:
        inside = "".join(
            f'<file name="C:\\faults/{name}.kt">' + "".join(f'<error source="detekt.{rule}"/>' for rule in rules) + "</file>"
            for name, rules in files.items())
        return f"<checkstyle>{inside}</checkstyle>"

    both, one = ["MagicNumber", "Wrapping"], ["MagicNumber"]
    sound = report(A=[*both, "MagicNumber"], Silence=one)
    cases = [
        ("cas sain", sources, sound, config, None),
        ("règle muette", sources, report(A=one, Silence=one), config, "Wrapping n'a pas signalé"),
        ("fichier non lu", sources, report(A=both), config, "Silence.kt : MagicNumber n'a pas signalé"),
        ("règle en trop", sources, report(A=[*both, "LongMethod"], Silence=one), config, "A.kt : LongMethod n'était pas"),
        ("faute sans annonce", {**sources, "B.kt": "// attendu : \n"}, sound, config, "B.kt : la première ligne"),
        ("sans en-tête", {**sources, "B.kt": "package b\n"}, sound, config, "B.kt : la première ligne"),
        ("fichier inconnu", sources, report(A=both, Silence=one, C=["LongMethod"]), config, "C.kt : signalé"),
        ("réglage sans preuve", sources, sound, config + "  Fresh:\n    max: 2\n", "Fresh : réglée"),
        ("réglage commenté", sources, sound, config + "  Fresh: # raison\n    max: 2\n", "Fresh : réglée"),
        ("règle éteinte et commentée", sources, sound, config + "  Off2: # raison\n    active: false # raison\n", None),
    ]
    failed = 0
    for name, files, xml, settings, cause in cases:
        problems = compare(files, xml, settings)
        held = not problems if cause is None else len(problems) == 1 and cause in problems[0]
        failed += not held
        print(f"  {'vu ' if held else 'RATÉ'} {name} : {problems or 'rien à redire'}")
    print(f"auto-test : {'ÉCHEC' if failed else 'RÉUSSI'}")
    return 1 if failed else 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Chaque règle de detekt signale sa faute, et rien d'autre.")
    parser.add_argument("--self-test", action="store_true", help="contrôle négatif sur des rapports fabriqués")
    if parser.parse_args().self_test:
        return self_test()
    if not REPORT.is_file():
        print(f"ERROR: rapport introuvable : {REPORT} (./gradlew detektFaults)")
        return 2
    sources = {file.name: file.read_text(encoding="utf-8") for file in sorted(FAULTS.rglob("*.kt"))}
    if not sources:
        print(f"ERROR: aucun fichier fautif dans {FAULTS}")
        return 2
    problems = compare(sources, REPORT.read_text(encoding="utf-8"), CONFIG.read_text(encoding="utf-8"))
    for problem in problems:
        print(f"ERROR: {problem}")
    if not problems:
        print(f"OK : {len(sources)} fichiers fautifs, chacun signalé comme il l'annonce")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
