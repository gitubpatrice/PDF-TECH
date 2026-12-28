#!/usr/bin/env python3
# Recopié de l'outillage du portefeuille Files Tech (`chercher_annulation_avalee.py`, version du 2026-12-03), le
# 2026-12-08 (D-016) ; adapté le 2026-12-28 : un `catch` annoté, ou à virgule finale, se lit aussi. En CI de PDF Tech, il est BLOQUANT (docs/03-ARCHITECTURE.md §13, R-22) : sur
# un code neuf, un candidat FORT se corrige, il n'y a pas de liste d'exceptions.
"""Cherche les CancellationException avalées : `runCatching { }` ou `catch` large autour d'un appel suspendu.

Usage
-----
    python -I -X utf8 chercher_annulation_avalee.py <dépôt ou dossier> [...] [--faibles] [--chemins src/main]

Pourquoi
--------
Un `runCatching { appelSuspendu() }`, ou un `catch (e: Exception)` autour d'un appel suspendu,
attrape aussi la CancellationException : la coroutine annulée continue comme si de rien n'était
(écran quitté qui écrit encore, travail relancé après une annulation, état incohérent). detekt a
une règle pour ça, SuspendFunSwallowedCancellation, mais elle exige la résolution de types, et sous
AGP 9 detekt 1.23.8 ne crée aucune tâche par variante : elle ne tourne JAMAIS (mesuré sur App
Manager et Agenda, noté dans config/detekt/detekt.yml de RFT et d'App Manager). Ce script comble le
trou par une heuristique, sans types.

Ce qu'il signale
----------------
- `runCatching { … }` dont le corps appelle une fonction suspendue, sans `.getOrThrow()` ni mention
  de CancellationException / ensureActive dans la chaîne qui suit ;
- `catch (e: Exception | Throwable | RuntimeException | IllegalStateException)` — la
  CancellationException de la JVM hérite d'IllegalStateException — derrière un `try` qui appelle
  une fonction suspendue, sans `catch (… CancellationException)` avant lui, et dont le corps ne
  relance rien (`throw e`, CancellationException, ensureActive).
Les corps de `launch { }`, `async { }` imbriqués sont retirés avant l'analyse : ils tournent ailleurs.
Chaînes et commentaires sont blanchis.

Fonction suspendue = déclarée `suspend fun` dans les fichiers analysés (FORT, sauf si le même nom
est aussi déclaré sans `suspend` : AMBIGU), ou API de kotlinx.coroutines sans homonyme courant
(delay, withContext… : FORT), ou nom d'API courant ailleurs (first, collect, emit, send… : FAIBLE,
affichés avec --faibles).

Ce n'est PAS une garde : c'est une liste de CANDIDATS à relire. Un appel suspendu qui ne peut pas
être annulé (NonCancellable, portée déjà terminée) est un faux positif ; un appel par référence ou
via une fonction non suspendue qui lance une coroutine n'est pas vu.

Code de sortie : 0 aucun candidat FORT ; 1 au moins un ; 2 erreur d'usage.
"""

from __future__ import annotations

import argparse
import re
import sys
from collections import defaultdict
from pathlib import Path

# API kotlinx.coroutines / Room / DataStore sans homonyme courant hors coroutines.
API_FORTE = {
    "delay", "withContext", "withTimeout", "withTimeoutOrNull", "yield", "awaitCancellation",
    "coroutineScope", "supervisorScope", "awaitAll", "joinAll", "suspendCancellableCoroutine",
    "suspendCoroutine", "withLock", "withPermit", "emitAll", "collectLatest", "withTransaction",
    "updateData", "awaitClose", "produceIn", "receiveCatching", "sendCatching",
}
# Suspendues dans kotlinx, mais homonymes de fonctions ordinaires (List.first, Job.join…).
API_FAIBLE = {"first", "firstOrNull", "single", "singleOrNull", "toList", "last", "collect", "emit",
              "send", "receive", "await", "join", "fold", "reduce", "count", "edit"}
