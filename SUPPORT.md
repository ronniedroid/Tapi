# Support matrix

Made by `jolt -A:dev run -m support` (generator/dev/support.clj) from the GIR files of gtk4 4.24.2, gio-2.0 2.90.2, gobject-2.0 2.90.2, glib-2.0 2.90.2, libadwaita-1 1.10.0, pango 1.58.2, pangocairo 1.58.2.

Generated; do not edit. Each callable, signal and property of these GIR
namespaces has one status:

- **implemented**: the generator emits it; for a property, `tapi.property` reads and writes it.
- **understood**: Tapi parses it and can express its C types, but the marshalling it needs is not written yet. The generator skips it and lists it at the end of the generated file.
- **unsupported**: a type in it can't be expressed yet.
- **withheld**: it marshals fine but is deliberately not bound.

Only introspectable, non-deprecated items count. *Expressible* is
everything but unsupported: it includes understood items, which do not
work yet, so it is not coverage. Properties are judged by their GIR type
(`tapi.property` decides at run time by GType), so their column is a close
estimate. *Types generated* counts the types Tapi ships a namespace
for, of those not deprecated nor left out on purpose (`tapi.scope`); the rest
have nothing that can be bound yet.

## By namespace

| Namespace | Callables implemented | understood | unsupported | withheld | Expressible | Signals implemented | Properties implemented | Types generated |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Gtk-4.0 | 2938 / 2986 (98.4%) | 37 | 0 | 11 | 100.0% | 333 / 337 (98.8%) | 1242 / 1247 (99.6%) | 254 / 254 |
| Gdk-4.0 | 531 / 560 (94.8%) | 15 | 0 | 14 | 100.0% | 35 / 35 (100.0%) | 128 / 128 (100.0%) | 61 / 61 |
| Gsk-4.0 | 273 / 311 (87.8%) | 29 | 1 | 8 | 99.7% | - | 4 / 4 (100.0%) | 51 / 51 |
| Gio-2.0 | 1623 / 1727 (94.0%) | 81 | 0 | 23 | 100.0% | 73 / 79 (92.4%) | 257 / 265 (97.0%) | 155 / 155 |
| GObject-2.0 | 295 / 333 (88.6%) | 24 | 0 | 14 | 100.0% | 3 / 3 (100.0%) | 8 / 8 (100.0%) | 9 / 32 |
| GLib-2.0 | 1309 / 1528 (85.7%) | 123 | 0 | 96 | 100.0% | - | - | 32 / 32 |
| Adw-1 | 1097 / 1105 (99.3%) | 6 | 0 | 2 | 100.0% | 52 / 53 (98.1%) | 444 / 446 (99.6%) | 83 / 83 |
| Pango-1.0 | 402 / 446 (90.1%) | 29 | 0 | 15 | 100.0% | - | 7 / 7 (100.0%) | 31 / 31 |
| PangoCairo-1.0 | 30 / 30 (100.0%) | 0 | 0 | 0 | 100.0% | - | - | 2 / 2 |

## What keeps the rest out

One row per construct: the first one that stops each item, so an item
counts once even if more than one thing in it is missing. The namespace
columns count items (callables, signals and properties together).

