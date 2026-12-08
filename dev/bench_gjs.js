// Same five operations as bench_c.c, in gjs. Best of 3.
// Run: gjs -m dev/bench_gjs.js
import Gtk from 'gi://Gtk?version=4.0';
import GLib from 'gi://GLib';
import System from 'system';

function T(label, n, body) {
  for (let i = 0; i < 1000; i++) body();
  let best = Infinity;
  for (let r = 0; r < 3; r++) {
    const t0 = GLib.get_monotonic_time();
    for (let i = 0; i < n; i++) body();
    best = Math.min(best, (GLib.get_monotonic_time() - t0) * 1000 / n);
  }
  print(`${label.padEnd(28)} ${best.toFixed(1).padStart(10)} ns`);
}

Gtk.init();
const b = Gtk.Button.new_with_label('x');
const bx = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL});
let counter = 0;
let sink = 0;

T('(empty loop + call)', 2000000, () => {});
T('setter (set_margin_top)', 2000000, () => b.set_margin_top(3));
T('getter (get_margin_top)', 2000000, () => { sink += b.get_margin_top(); });
// gjs has no explicit free: the wrapper is dropped and collected by GC.
// Force a GC after each round so collection cost is counted, not deferred.
T('new button + free', 200000, () => Gtk.Button.new_with_label('y'));
System.gc();
const t0 = GLib.get_monotonic_time();
for (let i = 0; i < 200000; i++) Gtk.Button.new_with_label('y');
System.gc();
print(`${'  (incl. forced GC)'.padEnd(28)} ${((GLib.get_monotonic_time() - t0) * 1000 / 200000).toFixed(1).padStart(10)} ns`);
b.connect('clicked', () => { counter++; });
T('emit clicked -> handler', 1000000, () => b.emit('clicked'));
T('append + remove child', 200000, () => { bx.append(b); bx.remove(b); });
const x = Gtk.Button.new_with_label('z');
T('connect clicked', 20000, () => x.connect('clicked', () => {}));