TYPES_LARGES = {"Exception", "Throwable", "RuntimeException", "IllegalStateException",
                "kotlin.Exception", "kotlin.Throwable", "java.lang.Exception", "java.lang.Throwable",
                "java.lang.RuntimeException", "java.lang.IllegalStateException"}
# Noms de méthodes ordinaires du JDK / d'Android (flux, fichiers, ContentResolver, collections)
# qu'un DAO déclare aussi en `suspend` : sur un receveur quelconque, l'homonyme ordinaire est le cas
# courant.
NOMS_COMMUNS = {"write", "read", "delete", "close", "flush", "get", "put", "set", "add", "remove", "count",
                "update", "insert", "copy", "open", "clear", "contains", "size", "start", "stop", "run",
                "execute", "replace", "exists", "create", "query", "load", "save", "use", "list", "sync",
                "commit", "apply", "readText", "writeText", "readBytes", "writeBytes", "cancel", "post",
                "submit", "decode", "encode", "parse", "map", "filter", "lock", "unlock", "check"}
RECEVEURS_SUSPENDUS = re.compile(r"(?i)(dao|repository|repo|store|usecase|useCase)$")
GESTION = re.compile(r"CancellationException|ensureActive|throwIfCancel|rethrow", re.I)

DECL_SUSPEND = re.compile(r"\bsuspend\s+(?:(?:inline|operator|override|tailrec|infix|private|internal|public|protected)\s+)*"
                          r"fun\s+(?:<[^>]*>\s*)?(?:[\w.?<>]+\.)?(\w+)\s*\(")
INVOKE_SUSPEND = re.compile(r"\b(?:suspend\s+(?:override\s+)?operator|operator\s+suspend)\s+fun\s+invoke\b")
DECL_FUN = re.compile(r"\bfun\s+(?:<[^>]*>\s*)?(?:[\w.?<>]+\.)?(\w+)\s*\(")


def blanchir(src: str) -> str:
    """Remplace commentaires et littéraux par des espaces, en gardant longueurs et sauts de ligne."""
    out = list(src)
    i, n = 0, len(src)

    def vider(a: int, b: int) -> None:
        for k in range(a, min(b, n)):
            if out[k] != "\n":
                out[k] = " "

    while i < n:
        if src.startswith("//", i):
            j = src.find("\n", i)
            j = n if j < 0 else j
            vider(i, j)
            i = j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            j = n if j < 0 else j + 2
            vider(i, j)
            i = j
        elif src.startswith('"""', i):
            j = src.find('"""', i + 3)
            j = n if j < 0 else j + 3
            vider(i + 1, j - 1)
            i = j
        elif src[i] == '"':
            j = i + 1
            while j < n and src[j] != '"' and src[j] != "\n":
                j += 2 if src[j] == "\\" else 1
            vider(i + 1, j)
            i = j + 1
        elif src[i] == "'" and i + 2 < n and (src[i + 2] == "'" or (src[i + 1] == "\\" and i + 3 < n)):
            # 'a', '\n', 'A', et '\'' dont la quote échappée n'est pas la fermante.
            j = src.find("'", i + 3 if src[i + 1] == "\\" and src[i + 2] == "'" else (i + 2 if src[i + 1] == "\\" else i + 1))
            j = n if j < 0 else j
            vider(i + 1, j)
            i = j + 1
        else:
            i += 1
    return "".join(out)


def fin_accolade(s: str, ouvrante: int) -> int:
    """Index de l'accolade fermante qui répond à s[ouvrante] == '{' (texte déjà blanchi)."""
    prof = 0
    for k in range(ouvrante, len(s)):
        if s[k] == "{":
            prof += 1
        elif s[k] == "}":
            prof -= 1
            if prof == 0:
                return k
    return len(s) - 1


def fin_parenthese(s: str, ouvrante: int) -> int:
    prof = 0
    for k in range(ouvrante, len(s)):
        if s[k] == "(":
            prof += 1
        elif s[k] == ")":
            prof -= 1
            if prof == 0:
                return k
    return len(s) - 1


