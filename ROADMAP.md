# Tapi roadmap

Status as of structs and unions. Everything under "Done"
has tests; run them with `jolt run -m runner` (112 tests, 6796 assertions) and,
with a display, `jolt run -m it.gtk-smoke` (158 checks), `it.gtk-leaks`
(41 checks), `it.gtk-callbacks` (40 checks), `it.gtk-classes` (11 checks),
`it.gtk-actions` (49 checks), `it.gtk-structs` (26 checks),
`it.gtk-containers` (20 checks) and `it.gtk-cairo` (43 checks); prefix
`xvfb-run -a` when there is no display.

## Done

- GIR parsing (`tapi.xml`, `tapi.gir`) verified on 18 system GIR files.
- Naming rules (`tapi.names`): `x?` for boolean getters (`is_x` keeps its
  prefix: `is-x?`), `x` for other getters,
  `verb!` for commands, `make` for constructors, plain kebab-case otherwise.
- Type descriptors and FFI signatures (`tapi.types`): 99%+ of Gtk, Adw and Gio
  callables are expressible. "Expressible" is not "marshalled".
- Generator (`tapi.gen`) for one type per namespace; Button, Window and Widget
  are generated and committed under `generated/`. Unsupported marshalling is
  skipped and listed at the end of each file.
- Native libraries come from `deps.edn` under `:jolt/native`.
- Ownership (`tapi.object`, `tapi.ownership`): toggle references, one canonical
  handle per object, main-thread release dispatcher.
- Signals (`tapi.signal`): handlers owned by the handle; exceptions never reach C.
- Binding overhead measured against C, PyGObject and gjs (`dev/bench*`,
  `dev/BENCH_NOTES.md`). Calls are 8-17x faster than PyGObject and gjs, and
  widget creation matches them. Signals cache one foreign-callable per C
  signature and dispatch through fixed-arity handlers: emit 2.7 -> 1.8 µs,
  connect 1.28 ms -> 2.6 µs.
- No `eval` at run time: signal descriptors are built with the
  `tapi.signal/sig` macro, which makes each C signature's callable at compile
  time. `jolt build --closed-world` can tree-shake a Tapi app, and a
  minimal one (`dev/size_probe.clj`) builds to 8.7 MB with `--opt
  --closed-world --boot small`, down from 17.1 MB.
- Stress application, first version (`examples/stress.clj`): inside a
  running Gtk.Application, ticks on GTK's thread churn windows (handlers
  capturing the window), list rows (Delete buttons capturing row and list;
  removal by handler, `list-box/remove!` and `remove-all!`) and box
  children (append + remove pairs, reparenting, buttons left in a box with
  no handle), with property changes and notify handlers. Samples taken at
  the same point of each cycle after forced collections must be equal for
  `tapi.ownership/stats` (handles, toggle references, rooting, pinned,
  pending), the handler registry and the created-but-not-finalized
  GObjects (counted with `g_object_weak_ref`); after teardown all return to
  the baseline. Every click must reach its handler. RSS is reported, not
  checked. 10 minutes: 112,720 ticks, 1.25 million clicks, every
  check passes. Sections can run alone (`jolt run -m stress 120 rows`).
  RSS is flat under Xvfb (all sections, 3 minutes: 222 -> 222 MB). Under
  GTK's Broadway backend it grows about 6 KB per window opened, plain C
  included (30,000 windows: 77 -> 243 MB), so judge memory under Xvfb or a
  real display. Buttons are clicked with
  `g_signal_emit_by_name`: GTK 4's `gtk_widget_activate` emits `clicked`
  from a 250 ms timeout.
- GLib structures as Jolt layouts (`tapi.abi`): GTypeInstance, GTypeClass,
  GValue (with its data union), GError, GEnumValue/GFlagsValue,
  GEnumClass/GFlagsClass, GParamSpec and its ten numeric subclasses. No
  hand-written offset or pointer size is left in the runtime.
  `test/tapi/abi_test.clj` checks every size and field offset against
  libgirepository-2.0's typelib data (it fails on a wrong field type).
  Hot paths read with a type and an offset resolved from the layout at load
  time: a read through `place` or `read-field` costs about 190 ns, which
  tripled a generated call on a raw pointer (184 -> 562 ns). With offsets,
  `prop/get`, `prop/set!` and raw-pointer calls measure the same as before.
  Spike: unions inside structs and arrays of unions work; a nested struct
  must be written out literally (a macro splices GParamSpec into its
  subclasses); bitfields are not supported (Open questions).
