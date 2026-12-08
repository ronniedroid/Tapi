# Support matrix

Made by `jolt run -m support` (dev/support.clj) from the GIR files of gtk4 4.24.2, gio-2.0 2.90.2, gobject-2.0 2.90.2, glib-2.0 2.90.2, libadwaita-1 1.10.0, pango 1.58.2.

Generated; do not edit. Each callable, signal and property of these GIR
namespaces has one status:

- **implemented**: the generator emits it; for a property, `gi.property` reads and writes it.
- **understood**: clj-gi parses it and can express its C types, but the marshalling it needs is not written yet. The generator skips it and lists it at the end of the generated file.
- **unsupported**: a type in it can't be expressed yet.
- **withheld**: it marshals fine but is deliberately not bound.

Only introspectable, non-deprecated items count. *Expressible* is
everything but unsupported: it includes understood items, which do not
work yet, so it is not coverage. Properties are judged by their GIR type
(`gi.property` decides at run time by GType), so their column is a close
estimate. *Types generated* counts classes, interfaces and boxed records
with a namespace under `generated/`; the rest can be generated on demand.

## By namespace

| Namespace | Callables implemented | understood | unsupported | withheld | Expressible | Signals implemented | Properties implemented | Types generated |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Gtk-4.0 | 2869 / 2986 (96.1%) | 84 | 23 | 10 | 99.2% | 333 / 337 (98.8%) | 1240 / 1247 (99.4%) | 29 / 316 |
| Gdk-4.0 | 506 / 560 (90.4%) | 32 | 12 | 10 | 97.9% | 34 / 35 (97.1%) | 125 / 128 (97.7%) | 1 / 62 |
| Gsk-4.0 | 258 / 311 (83.0%) | 26 | 19 | 8 | 93.9% | - | 4 / 4 (100.0%) | 0 / 52 |
| Gio-2.0 | 1570 / 1734 (90.5%) | 136 | 14 | 14 | 99.2% | 73 / 79 (92.4%) | 251 / 265 (94.7%) | 12 / 157 |
| GObject-2.0 | 293 / 335 (87.5%) | 19 | 10 | 13 | 97.0% | 3 / 3 (100.0%) | 8 / 8 (100.0%) | 3 / 34 |
| GLib-2.0 | 1282 / 1523 (84.2%) | 197 | 14 | 30 | 99.1% | - | - | 0 / 35 |
| Adw-1 | 1091 / 1105 (98.7%) | 12 | 0 | 2 | 100.0% | 52 / 53 (98.1%) | 443 / 446 (99.3%) | 7 / 94 |
| Pango-1.0 | 371 / 446 (83.2%) | 53 | 9 | 13 | 98.0% | - | 7 / 7 (100.0%) | 0 / 26 |

## What keeps the rest out

One row per construct: the first one that stops each item, so an item
counts once even if more than one thing in it is missing. The namespace
columns count items (callables, signals and properties together).