def chaine_apres(s: str, k: int) -> str:
    """Les appels chaînés qui suivent s[k] : `.onFailure { … }.getOrNull()` etc., et rien d'autre."""
    i = k
    while True:
        m = re.match(r"\s*\??\.\s*\w+", s[i:])
        if not m:
            return s[k:i]
        i += m.end()
        p = re.match(r"\s*\(", s[i:])
        if p:
            i = fin_parenthese(s, i + p.end() - 1) + 1
        a = re.match(r"\s*\{", s[i:])
        if a:
            i = fin_accolade(s, i + a.end() - 1) + 1


def sans_coroutines_lancees(corps: str) -> str:
    """Retire les corps de launch { } / async { } imbriqués : ils ne tournent pas dans ce try."""
    res = corps
    for m in reversed(list(re.finditer(r"\b(?:launch|async)\s*(?:\([^)]*\)\s*)?\{", corps))):
        a = m.end() - 1
        b = fin_accolade(corps, a)
        res = res[:a + 1] + " " * (b - a - 1) + res[b:]
    return res


def appels(corps: str, noms: set[str]) -> dict[str, bool]:
    """Noms appelés dans le corps → True si CHAQUE appel est qualifié par un receveur ordinaire
    (`out.write(…)`), False si l'un au moins est nu ou porté par un DAO / dépôt / cas d'usage."""
    trouves: dict[str, bool] = {}
    for m in re.finditer(r"(?<![\w$])(\w+)\s*(?:\(|\{)", corps):
        nom = m.group(1)
        if nom not in noms or corps[max(0, m.start() - 4):m.start()].endswith("fun "):
            continue
        r = re.search(r"(\w+)?\s*\??\.\s*$", corps[max(0, m.start() - 80):m.start()])
        ordinaire = bool(r) and not (r.group(1) and RECEVEURS_SUSPENDUS.search(r.group(1)))
        trouves[nom] = trouves.get(nom, True) and ordinaire
    return trouves


def classer(vus: dict[str, bool], forts: set[str]) -> tuple[list[str], list[str]]:
    """Un nom banal du JDK (`write`, `delete`…) appelé seulement sur un receveur ordinaire est
    l'homonyme JDK le plus souvent (Agenda, `out.write(bytes)` sur un OutputStream) : FAIBLE."""
    f = sorted(n for n, qualifie in vus.items() if n in forts and not (qualifie and n in NOMS_COMMUNS))
    return f, sorted(set(vus) - set(f))


def ligne_de(s: str, index: int) -> int:
    return s.count("\n", 0, index) + 1