- Callbacks (`tapi.callback`): a callback parameter takes a plain Clojure
  function (or nil where GIR allows it). One C function pointer per
  callback signature, built at compile time by the `cb` macro (like
  `signal/sig`, no `eval`); user_data is a registry id, so a function is
  found without per-call compilation. Lifetime follows the GIR scope:
  `call` until the C call returns, `async` until its one call, `notified`
  until GLib's destroy notify, `forever` for good. A `notified` callback of
  a GObject method is owned by that object's handle, as signal handlers
  are, so a factory that captures its own list box is freed with it.
  Results C takes ownership of get a reference (objects) or a `g_strdup`
  copy (strings). Exceptions go to `callback/on-error`; C gets zero. The
  user_data argument of a callback type is the one GIR marks with
  `closure`, else the last `gpointer` (GAsyncReadyCallback is unmarked).
  Tested with real GTK and Gio inside an application
  (`it.gtk-callbacks`: list store sort, `bind-model!`, tick callbacks,
  `query-info-async!`, errors, nil) and a stress section (sort,
  `bind-model!` churn, an async call per cycle; the callback registry
  stays flat). SUPPORT.md: Gtk 94.4% -> 96.1% of callables, Gio 83.3% ->
  90.5%, GLib 81.1% -> 84.2%; callback items 321 -> about 70. New
  bindings: Gtk.FileDialog, Gtk.StringObject, Gio.File, Gio.FileInfo,
  Gio.ListStore, Gio.ListModel, Gio.AsyncResult, Gio.Cancellable. The
  stress application's settle! now collects until nothing is released:
  releases chain (a list box, then its model, then the model's items).
- Free functions and `gtype`. Functions of no type are generated, grouped
  by the C header that declares them, as the C documentation groups them:
  `glib.functions.main` (gmain.h: timeouts, idles, sources, the main
  loop), `glib.functions.unicode`, `gtk.functions.show`, ... One namespace
  for all of GLib's ~480 would cost about 100 ms of loading for a program
  that wants a timeout; `glib.functions.main` loads in under 30 ms. Their
  `notified` callbacks have no owner and are held until GLib's destroy
  notify. `jolt run -m generate GLib functions` writes every group,
  `functions.main` one. Every type namespace gets a public `gtype` (from
  GIR's `glib:get-type`), e.g. `(list-store/make (string-object/gtype))`.
  The stress application's timer is now `main/timeout-add`, with no
  hand-written FFI; `it.gtk-callbacks` checks timeouts, idles and
  `source-remove` against real GLib (25 checks).
- Shadowed names, as other bindings have them: a function that GIR marks
  as shadowing another takes its name, and the shadowed one is not
  generated (`tapi.gir/usable?`). `g_timeout_add_full` is
  `main/timeout-add`, `g_idle_add_full` `main/idle-add`,
  `g_list_model_get_object` `list-model/get-item`,
  `g_object_bind_property_with_closures` `gobject/bind-property-full`,
  `gtk_widget_activate_action_variant` `widget/activate-action`, and
  `g_file_copy_async_with_closures` `file/copy-async!`.
- Optional arguments by name, in a trailing options map: where GLib's
  shorter C function leaves out the priority (`g_timeout_add` for
  `g_timeout_add_full`), so does the generated one, `(main/timeout-add 500
  f)`, and `(main/timeout-add 500 f {:priority 100})` gives it. The default
  is the one the shorter C function passes: `idle-add` uses
  G_PRIORITY_DEFAULT_IDLE (200), as g_idle_add. Required arguments by
  position, optional ones by name; an unknown key or a non-map throws
  `:tapi/bad-argument`. GIR records no defaults, so they are a hand-written
  table in tapi.gen (`param-defaults`, five entries); the code is generated.
  By rule, not table, every `io_priority` (G_PRIORITY_DEFAULT) and every
  nullable `cancellable` (nil) is optional too, in async and synchronous
  functions alike: `(file/query-info f "standard::name" #{})`,
  `(file/query-info-async! f "standard::name" #{} cb {:io-priority 10})`. 80 functions in the
  committed bindings; a cancelled Cancellable given by name reaches C
  (it.gtk-smoke).
- Out parameters holding strings: C writes a `char*` into a zeroed slot;
  a `transfer=full` string is read and freed (`tapi/take-string`), a `none`
  one copied (`tapi/peek-string`), and one C did not write is nil. 49 items:
  `gio.file/load-bytes` answers `[bytes etag]`, `gtk.file-dialog`'s
  text-file `_finish` functions the encoding, `gio.action/parse-detailed-name`
  the action name. SUPPORT.md: GLib 84.2% -> 85.7%, Gio 90.9% -> 91.7%,
  Gtk 96.1% -> 96.3%. Checked with real Gio in it.gtk-smoke (141 checks).
- GObject classes defined in Clojure (`tapi.class`), with their state in an
  atom. `defobject` registers a GType derived from GObject; each property
  is a view onto a key of the instance's atom: GTK reading it reads the
  key, setting it (prop/set!, a binding) swap!s. A watch on the atom emits
  notify once per property whose key changed (properties are declared
  with G_PARAM_EXPLICIT_NOTIFY, so GObject does not announce sets again),
  and a validator refuses a value that does not suit its property at the
  swap!. The atom may hold more keys than the properties. It lives in the
  handle (a new mutable field, made on first use), as signal handlers do,
  so a state that refers back to its object is collected with it; while C
  holds the object the toggle reference keeps the handle, and so the
  state, alive. Types: :string :boolean :int :uint :int64 :double :object
  (with :of). Instances made by C work too: set_property during
  construction finds no handle yet and makes it. Registering again with
  the same properties (a namespace reload) answers the class; with others
  it throws, since GLib cannot change a type. tapi.abi gains GObjectClass
  and GTypeQuery layouts (checked against the typelib); tapi.property gains
  read-value and write-value!. examples/todo.clj is now a ListStore of
  Todo objects, with no side table of ids. Tested: tapi.class-test (no
  display), it.gtk-classes (bind-property, a list store keeping an
  instance whose state refers back to it, freed once removed, an instance
  made by C), and a `classes` stress section (four instances a tick, the
  ownership tables and object count flat).
- GVariant values (`tapi.variant`). A GIVariant handle owns one reference
  (g_variant_unref when collected; thread-safe, so no main-thread
  dispatch); `@v` is the Clojure value, `=` is g_variant_equal, and it
  prints in GVariant text format. `make` takes a type string, or infers
  one (integers are int64, maps a{sv}, homogeneous vectors a<T>, else av;
  nil and empty collections need a type), and `parse` reads text format.
  Each type converts both ways: basic types, v, m, arrays (a{..} as maps),
  tuples, dict entries; indefinite types (*, ?, r) infer what they leave
  open. GLib.Variant is its own marshal kind in tapi.types, not a boxed
  record: generated arguments take a handle or a Clojure value, lent for
  the call through `variant/call-with` (or `variant/dup` for
  transfer=full), and returns and out parameters are handles by transfer
  (`take` sinks a floating one, `borrow` takes a reference). Signal and
  callback arguments arrive as handles. Properties read as handles and
  set from a handle or a value made with the type the GParamSpecVariant
  declares (tapi.abi gains its layout). 7 generated files regenerated;
  SUPPORT.md: the 9 GVariant properties implemented (Gio 94.7% -> 97.0%
  of properties). Tested: tapi.variant-test (round trips of every type,
  inference, errors), tapi.property-test, tapi.gen-test, it.gtk-smoke (action
  state, change-state and activate handlers, targets through function and
  property, an out parameter), and a `variants` stress section: 27,500
  state changes, activations and target round trips in 60 s, live
  handles (`variant/live-count`, now a stress flat key) and RSS flat.
- Actions declared as data (`tapi.action`). `install!` adds one GSimpleAction
  per entry of a map (name -> function, or a spec: :on-activate,
  :parameter, :state, :state-type, :on-change, :enabled, :accels) to an
  application (app.), an application window (win.) or, with a prefix,
  any widget, through a GSimpleActionGroup of its own
  (gtk_widget_insert_action_group). A handler gets the parameter's Clojure
  value. A state given as an atom stays in step both ways: a watch sets
  the action's state, and GTK's change requests are reset! into the atom
  unless its validator refuses (the watch holds the action weakly).
  Stateful actions keep GLib's defaults (a boolean toggles, a radio takes
  its parameter). `set-action!` connects a GtkActionable to an action,
  making its target with the action's own parameter type (150 is an int32
  for a :int action, where inference would give int64); `set-enabled!`;
  `qualify` gives the name as a string. All three check the action
  exists, a widget's through its groups, which tapi.action keeps by widget
  pointer until the widget is destroyed (GTK cannot answer them). Every
  entry is checked and made before any is added.
  Action names with dots are refused (they read as prefixes). Uses its
  own C bindings, no generated namespace. examples/todo.clj uses it.
  Tested: it.gtk-actions (app, window and widget targets, parameters,
  boolean and radio state through an atom, a validator refusing, accels,
  a button bound by name, radio check buttons, enabling, switching and
  clearing a button's action, sixteen refused mistakes; 49 checks).
- Support matrix (`SUPPORT.md`, written by `jolt run -m support` through
  `tapi.support`): for Gtk, Gdk, Gsk, Gio, GObject, GLib, Adw and Pango, every
  introspectable, non-deprecated callable, signal and property is
  implemented, understood (types expressible, marshalling not written),
  unsupported (types not expressible) or withheld, with one row per
  construct that keeps items out, by namespace, and where it is on this
  roadmap. Callables and signals take their status from the generator
  (`gen/callable-status`, `gen/signal-status`, also used to emit), so the
  matrix cannot disagree with `generated/`; a test checks it against a
  generated file's skip list. Properties are judged by GIR type. Today:
  Gtk 94.4% of callables implemented (99.2% expressible), Adw 98.4%,
  Gio 83.3%, GLib 81.1%. The largest gaps: callbacks (321 items, most of
  them async), non-string arrays, caller-allocated out parameters (101),
  GLists (62), out parameters holding strings (49, not on this roadmap
  yet), struct by value (76).
- Generated code uses handles: object returns go through `own/adopt`
  (transfer=full) or `own/acquire` (transfer=none, sinks floating
  constructor results), object arguments through `obj/ptr` (a handle or a
  borrowed raw pointer), transfer=full arguments pass `(own/ref! x)`, and
  signal handlers receive handles. Classes rooted at a fundamental type other
  than GObject (ParamSpec, Gdk events, Gsk render nodes, Gtk expressions) are
  marked `:fundamental` and stay raw pointers.

- Inheritance: functions are not re-exported. A parent type's functions are
  called on the child's handle (`(widget/set-visible! button true)`), and
  chains can mix namespaces. Checked against real GTK, including signals
  from `gtk.widget` on a button and interface returns (`widget/root`).

- Interfaces: generated like classes, one namespace each (`gtk.accessible`,
  `gtk.actionable`, `gtk.buildable`, `gtk.constraint-target`, `gtk.native`,
  `gtk.root`, `gtk.shortcut-manager`), and called the same way, on any
  implementing handle. A class's namespace docstring lists its parent and its
  interfaces as namespaces; an interface's lists its prerequisites. A type
  with nothing of its own to bind (ConstraintTarget, ShortcutManager: only
  virtual methods) still gets a namespace, saying so. Checked against real
  GTK on Button and Window handles.

- GObject itself: `gobject.object`, `gobject.initially-unowned` and
  `gobject.binding` are generated. `connect-notify!` takes an optional
  detail (`(gobject/connect-notify! w "title" f)` connects to
  `notify::title`), as does every detailed signal. `bind-property` answers a
  Binding handle.
  `freeze-notify!`, `thaw-notify!`, `notify!` and `run-dispose!` work on any
  handle. Withheld on purpose and listed in the file's skip list:
  `ref`/`unref`/`ref_sink`/`force_floating` (ownership is tapi.ownership's
  job), `get/set/steal_data` and `qdata` (raw pointers with no lifetime),
  and `get/set_property` (raw GValue; `tapi.property` covers them). Checked
  against real GTK.

- Enums and flags: an enum is a keyword, flags a set of keywords, in
  arguments, returns, out-parameters and signal arguments
  (`(widget/set-halign! b :center)`, `#{:sync-create}`). Tables are generated
  per GIR namespace (`gtk.enums`, `gobject.enums`) with the keywords in each
  docstring; `jolt run -m generate` writes the ones the generated files use.
  Integers are accepted going in; values a table does not know come back as
  integers (an enum) or as one integer inside the set (flags). Members with
  one bit name the bits coming out; zero and mask members (`:default`,
  `:readwrite`) are accepted going in only. An unknown keyword throws
  `{:type :tapi/unknown-enum :enum "GtkAlign" :value :middle}`.
- Property names as keywords: `property_name`, `source_property`,
  `target_property` and `property` string parameters, and signal details,
  take a keyword or a string (`(gobject/bind-property b :label w :title
  #{:sync-create})`). Returned names (`binding/source-property`) are still
  strings (see Next).

- Properties (`tapi.property`, used as `prop`): `(prop/get w :label)`,
  `(prop/set! w :title "x" :default-width 640)` (pairs, answers the object)
  and `prop/names`, on any
  handle or raw pointer, through `g_object_get/set_property` and a GValue.
  Booleans, all numeric types, strings (nil is NULL), enums, flags, objects
  (interface-typed too; answered as the canonical handle), raw gpointers and
  GStrv (a vector of strings). Enum and flags tables are built from the
  type's class at run time (value nicks), which match the generated tables:
  the smoke test compares every registered Gtk enum. Mistakes throw
  ex-info before GLib is called, with `:property` and `:object`: unknown
  names (with a suggestion), write-only reads, read-only or construct-only
  writes, and values of the wrong type or outside the ParamSpec's range
  (`:tapi/bad-property-value`, with `:min`/`:max`). A `notify` handler
  gets the property's name as a keyword (not the raw ParamSpec), and
  `binding/source-property` and `target-property` return keywords. Checked against Gio
  without a display and against real GTK.

- Boxed values (`tapi.boxed`): a GIBoxed handle owns a pointer and its GType,
  and frees it with `g_boxed_free` when collected, on the main thread through
  tapi.ownership's dispatcher (`own/dispatch!`). `boxed/adopt` takes a
  transfer=full pointer, `boxed/copy` copies a borrowed one. Boxed
  properties (`GdkRGBA`, `PangoFontDescription`, `GBytes`, `GVariantType`,
  ...) read as handles that own a copy (`g_value_dup_boxed`) and take a
  handle of the property's type, a raw pointer or nil; a handle of another
  boxed type throws `:tapi/bad-property-value` naming both. Fields are not
  readable yet (needs struct layouts). Checked against Gio (reads, and that
  a collected handle drops its GBytes reference) and against real GTK
  (GtkTextTag colours and fonts).
- Boxed records in generated code: a record with a `glib:get-type` returns
  a GIBoxed (`boxed/adopt` for transfer=full, `boxed/copy` for
  transfer=none, out-parameters too), and signal arguments of that type
  arrive as handles owning a copy. Record arguments go through `boxed/ptr`
  (a handle or a raw pointer); a transfer=full argument passes
  `(boxed/dup t x)`, so `widget/allocate!` hands GTK its own GskTransform
  reference. Each file declares the `*_get_type` functions it calls. A
  record's own namespace (`gdk.rgba`, generated) takes handles as `self`
  and withholds the record's `free`/`unref`. Records without a GType, and
  `intern` types (GVariant, until tapi.variant), stay raw pointers. `gconstpointer` parameters
  are no longer mistaken for structs by value (`gdk_rgba_equal`). Checked
  against real GTK: `gdk.rgba` on a property's value, and a GtkTextIter
  signal argument.

- Argument checks in generated functions, inline before the C call:
  integers against their C type's range (Jolt's FFI silently wraps a value
  just outside it: 2147483648 as a gint arrived as -2147483648), floats and
  doubles are numbers (an integer is converted: `(widget/set-opacity! b 1)`
  used to fail), strings are strings (nil only where GIR allows NULL; a nil
  for a non-nullable `:string` reached C as NULL), and `self` and
  non-nullable object and record arguments are not nil. Only a failed test
  calls `tapi/bad-argument!`, which builds `{:type :tapi/bad-argument :function
  :param :expected :value}` and a message that says what was given
  (`gtk.box/make: spacing must be an integer (gint), got the string "6"`);
  the range is mentioned, with `:min`/`:max`, only when an integer breaks
  it (`margin must be at most 2147483647 (gint), got 2147483648`). Measured on
  `widget/set-margin-top!`: about 10 ns on a 58 ns call. Catching the FFI's
  error instead was considered and measured: entering a `try` costs ~33 ns
  even when nothing throws, and it would miss the NULL string and the
  wrapped integer. Enums and flags are checked by their tables, handles by
  `obj/ptr`/`boxed/ptr`; object types are checked since (type checks,
  below).

