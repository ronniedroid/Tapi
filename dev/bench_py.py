# Same five operations as bench_c.c, in PyGObject. Best of 3.
# Run: python3 dev/bench_py.py
import time, gi
gi.require_version("Gtk", "4.0")
from gi.repository import Gtk

def T(label, n, body):
    for _ in range(1000): body()
    best = float("inf")
    for _ in range(3):
        t0 = time.perf_counter_ns()
        for _ in range(n): body()
        best = min(best, (time.perf_counter_ns() - t0) / n)
    print(f"{label:<28} {best:10.1f} ns")

Gtk.init()
b = Gtk.Button.new_with_label("x")
bx = Gtk.Box(orientation=Gtk.Orientation.VERTICAL)
counter = 0
def on_clicked(_b):
    global counter; counter += 1
def nop(): pass

T("(empty loop + call)", 2000000, nop)
T("setter (set_margin_top)", 2000000, lambda: b.set_margin_top(3))
T("getter (get_margin_top)", 2000000, lambda: b.get_margin_top())
T("new button + free", 200000, lambda: Gtk.Button.new_with_label("y"))
b.connect("clicked", on_clicked)
T("emit clicked -> handler", 1000000, lambda: b.emit("clicked"))
def ar(): bx.append(b); bx.remove(b)
T("append + remove child", 200000, ar)
x = Gtk.Button.new_with_label("z")
T("connect clicked", 20000, lambda: x.connect("clicked", on_clicked))