def analyser(fichiers: list[Path]) -> tuple[list[dict], dict]:
    sources = {}
    suspend_noms: set[str] = set()
    autres_noms: set[str] = set()
    classes_invoke: set[str] = set()
    for f in fichiers:
        try:
            brut = f.read_text(encoding="utf-8", errors="replace")
        except OSError:
            continue
        b = blanchir(brut)
        sources[f] = (brut, b)
        for m in DECL_SUSPEND.finditer(b):
            suspend_noms.add(m.group(1))
        for m in DECL_FUN.finditer(b):
            debut = b.rfind("\n", 0, m.start()) + 1
            if "suspend" not in b[debut:m.start()]:
                autres_noms.add(m.group(1))
        # Cas d'usage appelés comme des fonctions : `purge(…)` sur un `val purge: XUseCase` dont la
        # classe déclare `suspend operator fun invoke` (App Manager 290a84f, manqué sans cela).
        for m in INVOKE_SUSPEND.finditer(b):
            classes = list(re.finditer(r"\b(?:class|object|interface)\s+(\w+)", b[:m.start()]))
            if classes:
                classes_invoke.add(classes[-1].group(1))
    # `invoke` se voit par les variables typées (plus bas) ; nu, il désignerait aussi tout lambda.
    suspend_noms.discard("invoke")
    ambigus = suspend_noms & autres_noms
    forts = (suspend_noms - ambigus) | API_FORTE
    faibles = ambigus | API_FAIBLE

    candidats = []
    for f, (brut, b) in sources.items():
        # Noms qui, dans CE fichier, désignent un appelable suspendu : variable typée par une classe à
        # `invoke` suspendu, ou par un type fonction `suspend (…) -> …`.
        locaux = {m.group(1) for m in re.finditer(r"\b(\w+)\s*:\s*(?:[\w.]+\.)?(\w+)\b", b)
                  if m.group(2) in classes_invoke}
        locaux |= {m.group(1) for m in re.finditer(r"\b(\w+)\s*:\s*\(?\s*suspend\s*(?:[\w.<>]+\.)?\(", b)}
        forts_f = forts | locaux
        tous_f = forts_f | faibles
        # runCatching { … }
        for m in re.finditer(r"\brunCatching\s*\{", b):
            a = m.end() - 1
            z = fin_accolade(b, a)
            corps = sans_coroutines_lancees(b[a + 1:z])
            vus = appels(corps, tous_f)
            if not vus:
                continue
            chaine = chaine_apres(b, z + 1)
            if re.search(r"\.\s*getOrThrow\s*\(", chaine) or GESTION.search(chaine) or GESTION.search(corps):
                continue
            fo, fa = classer(vus, forts_f)
            candidats.append(dict(fichier=f, ligne=ligne_de(b, m.start()), forme="runCatching", forts=fo, faibles=fa))
        # try { … } catch (…) { … }
        for m in re.finditer(r"\btry\s*\{", b):
            a = m.end() - 1
            z = fin_accolade(b, a)
            corps = sans_coroutines_lancees(b[a + 1:z])
            vus = appels(corps, tous_f)
            if not vus:
                continue
            pos = z + 1
            annulation_deja = False
            while True:
                c = re.match(r"\s*catch\s*\(\s*(?:@[\w.]+\s*(?:\([^()]*\)\s*)?)*(\w+)\s*:\s*([\w.]+)\s*,?\s*\)\s*\{", b[pos:])
                if not c:
                    break
                ca = pos + c.end() - 1
                cz = fin_accolade(b, ca)
                type_ = c.group(2)
                corps_catch = b[ca + 1:cz]
                if type_.endswith("CancellationException"):
                    annulation_deja = True
                elif type_ in TYPES_LARGES and not annulation_deja:
                    relance = re.search(rf"\bthrow\s+{re.escape(c.group(1))}\b", corps_catch) or GESTION.search(corps_catch)
                    if not relance:
                        fo, fa = classer(vus, forts_f)
                        candidats.append(dict(fichier=f, ligne=ligne_de(b, pos + c.start() + c.group(0).find("catch")),
                                              forme=f"catch ({type_})", forts=fo, faibles=fa))
                pos = cz + 1
    stats = {"fichiers": len(sources), "suspend": len(suspend_noms), "ambigus": sorted(ambigus)}
    return candidats, stats


CAS_PLANTES = '''package essai
class Depot {
    suspend fun charger(): Int = 1
    fun ordinaire(): Int = 2
    suspend fun cas01() { runCatching { charger() } }
    suspend fun cas02() { try { delay(10) } catch (e: Exception) { log(e) } }
    suspend fun cas03() { runCatching { charger() }.onFailure { if (it is CancellationException) throw it } }
    suspend fun cas04() { try { charger() } catch (e: CancellationException) { throw e } catch (e: Exception) { log(e) } }
    suspend fun cas05() { try { charger() } catch (e: Exception) { if (e is CancellationException) throw e } }
    fun cas06() { runCatching { ordinaire() } }
    fun cas07() { runCatching { scope.launch { delay(1) } } }
    suspend fun cas08() { try { withContext(io) { charger() } } catch (e: IllegalStateException) { log(e) } }
    suspend fun cas09() { val x = runCatching { charger() }.getOrThrow() }
    fun cas10() { val s = "runCatching { charger() }" }
    suspend fun cas11() { try { flux.first() } catch (e: Throwable) { log(e) } }
    suspend fun cas12() { try { charger() } catch (e: IOException) { log(e) } }
    suspend fun cas13() {
        // runCatching { charger() } en commentaire
        try {
            charger()
        } catch (t: Throwable) {
            coroutineContext.ensureActive()
        }
    }
    suspend fun cas14() {
        val r = runCatching {
            charger()
        }
        r.onFailure { log(it) }
    }
}
class PurgeUseCase { suspend operator fun invoke(jours: Int) {} }
class Travail(private val purge: PurgeUseCase, private val bloc: suspend () -> Unit) {
    suspend fun cas15() { runCatching { purge(3) }.onFailure { log(it) } }
    suspend fun cas16() { runCatching { bloc() } }
    suspend fun cas17() { try { purge(4) } catch (@Suppress("Trop") e: Exception,) { log(e) } }
}
'''
# (ligne, forme, niveau) attendus ; tout le reste doit rester muet.
ATTENDUS = {(5, "runCatching", "FORT"), (6, "catch (Exception)", "FORT"), (12, "catch (IllegalStateException)", "FORT"),
            (15, "catch (Throwable)", "faible"), (26, "runCatching", "FORT"), (34, "runCatching", "FORT"),
            (35, "runCatching", "FORT"), (36, "catch (Exception)", "FORT")}