- String arrays in generated code: a `utf8[]`/`filename[]` argument takes a
  collection of strings (nil where GIR allows NULL), passed as a
  NULL-terminated `char**` that C borrows; a length argument of its own
  (`argc`) is hidden and passed as the count. A returned NULL-terminated
  array comes back as a vector, freed by its transfer (`g_strfreev` for
  full). The conversion lives in `tapi.core` and `tapi.property` uses it for
  GStrv properties. This brings `gio.application/run`,
  `gtk.application/set-accels-for-action!` and its getters, and
  `widget/css-classes`/`set-css-classes!`. Arrays C would keep
  (transfer=full arguments), arrays returned with a length, fixed-size
  arrays and arrays of anything but strings are still skipped.
- Gio.Application and Gtk.Application are generated (`gio.application`,
  `gtk.application`). Checked against real GTK: an application with
  `:non-unique` runs, `startup`, `activate` and `shutdown` fire once each,
  the `activate` handler gets the application's own handle, a window added
  in it knows its application, and `run` returns the exit status. `run`
  takes argv as C does, program name first:
  `(gio-app/run app (cons "hello" args))`. `examples/hello.clj` runs as one.
- The leak checks pass inside a running Gtk.Application too: scenarios
  1-5 run again from the `activate` handler (collections inside a C
  callback, with the main loop running), and a window the application
  holds stays alive without Clojure handles, its child's handlers keep
  working, and destroying it frees both. The application object is freed
  once `run` returns and its handles are gone.
