# Translating PDF Tech

PDF Tech 2 ships in seven languages: **English**, **French**, **German**, **Italian**, **Spanish**, **Brazilian
Portuguese** and **Dutch**. The source text, which is authoritative, is the **French** one; **English** is the
fallback a phone in any other language sees. The Brazilian Portuguese and Dutch texts are assisted translations,
not yet reviewed by a native speaker.

Adapted from the guide of Read Files Tech (`TRANSLATING.md`, commit `3f474a8`).

## Where the texts live

- The app: `app/src/main/res/values/strings.xml` (English) and `values-fr/`, `values-de/`, `values-it/`,
  `values-es/`, `values-pt-rBR/`, `values-nl/`.
- The engine holds no text at all: it returns codes, which the app turns into words. A new message is a new
  string resource, in every language.
- Texts written INTO a PDF (page numbers, stamps, default titles) follow the language of the app and live in the
  same resources.

## Adding a language

The translated folders **are** the list of languages. `app/build.gradle.kts` reads every `values-XX/` or
`values-XX-rYY/` folder that carries a `strings.xml`, and from that one list:

- keeps the language in the APK (`localeFilters`: a language missing there would be stripped from the APK without
  an error, and the app would stay in English);
- offers it in the per-app language picker of Android 13+ (`generateLocaleConfig`).

So adding a language is:

1. `app/src/main/res/values-XX/strings.xml` (or `values-XX-rYY/` for a regional variant), with every key of the
   English file except those marked `translatable="false"`.
2. The plural categories of the language in `CLDR_QUANTITIES`, in `tools/check-translations.py`: the check fails on
   a language it does not know, and on a language of that table whose folder is gone.
3. Its store listing under `fastlane/metadata/android/<locale>/`, once the listings exist.

## Rules that are not style preferences

- **Format arguments** (`%1$s`, `%2$d`, `%%`): the same set as English, key by key. Their order may change; that is
  what `1$` and `2$` are for. A lost or invented argument crashes the screen. In a text that has arguments, a
  percent sign is written `%%`.
- **Escaping**: an apostrophe is `\'` and a straight double quote is `\"`, or use the typographic characters of the
  language (French uses `’`), which need no escaping. An unescaped straight double quote is silently removed.
- **Plurals**: every quantity the language requires: `one`/`other` in English, German and Dutch;
  `one`/`many`/`other` in French, Italian, Spanish and Brazilian Portuguese (`many` is the form for millions).
- **Register**: *vous*, *Sie*, *Lei*, *usted*, *você*, and *je* in Dutch, as in the other Files Tech apps.

## The check

```
python3 tools/check-translations-negative-control.py
python3 tools/check-translations.py
```

The first proves that the second still fails on each defect it exists for; the second checks the real files. Both
run in the CI before anything is compiled.