def auto_test() -> int:
    import tempfile
    with tempfile.TemporaryDirectory() as d:
        f = Path(d) / "Cas.kt"
        f.write_text(CAS_PLANTES, encoding="utf-8")
        candidats, _ = analyser([f])
    obtenus = {(c["ligne"], c["forme"], "FORT" if c["forts"] else "faible") for c in candidats}
    for x in sorted(obtenus | ATTENDUS):
        etat = "OK    " if x in obtenus and x in ATTENDUS else ("MANQUÉ" if x in ATTENDUS else "EN TROP")
        print(f"   {etat} ligne {x[0]:2} {x[1]} [{x[2]}]")
    ok = obtenus == ATTENDUS
    print(f"auto-test : {'RÉUSSI' if ok else 'ÉCHEC'} ({len(ATTENDUS)} attendus, {len(obtenus)} obtenus)")
    return 0 if ok else 1


def main() -> int:
    if "--auto-test" in sys.argv:
        return auto_test()
    p = argparse.ArgumentParser(description="Candidats CancellationException avalée (runCatching / catch large).")
    p.add_argument("racines", nargs="+", type=Path)
    p.add_argument("--faibles", action="store_true", help="afficher aussi les candidats FAIBLES (noms ambigus)")
    p.add_argument("--chemins", default="src/main", help="ne garder que les fichiers dont le chemin contient ceci "
                                                          "(défaut : src/main ; '' pour tout)")
    a = p.parse_args()
    code_sortie = 0
    for racine in a.racines:
        if not racine.exists():
            print(f"introuvable : {racine}")
            return 2
        if racine.is_file():
            fichiers = [racine]
        else:
            fichiers = sorted(f for f in racine.rglob("*.kt")
                              if "build" not in f.parts and ".gradle" not in f.parts
                              and (not a.chemins or a.chemins in f.as_posix()))
        candidats, stats = analyser(fichiers)
        forts = [c for c in candidats if c["forts"]]
        faibles = [c for c in candidats if not c["forts"]]
        print(f"== {racine} — {stats['fichiers']} fichiers, {stats['suspend']} fonctions suspend déclarées, "
              f"{len(forts)} candidat(s) FORT(S), {len(faibles)} FAIBLE(S)")
        if stats["ambigus"]:
            print(f"   noms déclarés suspend ET non suspend (traités comme faibles) : {', '.join(stats['ambigus'][:15])}"
                  + (" …" if len(stats["ambigus"]) > 15 else ""))
        par_fichier = defaultdict(list)
        for c in forts + (faibles if a.faibles else []):
            par_fichier[c["fichier"]].append(c)
        for f in sorted(par_fichier):
            rel = f.relative_to(racine) if racine.is_dir() else f.name
            for c in sorted(par_fichier[f], key=lambda x: x["ligne"]):
                niveau = "FORT  " if c["forts"] else "faible"
                noms = ", ".join(c["forts"] + [n + "?" for n in c["faibles"]])
                print(f"   {niveau} {rel}:{c['ligne']}  {c['forme']}  → {noms}")
        if forts:
            code_sortie = 1
        print()
    return code_sortie


if __name__ == "__main__":
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.exit(main())