- Gtk.Application examples, each checked against real GTK: actions with
  shortcuts (`examples/app_actions.clj`: `gio.simple-action`,
  `gio.action-map/add-action!`, a button tied to an action by name),
  several windows with the application quitting after the last
  (`app_windows.clj`), and a command line handled by the application,
  also when a second run hands it to the first (`app_command_line.clj`,
  `gio.application-command-line`). `notify_bindings.clj` and `hello.clj`
  run as applications too.
- A returned array with its length in an out-parameter
  (`g_application_command_line_get_arguments`) comes back as one vector;
  the length is read, not returned. Names ignore the parameters a caller
  never sees (array lengths, a callback's user_data and destroy notify),
  so `get_arguments` is the getter `arguments`.
- Signal handlers that return a plain number (`command-line`'s gint
  status) now reach C: the number was dropped as if the signal were void.
  A result C cannot take (nil for a gint) throws `:tapi/bad-return` inside
  the handler's try, so it is reported through `on-error` and C gets 0.
- libadwaita: `adw.application`, `application-window`, `toolbar-view`,
  `header-bar`, `status-page`, `toast` and `toast-overlay` are generated
  with nothing skipped, and `examples/adw_toast.clj` runs on them (a
  header bar, a status page, toasts with an Undo button). Checked against
  real GTK: an Adw.Application runs, content and child getters answer the
  same handles, a toast's `button-clicked` and `dismissed` reach their
  handlers, and `add-toast!` hands the overlay its own reference: a toast
  stays alive in the overlay without handles and is freed once dismissed,
  with a handler that captured it.

- Finalization waits for a collection, and that is settled: call the
  object's explicit method, as GLib asks garbage-collected languages to.
  Found with GApplicationCommandLine: GLib answers a remote caller when
  the object is finalized, and the handler's handle kept it alive, so a
  second `app-command-line` waited for a garbage collection. GLib's own
  docs give the answer: `g_application_command_line_done` "is
  automatically called when the object is disposed — so you can omit the
  call in non-garbage collected languages", and `g_binding_unbind` exists
  so that "bindings for languages with garbage collection" need not wait
  for the last reference (also `adw_css_class_binding_unbind`, and the
  `close` functions of streams, sockets and GSubprocessLauncher, which
  are like closing any Clojure resource). Only the command line needs
  anything in practice; `cmdline/done!` is generated and the example uses
  it. `unbind` is plain C API that C code calls too, so nothing is built
  around it. Releasing handles given to a signal handler when it returns
  was considered and rejected: a closure can capture a handle without
  anything noticing, so the handle would outlive its reference (a
  use-after-free), and the canonical-handle rule would break. PyGObject
  releases on return only because Python counts references. The README
  explains this ("Objects that do something when finalized").
- Ancestor capture no longer leaks. A widget's handle is held by its
  parent's handle (`tapi.object/kids`) instead of a global root, so the
  handles mirror the widget tree, and `notify::parent` keeps them in step.
  A button whose handler captures its window, a grandchild capturing it,
  and a list row whose delete button captures the row are all freed once
  GTK lets go of the top (the window is destroyed, the row removed). No
  `g_object_run_dispose` or disconnecting needed. Before, the cycle ran
  through C: every widget C owned was a global root, so the button held its
  handler, which held the window. GTK is found at run time
  (`gtk_widget_get_type`), so tapi.ownership still works without it. Cost,
  measured: handle creation unchanged (~34 µs per button, GTK's own work);
  an append/remove pair ~7 µs slower (two `notify::parent` callbacks);
  calls and emissions untouched. Checked by `it.gtk-leaks` scenarios 5-5d
  (window, grandchild, removed row, reparenting), which fail on the old
  code.
- The release dispatcher knows GTK's thread. Before, "main thread" meant
  whichever thread owned GLib's default main context at the moment, so a
  thread that acquired the context (or ran `g_main_context_iteration`
  itself) counted, and `flush!` ran queued releases on any thread that
  called it. Now GTK's thread is recorded once, by GLib's own thread
  identity (`g_thread_self`, the OS thread, so Jolt fibers do not confuse
  it): the first time a thread is seen owning the default context, or by
  `own/claim-main-thread!` in programs that call gtk_init without a loop
  (the test suites). From then on only that thread is the main thread.
  `flush!`, `collect!` and `shutdown!` throw `:tapi/wrong-thread` on any
  other thread while releases are pending, and leave the queue alone.
  Tested (`tapi.ownership-test/gtk-thread`): another thread is not the main
  thread even while it owns the context, cannot claim it, and cannot flush.
- README states what Tapi guarantees about lifetimes (one handle per
  object, no use-after-free through a handle, handlers as long as their
  object, which cycles are freed and which are not, threads), and that
  which platforms are supported.
- Type checks in generated functions: `self` and every object argument
  is checked against its GIR type before the call, with
  `g_type_is_a` semantics (subclasses pass, and implementations of an
  interface). A wrong type is a `:tapi/bad-argument` naming what came
  (`self must be a GtkBox, got a GtkWindow handle`, `got a pointer to a
  GtkWindow`) instead of a GTK critical, or a crash through a raw
  pointer of another type. How: a handle records its GType when created;
  each generated file declares one `obj/type-check` per type it checks
  (shared by name across files), holding the GType it first accepted and
  a map of answers; generated functions bind `<name>-ptr` with
  `obj/checked-ptr` in place of `obj/ptr`, so the handle test is paid
  once. Measured on `widget/set-margin-top!` (best of five): 50 -> 56 ns
  on one concrete type; 65 -> 94 ns alternating two types (a map lookup;
  updating the fast path on every switch went through Jolt's protocol
  dispatch and cost more). Raw pointers are read for their GType, so they
  must point at a live GObject; integers below 64 KiB are refused as
  pointers. Records (boxed) are not type-checked yet: `boxed/ptr` takes
  any GIBoxed or pointer. Checked against real GTK (it.gtk-smoke, 11
  checks: wrong self, non-widget child, interface, subclass, raw
  pointers right and wrong, small integers, strings, nullable, alternating
  types).
- Unions and generated structs. `<union>` and record `<field>`s are parsed
  (visibility, bitfields, callback fields, anonymous nested unions and
  records). `tapi.layout` computes each record's and union's C layout from
  its field types (GIR gives no offsets) as a Jolt `layout` descriptor,
  bitfields packed into units of their declared type, low bits first.
  Checked twice: against libgirepository's offsets (test/tapi/layout_test,
  every record and union in the system typelibs) and against gcc itself
  (`dev/layout_check.clj` compiles `offsetof`/`sizeof` for every field:
  0 mismatches; the typelib is wrong for bitfields, anonymous unions and
  GThread, gcc is the judge there). No layout, said so in SUPPORT.md:
  Graphene's SIMD types (16-byte alignment, which Jolt layouts cannot
  express), the GStatic* locks GIR misdescribes, opaque structs.
  `tapi.boxed` handles read fields by keyword (`(:red c)`, ILookup; an
  unknown key throws with a did-you-mean), `boxed/fields` gives them as a
  map, and a value struct (every member visible, no bitfields) is built
  from a map (`rgba/from-map`, or a map wherever one is taken). Generated
  functions take struct arguments by value and by pointer (handle or map),
  return structs by value, and allocate caller-allocated out parameters
  (about 190 more callables: `gtk_widget_compute_bounds`,
  `get_preferred_size`, `get_color`, all of GtkTextIter). Gtk is at 97.6%,
  Gdk 91.6%, Pango 88.6%. A union passed by value is refused (none is, in
  the GTK stack). `boxed/live-count` counts live handles; the stress
  application prints it and checks that it stays flat. Proof:
  `examples/text_view.clj` (a text view with a status line: line, column
  and word count from iterators, uppercase and highlight a selection with
  a tag coloured from a map), `it.gtk-structs` (26 checks) and the stress
  section `structs` (text edits through iterators, tag colour from a map,
  bounds, preferred size, colour, rectangle intersection, iterator
  location in a shown view).
