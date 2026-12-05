# clj-gi roadmap

Status as of the toggle-reference ownership work. Everything under "Done" has
tests; run them with `jolt run -m runner` (43 tests, 237 assertions) and, with
a display, `xvfb-run -a jolt run -m it.gtk-smoke` and `it.gtk-leaks`.

## Done

- GIR parsing (`gi.xml`, `gi.gir`) verified on 18 system GIR files.
- Naming rules (`gi.names`): `x?` for boolean getters, `x` for other getters,
  `verb!` for commands, `make` for constructors, plain kebab-case otherwise.
- Type descriptors and FFI signatures (`gi.types`): 99%+ of Gtk, Adw and Gio
  callables are expressible. "Expressible" is not "marshalled".
- Generator (`gi.gen`) for one type per namespace; Button and Window are
  generated and committed under `generated/`. Unsupported marshalling is
  skipped and listed at the end of each file.
- Native libraries come from `deps.edn` under `:jolt/native`.
- Ownership (`gi.object`, `gi.ownership`): toggle references, one canonical
  handle per object, main-thread release dispatcher.
- Signals (`gi.signal`): handlers owned by the handle; exceptions never reach C.

## Next: step 4, teach the generator about handles

Generated code still returns and accepts raw pointers. The ownership layer is
tested but unused by it.

1. **Object returns.** Wrap with `own/adopt` when the GIR return has
   `transfer=full`, with `own/acquire` when `transfer=none`. Nullable returns
   already map NULL to nil (both functions return nil for NULL).
2. **Object arguments.** Unwrap with `obj/ptr`, so a handle or a raw pointer
   both work. A raw pointer is borrowed.
3. **Transfer-full arguments.** Pass `(own/ref! x)`: C consumes that reference
   and the handle keeps its own.
4. **Signal handlers.** Pass handles, not raw pointers, for object arguments
   (`acquire`; costs one canonical-handle lookup per object argument).
5. **Constructors.** Floating widgets come back `transfer=none`, so they go
   through `acquire`, which sinks the floating reference.
6. Update `gi.gen` tests, regenerate Button and Window, rerun the GTK checks.

Then generate **`Gtk.Widget`** and decide how inheritance is exposed. The
open question is whether `gtk.button` re-exports widget functions, or callers
use `gtk.widget/show!` on a button handle. `gi.gir/parent-chain` already gives
the ancestry; interfaces (`Gtk.Buildable`, `Gtk.Actionable`) need the same
treatment.

## After that

- **Enums and flags:** keyword tables, so `(set-orientation! w :vertical)`
  works. Today they are plain integers.
- **Properties:** `(prop w :label)` / `(set-prop! w :label "x")` over
  `g_object_get_property`/`set_property`, with `GValue` marshalling. Generated
  accessors cover most uses, but properties give a uniform path.
- **Callbacks with user_data and destroy notify** (GIR scopes `call`, `async`,
  `notified`). Signals do not cover these.
- **Arrays and GLib containers** (`GList`, `GSList`, `GHashTable`): recognised
  by `gi.types`, not yet marshalled.
- **Unions:** `<union>` elements are not parsed (12 in the system GIR files),
  so types that refer to them are reported as unknown.
- **Struct by value** (24 Gtk and 17 Gio callables): skipped. Jolt has
  `layout`, which may make them possible.
- **`inout` parameters:** rejected for now.
- **Adw:** `Adw.Application`, `ToolbarView`, `HeaderBar`, `StatusPage`,
  `Toast`, `ToastOverlay`, enough to run the toast example.
- **Namespace-level generation:** constants, enum definitions, free functions,
  and a command that generates a whole namespace in one go.
- **Support matrix:** a generated table of which GIR constructs are understood,
  implemented, or unsupported (the numbers already exist in `dev/typestats.clj`).

## Open questions and known limitations

- **Ancestor capture.** A descendant's handler that captures an *ancestor's*
  handle forms a cycle through C that the collector cannot see; the pair
  stays alive until `g_object_run_dispose` runs on the ancestor
  (`test/it/gtk_leaks.clj` pins this). Is running dispose safe in general, and
  should `window/destroy!` do it for the user?
- **Collected-handle race.** If a handle is collected and C takes a new
  reference to the object before anything acquires a new handle, the old
  handlers are lost. PyGObject has the same edge case.
- **Raw pointers pin.** Connecting a signal through a raw pointer pins its
  handle for the life of the process (a raw pointer carries no lifetime).
- **Not yet tested:** behaviour inside a running `g_application_run`; whether
  the queue-and-idle release holds up under load; platforms other than x86-64
  Linux.
- **XML.** `gi.xml` is hand-written and parses every system GIR file tried.
  `jolt-lang/xml` (libxml2-based) is an alternative: less code, one more
  native dependency. Undecided.
- **`filename` strings** are treated as UTF-8; GLib filename encoding can differ.
- **GError layout** is read at fixed offsets (stable public ABI, but could be
  derived from a layout).
- **Relationship to glimmer / glimmer-gtk / glitter.** They appear to
  hand-write their own GTK bindings and add reactive UI on top. clj-gi aims to
  be the broad, generated low-level layer underneath; not yet verified against
  their code.
- **Packaging.** Meson, Flatpak and gresource notes are in the conversation
  history, not here yet. The Flatpak build is the riskiest part (offline
  dependency resolution for `jolt build`).

## Conventions worth keeping

- Commands return their first argument, so calls chain with `->`.
- Out-parameters become return values (one bare, several as a vector).
- `GError**` becomes an exception: `ex-data` is `{:type :gi/gerror :domain .. :code ..}`.
- Generated namespaces exclude `clojure.core` names they shadow and are meant
  to be used through an alias (`gtk.widget/name`, not `:refer`).
- Generated files are committed and carry a header saying which library they
  need under `:jolt/native`.
