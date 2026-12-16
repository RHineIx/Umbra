# Custom hooks runtime

The custom-hook engine installs user configurations in the target process.
A bad rule never aborts its siblings, and the JSON format stays at
`umbra.hooks` schema version 1.

## Lookup

- `AUTO` narrows gradually: exact, then the text literal inside the named
  class, then that literal anywhere in the APK, then the full signature.
  The class-scoped text step runs before the APK-wide one because it is
  cheaper and less likely to select an unrelated method sharing the string.
- Exact lookup without opcodes uses reflection and walks the superclass
  chain, so a method the named class inherits can be hooked. The nearest
  declaration shadows an inherited overload with the same signature,
  matching virtual dispatch. The rule preview resolves exact rules the
  same way, so preview and runtime agree.
- One compiled matcher backs DexKit results, reflected methods and the
  method cache. The parameter list, return type and count are parsed once
  per rule instead of once per candidate.
- A step that matches too many methods (over 512 raw DexKit results, or
  over 128 selected with `ALL`) is reported as such. In an `AUTO` chain a
  later, narrower step may still succeed; if none does, the final log line
  keeps the rejection reason instead of reporting zero candidates.

## Execution

Actions are parsed and validated once, while the rule is installed:

- `FIELDS` resolves its static boolean fields (through the superclass
  chain, nearest declaration winning) and parses the assigned values.
- `ARGUMENTS` / `BEFORE` parse the JSON object and convert every
  replacement to its parameter type.
- `AFTER` parses the result value, or resolves the single matching
  constructor and converts its arguments; each call only constructs a
  fresh instance.
- Constant actions (`SKIP`, `NULL`, `TRUE`, `FALSE`, `INT`, `LONG`,
  `TEXT`) carry their pre-validated value.

An invalid action therefore fails at install time with a `skipped` log
line, instead of falling back silently on every intercepted call. The
intercepted call itself does no JSON parsing, field lookup, constructor
search or type conversion. A runtime failure while applying `FIELDS` or
constructing an `AFTER` result still falls back to the original behavior
and is reported once per rule.

## Method cache

- One slot per configuration id and rule position, inside the target
  app's data directory. Keying by configuration and rule names let two
  configurations sharing those names overwrite each other and rescan on
  every start.
- The identity inside the file still binds the APK files (path, length,
  modification time for base and splits) and the full rule definition, so
  an app update or a rule edit rescans. Reordering rules costs one rescan.
- A resolution is cached only after every selected method installed.
  Caching a partial result would freeze a transient failure, or a method
  already owned by another rule, until the APK or rule changed.
- Cache reads are bounded to 64 KB and duplicate entries are rejected,
  because the file lives in the target app's own data directory.
- Existing caches from the previous slot scheme are ignored, so the first
  start after upgrading rescans each rule once.

## Verification

JVM tests cover exact signature filtering, consecutive parameters,
inherited and shadowed exact lookup, field resolution through the
hierarchy, prepare-time argument validation, the `AUTO` step order, and
the too-many-matches limit. Actual installation, first use and behavior
in a target app still require device testing with LSP Logs filtered by
`Umbra-CustomHooks`.

## Module updates and hot reload

The cache identity deliberately excludes the Umbra version, so updating the
module does not invalidate target caches. The cache file lives in the target
app's data directory and survives reboots; clearing the target's data or
uninstalling it removes the cache.

Hooks live in the target process, so a module update only takes effect when
that process restarts or the framework hot-reloads the module into it.
Umbra declares `autoHotReload` and implements both halves: the old
generation detaches in `onHotReloading`, and the new generation reinstalls
built-in hooks, custom hooks and the Play hook in `onHotReloaded` against
the live Application instead of waiting for `Application.attach`, which
already fired. Values a target read and cached during its own startup
(for example Gboard flag decisions) can still require a target restart.

## Constructors, conditions, trace and new actions (3.12.0)

Rules may target constructors (`targetKind: CONSTRUCTOR`) with field and
argument actions only; a constructor is never skipped or replaced. New
return actions cover float, double, byte, short and char (including boxed
types). FIELDS assignments accept any JSON scalar and apply to static or
instance fields. An optional `condition` (`{"index":0,"equals":value}`)
runs the action only when that argument matches; otherwise the original
call proceeds untouched. `trace: true` logs every hit with argument
summaries for discovery. Rules can be disabled individually (`enabled`),
and a configuration can restrict itself to the target's main process
(`mainProcessOnly`). All new fields are optional in schema v1, so older
configurations keep working unchanged.