- Callbacks without user_data, sorted out. Of the 36 items, most never
  needed a new mechanism. 22 take raw C memory and the GDestroyNotify
  that frees it (`g_variant_new_from_data`, `g_task_set_task_data`,
  `g_queue_free_full`, ...): withheld, since a Clojure program has no C
  memory to hand over; the skip list names the GBytes or GValue version
  where there is one. 5 take a function C calls with no user_data at all
  (`g_list_store_find_with_equal_func`, `g_byte_array_sort`): withheld,
  pointing to the `_full` version where there is one. GIR types
  `g_cancellable_connect`'s callback as the untyped GCallback; tapi.types
  now names its real signature (`Gio.CancelledHandler`, void
  (GCancellable*, gpointer)) in a small table of such fixes, and
  `cancellable/connect` is generated (`it.gtk-callbacks`: called once
  with the cancellable, unregistered by `disconnect!`, called at once on
  a cancellable already cancelled). SUPPORT.md groups withheld rows by
  reason, without the C function to use instead.
- Several callbacks in one call, each with its own user_data and destroy
  notify: one registration per callback, nested around the C call; a
  hidden user_data or destroy notify finds its callback through GIR's
  index. `vfs/register-uri-scheme` is generated (`it.gtk-callbacks`: each
  C call reaches its own function, both destroy notifies unregister, nil
  for one registers only the other); `g_dbus_object_manager_client_new`
  and `_for_bus` generate too, untested until a namespace needs them.
  Callbacks sharing one user_data are refused. Of the 11 items, 6 more
  were C-only and are withheld (`g_boxed_type_register_static`,
  `g_error_domain_register` and `_static`, `gtk_cclosure_expression_new`,
  `g_tree_new_full`, and `g_settings_get_mapped`, whose mapping answers a
  raw pointer). `gtk_custom_layout_new` passes its three callbacks no
  user_data and stays out. Regenerating every existing namespace with the
  change gave no diff.
