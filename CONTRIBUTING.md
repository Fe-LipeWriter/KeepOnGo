# Contributing to KeepOnGo

Thank you for helping. KeepOnGo is a small Beta project; focused, well-described contributions are
the easiest to review.

## Good first contributions

- **Device reports:** does KeepOnGo install, keep agents alive in the background and resume sessions
  on your phone or tablet? Use the *Bug report* template and include the manufacturer, model,
  Android version and any battery settings you changed.
- **Translation review:** catalogs live in `android/app/src/main/assets/i18n/<tag>.tsv`
  (`source<TAB>translation`). Non-Portuguese translations were machine-generated and need native
  review. Keep placeholders such as `{0}` intact and do not translate brand names, commands, file
  names or model identifiers.
- **Documentation fixes.**

## Before opening a pull request

1. Open or comment on an issue for anything larger than a small fix, so the approach can be agreed.
2. Build and test on Android aarch64 (inside KeepOnGo or a compatible runtime):
   ```sh
   sh tools/run-tests.sh
   sh tools/build-apk.sh   # with YOUR own signing key; see docs/BUILD.md
   ```
3. Keep the app light: no AndroidX, no large libraries, no bundled fonts, no telemetry or analytics.
4. New user-visible strings: wrap them in `tr()` / `trn()` (the Portuguese source text is the key),
   run `python3 tools/i18n_extract.py` and add entries to every catalog; `I18nTest` reports missing
   keys.
5. New source files start with:
   ```
   // SPDX-License-Identifier: Apache-2.0
   // Copyright 2026 KeepOnGo contributors
   ```
6. Describe what you tested and on which device. Do not present logic tests as visual validation.

## Rules

- Never commit credentials, signing keys, tokens, personal data or logs that contain them.
- Do not add code that bypasses an agent vendor's authentication, scrapes private endpoints or
  exposes user credentials.
- Third-party code must have a compatible license and be added to `THIRD_PARTY_NOTICES.md`,
  `docs/LICENSING.md` and `android/app/src/main/assets/licenses/` when it ships in the APK. GPL/LGPL
  binaries also require the corresponding source in the release's source archive.

## License of contributions

By submitting a contribution you agree that it is licensed under the Apache License 2.0, as stated in
section 5 of the license, unless you explicitly state otherwise.

## Conduct

Be respectful and constructive. Harassment or discrimination is not tolerated; maintainers may remove
content or block participants who do not follow this.