| Construct | Status | Items | Gtk | Gdk | Gsk | Gio | GObject | GLib | Adw | Pango | PangoCairo | Examples | Roadmap |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| array of numbers or pointers | understood | 133 | 5 | 4 | 6 | 37 | 5 | 71 | 4 | 1 |  |  | After that: arrays |
| array of structs | understood | 71 | 14 | 1 | 11 | 20 | 9 | 11 |  | 5 |  |  | After that: arrays |
| caller-allocated out parameter | understood | 30 | 1 | 1 | 6 | 10 |  | 5 |  | 7 |  |  | Open: Graphene's SIMD types, opaque structs |
| inout parameter | understood | 21 | 1 | 1 | 2 |  |  | 11 |  | 6 |  |  | After that: inout parameters |
| out parameter holding array of numbers or pointers | understood | 13 | 1 | 1 |  | 3 |  | 5 |  | 3 |  |  | After that: arrays |
| array of objects | understood | 10 | 3 | 2 |  | 3 |  |  | 2 |  |  |  | After that: arrays |
| callback without user_data | understood | 10 | 4 |  |  | 2 | 1 | 3 |  |  |  |  | Next: callbacks, the rest |
| array of fundamental values | understood | 8 | 2 |  | 2 |  | 4 |  |  |  |  |  | After that: arrays |
| GLib container (List) | understood | 6 | 1 |  |  | 3 | 1 |  |  | 1 |  |  | Next: GLib containers |
| property: Gtk.Expression (fundamental type) | understood | 6 | 5 |  |  |  |  |  | 1 |  |  |  |  |
| property: array of numbers or pointers | understood | 6 |  |  |  | 6 |  |  |  |  |  |  | After that: arrays |
| array of enums or flags | understood | 5 | 4 |  |  |  |  |  |  | 1 |  |  | After that: arrays |
| callback type without user_data | understood | 4 |  | 2 |  |  | 2 |  |  |  |  |  | Next: callbacks, the rest |
| out parameter holding array of strings | understood | 4 |  |  |  | 1 |  | 3 |  |  |  |  | After that: arrays |
| out parameter holding array of structs | understood | 4 | 1 | 2 |  |  |  |  |  | 1 |  |  | After that: arrays |
| array of strings | understood | 3 |  |  |  |  | 1 | 2 |  |  |  |  | After that: arrays |
| callback type: argument array | understood | 3 |  |  | 1 |  | 1 | 1 |  |  |  |  | Next: callbacks, the rest |
| out parameter holding array of objects | understood | 3 |  |  |  |  |  |  |  | 3 |  |  | After that: arrays |
| signal argument: array of strings | understood | 3 |  |  |  | 3 |  |  |  |  |  |  | After that: arrays |
| signal argument: out parameter holding number or pointer | understood | 3 | 2 |  |  |  |  |  | 1 |  |  |  |  |
| string array passed with transfer | understood | 3 |  |  |  |  |  | 3 |  |  |  |  | After that: arrays |
| GLib container (HashTable) | understood | 2 |  |  |  |  |  | 2 |  |  |  |  | Next: GLib containers |
| GLib container (Tree) | understood | 2 |  |  |  | 2 |  |  |  |  |  |  | Next: GLib containers |
| array of boolean values | understood | 2 |  |  |  |  |  | 2 |  |  |  |  | After that: arrays |
| array of variant values | understood | 2 |  |  |  |  |  | 2 |  |  |  |  | After that: arrays |
| callback type: result string | understood | 2 |  |  |  |  |  | 2 |  |  |  |  | Next: callbacks, the rest |
| property: GLib container (List) | understood | 2 |  |  |  | 2 |  |  |  |  |  |  |  |
| signal argument: array of numbers or pointers | understood | 2 |  |  |  | 2 |  |  |  |  |  |  | After that: arrays |
| callback type: argument out | understood | 1 |  | 1 |  |  |  |  |  |  |  |  | Next: callbacks, the rest |
| callback type: result fundamental | understood | 1 |  |  | 1 |  |  |  |  |  |  |  | Next: callbacks, the rest |
| out parameter holding GLib container (SList) | understood | 1 |  |  |  |  |  |  |  | 1 |  |  | Next: GLib containers |
| property: ParamSpec | understood | 1 |  |  |  |  |  |  | 1 |  |  |  | Next: ParamSpec values |
| signal argument: array of objects | understood | 1 |  |  |  | 1 |  |  |  |  |  |  | After that: arrays |
| signal argument: out parameter holding struct | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |  |
| signal argument: string | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |  |
| type unknown to Tapi | unsupported | 1 |  |  | 1 |  |  |  |  |  |  | cairo.Path |  |
| the tapi.boxed handle frees its value when collected | withheld | 87 | 10 | 9 | 8 | 14 | 1 | 30 | 2 | 13 |  |  |  |
| GHashTable's own API, for raw C pointers | withheld | 46 |  |  |  |  |  | 46 |  |  |  |  |  |
| takes raw C memory and its GDestroyNotify | withheld | 23 |  | 4 |  | 6 |  | 11 |  | 2 |  |  |  |
| its callback gets no user_data | withheld | 5 |  |  |  | 1 |  | 4 |  |  |  |  |  |
| raw gpointer data with no lifetime management | withheld | 5 |  |  |  |  | 5 |  |  |  |  |  |  |
| registers C functions for C data | withheld | 5 |  |  |  |  | 1 | 4 |  |  |  |  |  |
| reference counting belongs to tapi.ownership; use handles | withheld | 4 |  |  |  |  | 4 |  |  |  |  |  |  |
| takes a raw GValue; use tapi.property (prop/get, prop/set!) | withheld | 2 |  |  |  |  | 2 |  |  |  |  |  |  |
| GIR says transfer=full, but it returns its own argument | withheld | 1 |  | 1 |  |  |  |  |  |  |  |  |  |
| GLib-internal compatibility hook | withheld | 1 |  |  |  |  | 1 |  |  |  |  |  |  |
| an inline C function, for a C scope | withheld | 1 |  |  |  |  |  | 1 |  |  |  |  |  |
| implemented by a loadable module, not by Gio | withheld | 1 |  |  |  | 1 |  |  |  |  |  |  |  |
| its mapping answers a raw pointer | withheld | 1 |  |  |  | 1 |  |  |  |  |  |  |  |
| takes a C marshaller and a C function | withheld | 1 | 1 |  |  |  |  |  |  |  |  |  |  |

A blank Roadmap cell means the construct is not on the roadmap yet.