- GLib lists returned as vectors. A returned GList or GSList of objects,
  strings, boxed records or variants becomes a vector (`tapi/take-list`:
  one walk reads both, as each starts with `data` then `next`), freed by
  its transfer: the list with `container`, the elements too with `full`.
  NULL is `[]`. Objects come back as the handles Clojure already holds.
  New: `gtk.application/windows`, `list-box/selected-rows`,
  `text-iter/tags`, `marks`, `get-toggled-tags`,
  `widget/list-mnemonic-labels`, `window/list-toplevels`, and across the
  GIR files Gio's volume monitor, app infos, resolver and file enumerator
  results, Gdk's seats and devices, Pango's attributes and lines.
  Docstrings name the element type (`GLib.List<Window>`). GLib's own
  GHashTable API (46 callables) is withheld as C-only, by name prefix.
  Tested: `it.gtk-containers` (both kinds, borrowed and container
  transfer, empty lists, the same handles back, rows reached only
  through a list still freed) and `gtk.application/windows` in
  `it.gtk-callbacks`. SUPPORT.md:
  Gtk 97.6% -> 98.2%, Gio 92.0% -> 93.7%, Gdk 91.6% -> 92.5%, Pango
  88.6% -> 90.1%.
- GLib lists as arguments C borrows (transfer=none), of strings or of
  objects: a collection becomes a GList or GSList for the call and is freed
  after it (`tapi/call-with-string-list`, `call-with-object-list`); nil and
  an empty collection are NULL, GLib's empty list. Each object is checked
  against the element type as the list is built, so a wrong element is
  refused before C sees it. New: `gio.app-info` (`launch-uris`, `launch`,
  `all`, ...) and `gdk.file-list` (`make-from-list`, `files`, for
  dragging files). Tested in `it.gtk-containers`: a file list there and
  back, a wrong element refused, `touch %F` launched with two URIs makes
  both files, and `app-info/all` (elements with transfer=full).
- Cairo. tapi.types knows cairo's types without cairo's GIR file (often
  not installed, and it declares types only): Context, Surface, Pattern,
  Region, Device, FontOptions, FontFace and ScaledFont are boxed types of
  libcairo-gobject, whose copy and free are cairo's reference counting.
  A generated file that uses one names libcairo-gobject.so.2 in its
  header. `tapi.cairo` is written by hand, as pycairo is for PyGObject:
  paths, fills and strokes, source colours and gradients, transforms,
  save and restore, clipping, dashes, line caps and joins, operators,
  cairo's toy text, image surfaces (`pixel`, `write-png!`) and `status`.
  It follows the generated conventions (commands answer the context,
  keyword enums, checked arguments). New: `gtk.drawing-area` with
  `set-draw-func!`, `gdk.functions.cairo`, and `examples/drawing.clj`, a
  bar chart a slider redraws. Tested: `it.gtk-cairo` (fills, translucency,
  gradient, save/restore, dashes, text extents, a PNG, cairo's sticky
  error, four refusals, a GDK function on the same context, a drawing
  area's draw function in a shown window with its allocated size, and
  `queue-draw!`). SUPPORT.md: Gtk and Gdk have no unsupported items left;
  Gdk 92.9% -> 94.8%, Gsk 85.9% -> 87.8%.
- PangoCairo. Generated: `pangocairo.functions.pangocairo` (create-layout,
  show-layout!, update-layout!, layout-path!, the context's resolution and
  font options), `pangocairo.font-map`, `pangocairo.font`, and Pango's
  `pango.layout`, `pango.font-description` and `pango.context`. cairo's
  GIR file is still not needed: `tapi.types/cairo-namespace` stands in for
  it with the cairo enums other GIR files name (FontType for PangoCairo's
  font maps, Content), shaped like a parsed GIR namespace, so the
  generator writes their tables to `cairo.enums` as usual
  (`with-cairo`; a cairo GIR that is installed replaces it). deps.edn
  declares libpango and libpangocairo. `examples/drawing.clj` labels its
  bars with Pango and has a markup title. Tested: `it.gtk-cairo` (21 new
  checks: a layout's font description, pixel size and extents, its ink on
  an image surface and nowhere else, markup, a length in bytes, a
  context's resolution, font
  maps by cairo.FontType, three refusals, `widget/create-pango-layout` in
  a draw function). SUPPORT.md: PangoCairo 30 / 30.