| Construct | Status | Items | Gtk | Gdk | Gsk | Gio | GObject | GLib | Adw | Pango | Examples | Roadmap |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| array of numbers or pointers | understood | 130 | 4 | 4 | 5 | 36 | 5 | 71 | 4 | 1 |  | After that: arrays |
| caller-allocated out parameter | understood | 103 | 37 | 6 | 15 | 12 | 2 | 4 | 6 | 21 |  | Next: unions and generated structs |
| GLib container (List) | understood | 62 | 15 | 4 |  | 39 | 1 |  |  | 3 |  | Next: GLib containers |
| out parameter holding string | understood | 49 | 8 | 2 |  | 13 |  | 23 |  | 3 |  | Next: callbacks (out parameters holding strings) |
| GLib container (HashTable) | understood | 44 |  |  |  |  |  | 44 |  |  |  | Next: GLib containers |
| callback without user_data | understood | 37 | 3 | 4 |  | 10 | 1 | 17 |  | 2 |  | Next: callbacks with user_data and destroy notify |
| inout parameter | understood | 21 | 1 | 1 | 2 |  |  | 11 |  | 6 |  | After that: inout parameters |
| several callbacks in one call | understood | 19 | 2 |  |  | 9 | 3 | 5 |  |  |  | Next: callbacks with user_data and destroy notify |
| GLib container (SList) | understood | 14 | 5 | 3 |  |  |  | 1 |  | 5 |  | Next: GLib containers |
| out parameter holding array of numbers or pointers | understood | 13 | 1 | 1 |  | 3 |  | 5 |  | 3 |  | After that: arrays |
| array of structs | understood | 12 |  |  |  | 6 |  | 3 |  | 3 |  | After that: arrays |
| array of objects | understood | 10 | 3 | 2 |  | 3 |  |  | 2 |  |  | After that: arrays |
| property: GVariant | understood | 9 | 2 |  |  | 6 |  |  | 1 |  |  | Next: GVariant and ParamSpec values |
| array of fundamental values | understood | 8 | 2 |  | 2 |  | 4 |  |  |  |  | After that: arrays |
| property: Gtk.Expression (fundamental type) | understood | 6 | 5 |  |  |  |  |  | 1 |  |  |  |
| property: array of numbers or pointers | understood | 6 |  |  |  | 6 |  |  |  |  |  | After that: arrays |
| callback type without user_data | understood | 5 |  | 2 |  | 1 | 2 |  |  |  |  | Next: callbacks with user_data and destroy notify |
| out parameter holding array of strings | understood | 4 |  |  |  | 1 |  | 3 |  |  |  | After that: arrays |
| out parameter holding array of structs | understood | 4 | 1 | 2 |  |  |  |  |  | 1 |  | After that: arrays |
| callback type: struct by value | understood | 3 |  |  | 1 |  | 1 | 1 |  |  | Graphene.Point, GObject.Value, GLib.LogField | Next: callbacks with user_data and destroy notify |
| out parameter holding array of objects | understood | 3 |  |  |  |  |  |  |  | 3 |  | After that: arrays |
| signal argument: array of strings | understood | 3 |  |  |  | 3 |  |  |  |  |  | After that: arrays |
| signal argument: out parameter holding number or pointer | understood | 3 | 2 |  |  |  |  |  | 1 |  |  |  |
| string array passed with transfer | understood | 3 |  |  |  |  |  | 3 |  |  |  | After that: arrays |
| GLib container (Tree) | understood | 2 |  |  |  | 2 |  |  |  |  |  | Next: GLib containers |
| array of boolean values | understood | 2 |  |  |  |  |  | 2 |  |  |  | After that: arrays |
| array of enums or flags | understood | 2 | 1 |  |  |  |  |  |  | 1 |  | After that: arrays |
| array of strings | understood | 2 |  |  |  |  |  | 2 |  |  |  | After that: arrays |
| callback type: argument out | understood | 2 |  | 1 |  | 1 |  |  |  |  |  | Next: callbacks with user_data and destroy notify |
| callback type: result string | understood | 2 |  |  |  |  |  | 2 |  |  |  | Next: callbacks with user_data and destroy notify |
| property: GLib container (List) | understood | 2 |  |  |  | 2 |  |  |  |  |  |  |
| signal argument: array of numbers or pointers | understood | 2 |  |  |  | 2 |  |  |  |  |  | After that: arrays |
| callback type: result fundamental | understood | 1 |  |  | 1 |  |  |  |  |  |  | Next: callbacks with user_data and destroy notify |
| callback type: type unknown to clj-gi | understood | 1 | 1 |  |  |  |  |  |  |  | cairo.Context | Next: callbacks with user_data and destroy notify |
| out parameter holding GLib container (SList) | understood | 1 |  |  |  |  |  |  |  | 1 |  | Next: GLib containers |
| property: ParamSpec | understood | 1 |  |  |  |  |  |  | 1 |  |  | Next: GVariant and ParamSpec values |
| signal argument: array of objects | understood | 1 |  |  |  | 1 |  |  |  |  |  | After that: arrays |
| signal argument: out parameter holding struct | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |
| signal argument: string | understood | 1 | 1 |  |  |  |  |  |  |  |  |  |
| struct by value | unsupported | 76 | 19 | 1 | 12 | 14 | 10 | 11 |  | 9 | Gsk.ColorStop, Gio.OutputVector, GObject.Value, Pango.LogAttr | Next: unions and generated structs |
| type unknown to clj-gi | unsupported | 26 | 4 | 12 | 7 |  |  | 3 |  |  | cairo.Context, cairo.Region, GLib.Mutex, cairo.Surface | Next: unions and generated structs (for unions such as GLib.Mutex) |
| property: type unknown to clj-gi | unsupported | 3 |  | 3 |  |  |  |  |  |  | cairo.Region |  |
| the gi.boxed handle frees its value when collected | withheld | 87 | 10 | 9 | 8 | 14 | 1 | 30 | 2 | 13 |  |  |
| raw gpointer data with no lifetime management | withheld | 5 |  |  |  |  | 5 |  |  |  |  |  |
| reference counting belongs to gi.ownership; use handles | withheld | 4 |  |  |  |  | 4 |  |  |  |  |  |
| takes a raw GValue; use gi.property (prop/get, prop/set!) | withheld | 2 |  |  |  |  | 2 |  |  |  |  |  |
| GIR says transfer=full, but it returns its own argument | withheld | 1 |  | 1 |  |  |  |  |  |  |  |  |
| GLib-internal compatibility hook | withheld | 1 |  |  |  |  | 1 |  |  |  |  |  |

A blank Roadmap cell means the construct is not on the roadmap yet.
