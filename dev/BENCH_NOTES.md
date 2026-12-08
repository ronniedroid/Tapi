# Binding overhead benchmark (2026-12-08)

The same operations in C, clj-gi, PyGObject and gjs, GTK 4.24.2, best of 3:

| Operation                     | C / Vala | clj-gi | PyGObject | gjs |
|-------------------------------|----------|--------|-----------|-----|
| setter (set_margin_top)       | 7.5 ns   | 39 ns  | 686 ns    | 314 ns |
| getter (get_margin_top)       | 7.4 ns   | 35 ns  | 605 ns    | 293 ns |
| new button + free             | 23 µs    | 33 µs  | 33 µs     | 33 µs  |
| emit "clicked" -> handler     | 0.2 µs   | 1.8 µs | 1.3 µs    | 1.6 µs |
| append + remove child (box)   | 1.1 µs   | 6.4 µs | 2.9 µs    | 2.4 µs |
| connect a handler             |          | 2.6 µs | 1.6 µs*   | 3.1 µs |

Run with:

- C: `gcc -O2 dev/bench_c.c -o bench $(pkg-config --cflags --libs gtk4) && ./bench`
- clj-gi: `jolt run -m bench` (dev/bench.clj)
- PyGObject 3.58.1: `python3 dev/bench_py.py`
- gjs 1.90.2: `gjs -m dev/bench_gjs.js`

Notes:

- Loop cost is included: an empty Python loop+call is 38 ns, gjs 3 ns.
- "new button + free" includes collecting the handles for clj-gi and gjs
  (both free through their collector).
- \* PyGObject's connect slows as handlers pile up on one object: 1.6 µs
  each for the first 100, 3.2 µs at 1000, 21 µs at 10000. The script's
  82 µs comes from piling up 23,000 handlers. clj-gi and gjs stay flat.
- Emit: ~1.55 µs of clj-gi's 1.8 µs is Jolt's foreign-callable entry. clj-gi's
  own dispatch is ~0.25 µs.
- Append/remove includes two notify::parent callbacks (tree rooting, see
  gi.ownership), each paying Jolt's callable entry.

## Signal path rewrite (2026-12-08)

Before, each connection built its own foreign-callable with `eval`, and each
emission went through varargs, `apply`, `butlast`, lazy `map` and a handle
lookup. Now one callable per C signature is cached and reused (the handler id
arrives as user_data), and a handler is a fixed-arity function with its
converters chosen at connect time.

| Operation         | before  | after  |
|-------------------|---------|--------|
| emit -> handler   | 2.7 µs  | 1.8 µs |
| connect a handler | 1.28 ms | 2.6 µs |

## Built binary and startup (2026-12-08)

`jolt build -m bench` against `jolt run -m bench`: calls ~20% faster, emit and
append/remove ~10% faster, creation and connect unchanged. `--opt` and
`--direct-link` measured the same as the default build.

| Operation           | jolt run | binary |
|---------------------|----------|--------|
| setter              | 39 ns    | 31 ns  |
| getter              | 35 ns    | 27 ns  |
| emit -> handler     | 1.8 µs   | 1.6 µs |
| append + remove     | 6.3 µs   | 5.7 µs |

Startup to gtk_init plus one button in a box, process wall time and peak RSS:

| clj-gi binary | jolt run       | PyGObject     | gjs           |
|---------------|----------------|---------------|---------------|
| 0.19 s, 125 MB | 0.25 s, 175 MB | 0.15 s, 65 MB | 0.10 s, 67 MB |

## Binary size without eval (2026-12-08)

`connect!` used `eval` to build callables, and an `eval` the build can reach
stops `--closed-world` from tree-shaking. Descriptors now come from the
`gi.signal/sig` macro, which builds the callable at compile time.
`dev/size_probe.clj` (gtk_init, a button with a clicked handler, a box):

| Build flags                              | with eval | without |
|------------------------------------------|-----------|---------|
| `--opt`                                  | 24.0 MB   | 14.7 MB |
| `--opt --closed-world`                   | 23.9 MB (not shaken) | 11.8 MB |
| `--opt --closed-world --boot small`      | 17.1 MB (not shaken) | 8.7 MB  |

`dev/bench.clj` itself still cannot be tree-shaken (something in its `-main`
resolves vars at run time); that is the bench, not clj-gi.