- Optional parameters are a hand-written table, `tapi.optional`, and the
  generator reads nothing else: a parameter becomes optional only when it
  is written there, never because a GIR file changed. Two groups:
  `by-hand` (the main-loop priorities, each with its reason) and `io`
  (every io_priority and nullable cancellable, 350 functions). The rules
  that found `io` moved to `tapi.optional-rules`, which the generator does
  not load; `jolt run -m optional-check` (`dev/optional_check.clj`) runs
  them over the system's GIR files and lists where they and the table
  differ (none today; exit 1 if any), and `--print` writes their entries
  in the table's syntax. Tested: the table's shape (`tapi.optional-test`:
  a default that reads, no parameter twice, by-hand apart from io), the
  generator leaving a parameter positional when the table does not list
  it and refusing an entry that names no parameter, and the rules on the
  sample GIR (`tapi.gen-test`). Regenerating every committed namespace
  from the table changes no file. A string's length stays as C has it,
  `-1` for the whole string: a rule for it was written and dropped, as
  it needed the GIR docs parsed for two characters saved.

## Next

Stabilize before expanding: correctness of what exists comes before more
generated namespaces, in this order:

1. **Callbacks, the rest.** The common case, free functions, `gtype`,
   out parameters holding strings and several callbacks in one call are
   done (see Done). Left, in SUPPORT.md's callback rows, callback types
   whose arguments or result Tapi cannot convert yet: an out argument
   (`gdk_cursor_new_from_callback`'s size and hotspot), a string result
   (`g_option_*_set_translate_func`, which C does not free), an array
   argument (`g_log_set_writer_func`'s fields, `gsk_path_foreach`'s
   points, `g_signal_add_emission_hook`'s values), a fundamental-type
   result (`gsk_render_replay_set_node_filter`). The 10 callbacks without user_data still
   listed wait on other work (see Done for the rest): widget subclasses
   (`gtk_widget_class_install_action`, template callbacks,
   `gtk_builder_cscope_add_callback_symbol`,
   `g_signal_override_class_handler`, `gtk_custom_layout_new`), a thread
   question (`g_task_run_in_thread`), and the user data a function hands
   its callback another way (`gdk_content_register_serializer` and
   deserializer through `get_user_data`, the `g_test_add_*` functions).
   `g_signal_group_connect_data` and `_swapped` are covered by
   `connect_closure`.
2. **ParamSpec values.** One property still throws
   `:tapi/unsupported-property-type` (GVariant is done, see Done).
3. **GLib containers, the rest.** Returned lists and lists of strings or
   objects as arguments are done (see Done). Left, none of them common in
   applications: a returned GHashTable of strings (`g_uri_parse_params`),
   lists of raw pointers or ParamSpecs, a list of Pango items as an
   argument, and out-parameters and properties holding a list.

4. **Performance: widget tree changes.** Box append + remove costs 6.4
   µs, against 2.4-2.9 µs in gjs and PyGObject. The `notify::parent`
   rooting (`reroot!` in `tapi.ownership`) runs twice per pair; profile it
   and cut what it costs on top of the callback itself. Rerun
   `dev/BENCH_NOTES.md` after any change to calls, handles or signals.

Each item is done when it has tests and a section in the stress
application (`examples/stress.clj`). The full one-hour stress run comes at
the end of this list, with every section.

## After that

- **Object data:** `g_object_set_data` is withheld. If Clojure values need
  to ride on an object, store them on the handle (like signal handlers),
  not in C.
- **Arrays:** recognised by `tapi.types`. String arrays are marshalled;
  other arrays are not.
- **Sugar layer:** conveniences over the generated layer, which stays a
  plain mirror of C. First candidate: a `run` that adds the program name to
  `-main`'s args itself (the generated `run` takes argv as C does).
- **Actions, what is left** (the rest is Done):
  - Classes: an `:actions` key in `class/defobject` for widget
    subclasses, through `gtk_widget_class_install_action`, the handler
    getting the instance (and so its `class/state`). Waits for tapi.class
    to derive from a parent other than GObject.
  - Accels for an action with a parameter (one shortcut per target:
    `{"<Control>1" 100}`), and for a widget's group (a
    GtkShortcutController with named actions).
- **Structs, what is left** (the rest is Done): Graphene's SIMD types
  (`graphene_simd4f_t` and what embeds it: matrices, points3d, boxes)
  need 16-byte alignment, which Jolt layouts cannot express; 30
  caller-allocated out parameters wait on them. Writing a field through a
  handle (`boxed/assoc!`) is not offered: build a new value from a map.
  Records are not type-checked like objects: `boxed/ptr` takes any
  handle or pointer.
- **`inout` parameters:** rejected for now.
- **Non-GObject fundamental types** (`GParamSpec`, `GdkEvent`,
  `GskRenderNode`, `GtkExpression`): passed as raw pointers with no lifetime
  management. They need handles that use their own ref/unref functions
  (`glib:ref-func` in the GIR).
- **Objects returned from signal handlers** are passed back as borrowed
  pointers; a signal whose return is transfer=full would need `own/ref!`.
- **Running code on GTK's thread (`tapi.main`), research:**
  `examples/hello_repl.clj` queues functions for GTK's thread with
  `g_idle_add`, as an experiment. A working application does not need it
  (inside `g_application_run` everything runs on the main thread); a REPL or
  background work does. Revisit once there are working applications:
  whether `run-on-main` blocks and returns a value or only queues, how an
  exception reaches the caller (tapi.ownership now records GTK's thread, so
  `own/main-thread?` can tell a caller where it is), whether it shares tapi.ownership's
  main-thread release queue, and whether any application helpers are
  needed beyond the generated Gtk.Application.
- **Namespace-level generation:** constants, and a command that
  generates a whole namespace (types and functions) in one go. Free
  functions are done (`generate GLib functions`).

## Open questions and known limitations

- **GTK keeps a text buffer alive once a range was selected in it** (GTK
  4.24 and main; the same in plain C, with or without a view). A GTK bug,
  not Tapi's: since GTK commit f53848c360 the buffer's selection content
  holds a reference on the buffer that is never dropped, so each
  select-and-clear leaks one, and every Ctrl+C/Ctrl+X in a text view
  leaks the copied text and its source buffer. Reported upstream with a C
  reproduction; a fix with a test is ready for a merge request. Until a
  GTK release has it, the stress application edits through iterators,
  not selections.
- **A main loop with a timer always due starves idle callbacks**, and
  GtkTextView lays its text out in idles: replacing a shown buffer's text
  on every 2 ms tick grows memory steadily (plain C does the same). The
  stress application edits a buffer no view shows.

- **Classes defined in Clojure, not yet:** a parent other than GObject
  (widget subclasses need virtual functions and generated class structs),
  signals of their own, implementing interfaces (a Gio.ListModel of your
  own), enum, flags and boxed properties, read-only and construct-only
  properties. The state should change on GTK's thread: notify handlers run
  where the swap! runs.

- **Callbacks reached after their owner's handle is collected.** A
  `notified` callback owned by a handle is gone once the collector
  reclaims the handle, but the object is released only at the next drain
  of reclaimed arenas. If C calls the callback in between it gets zero: a
  list box dropped while still bound to a live model gets NULL from its
  factory, and GTK logs a critical. Jolt has no hook right after a
  collection, and draining inside the callback could finalize the object
  GTK is using. Workaround: unbind before dropping. gjs has the same
  window.
- **Widgets kept alive outside their tree.** A widget's handle is rooted
  only through its parent's handle. If some other C owner (a list model, a
  builder) keeps the widget alive after its whole ancestor tree is freed,
  and Clojure holds no handle to it, the handle is collected and the
  widget's signal handlers stop firing. Rare; related to the
  collected-handle race below. The same tree rooting could cover non-widget
  containers later (a ToastOverlay's toasts are held globally today, which
  is correct but does not free cycles through them).
