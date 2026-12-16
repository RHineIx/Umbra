# Contributing

## Submitting a configuration to the catalog

The official catalog lives at
<https://rhineix.github.io/Umbra/sources/catalog.json> and is built from
`docs/sources/` in this repository. There are two ways to add a configuration
(or update an existing one); both are reviewed by a maintainer before
anything is published.

### Option 1: request form (no Git needed)

1. In Umbra, export your configuration (**Custom hooks → your configuration
   → Export**).
2. Open an [**Add a configuration to the catalog**][form] issue and fill in
   the form, pasting the exported JSON.
3. A maintainer reviews the request. On approval, automation turns the issue
   into a pull request; once that PR is merged, the configuration is live in
   the catalog. To update a configuration later, submit the form again with
   the same configuration name and a higher configuration version.

### Option 2: pull request

1. Fork the repository and branch from `main` (catalog changes target
   `main` so they publish as soon as they merge).
2. Add the exported configuration as `docs/sources/<name>.json`.
3. Add a matching entry to `docs/sources/catalog.json` — same `name`,
   `apps` matching the configuration's `packages`, a `versionName`, and
   `downloadUrl` set to the file name.
4. Run the validator and make sure it passes:

   ```sh
   python3 tools/validate_catalog.py
   ```

5. Open the pull request. CI runs the same validation automatically.

### Rules

- Test the configuration on the app version you state, and make sure the
  target app still works with it enabled.
- Configurations must be exported Umbra JSON (`format: umbra.hooks`,
  `schemaVersion: 1`), at most 512KB and 256 rules — the app's own limits.
- One configuration per request/PR.
- Credit the original author in the notes if the configuration is not yours.

[form]: https://github.com/RHineIx/Umbra/issues/new?template=add-config.yml