- **Collected-handle race.** If a handle is collected and C takes a new
  reference to the object before anything acquires a new handle, the old
  handlers are lost. PyGObject has the same edge case.
- **Raw pointers pin.** Connecting a signal through a raw pointer pins its
  handle for the life of the process (a raw pointer carries no lifetime).
- **Not yet tested:** whether the queue-and-idle release holds up under
  load. The stress application releases everything on GTK's thread, so
  the queue stays empty; a section that drops handles on another thread
  would cover it.
- **Linux, tested on x86-64 only.** The structures are layouts now, but no
  other architecture has run the tests, and `deps.edn` names Linux
  libraries only.
- **Bitfields:** Jolt's `layout` has none. 12 GIR types use them (GLib
  Date, IOChannel, ScannerConfig, ...; GObject Closure, ParamSpecString;
  Pango AttrSize, GlyphVisAttr, LayoutLine, LogAttr), none in Gtk, Gdk, Gio
  or Adw. Generated structs (Next) must skip or hand-place them.
- **Cycles through non-widget C containers** (a GListStore whose item's
  handler captures the store, a ToastOverlay's toast) are not freed while
  the container lives. Tree rooting could extend to them case by case.
- **Signal cost.** Each emission looks up the handle once with
  `own/acquire`. Cheap, but not measured on high-frequency signals
  (motion, draw).
- **XML.** `tapi.xml` is hand-written and parses every system GIR file tried.
  `jolt-lang/xml` (libxml2-based) is an alternative: less code, one more
  native dependency. Undecided.
- **`filename` strings** are treated as UTF-8; GLib filename encoding can differ.
- **Deprecated callables are skipped**, so `widget/show!` and `hide!` (GTK
  4.10) do not exist; use `set-visible!`. Should deprecated ones be
  generated behind a flag?
- **Relationship to glimmer / glimmer-gtk / glitter.** They appear to
  hand-write their own GTK bindings and add reactive UI on top. Tapi aims to
  be the broad, generated low-level layer underneath; not yet verified against
  their code.
- **Packaging.** Meson, Flatpak and gresource notes are in the conversation
  history, not here yet. The Flatpak build is the riskiest part (offline
  dependency resolution for `jolt build`).

## Conventions worth keeping

- When finalizing an object does work (answering a remote caller, closing
  a file descriptor), call its explicit method (`done!`, `close!`) instead
  of relying on the collector. Handles are never released behind the
  program's back (when a signal handler returns, say), because a closure
  may still hold them. See the README, "Objects that do something when
  finalized".

- Commands return their first argument, so both `doto` and `->` work. The
  README builds widgets with `doto`: it does not depend on what each call
  returns (`connect-clicked!` returns a handler id).
- Out-parameters become return values (one bare, several as a vector).
- Enums are keywords, flags sets of keywords; integers pass through.
- Property names are keywords, going in (strings work too) and coming
  back (`notify` handlers, `binding/source-property`).
- `GError**` becomes an exception: `ex-data` is `{:type :tapi/gerror :domain .. :code ..}`.
- Errors say what failed and what would work: an unknown enum keyword lists
  the members (`:expected`) and suggests a near miss (`:did-you-mean`), and
  property errors carry `:property` (always a keyword) and `:object`, and
  suggest a near miss for an unknown name.
- Inherited functions are called through their own namespace on the child's
  handle; nothing is re-exported.
- Generated namespaces exclude `clojure.core` names they shadow and are meant
  to be used through an alias (`gtk.widget/name`, not `:refer`).
- Bind what a Clojure program can use, not everything C exports. Callables
  that are not introspectable, varargs forms and callables another one
  shadows are not generated (`tapi.gir/usable?`). Callables only C can
  use (reference counting by hand, raw memory handed over with the
  GDestroyNotify that frees it, a callback C calls with no user_data) are
  listed in `tapi.gen`'s `withheld` table, with a reason that names what
  to use instead when there is something. The table is kept by hand:
  nothing detects such callables, so add to it when one is found.
  Withheld callables are still counted in SUPPORT.md and listed in each
  generated file's skip list, so it stays clear what is left out and why.
- Generated files are committed and carry a header saying which library they
  need under `:jolt/native`.
- Bindings target the latest GTK and libadwaita. There is no minimum-version
  filter: regenerate on a current system, and a function newer than the
  running library is an unresolved symbol on older systems. Each generated
  header records the library release it was generated against
  (`pkg-config --modversion` of the GIR file's `<package>`).
