#include <gtk/gtk.h>
#include <stdio.h>
static long counter = 0;
static void on_clicked(GtkButton *b, gpointer d) { counter++; }
static double now(void) { return g_get_monotonic_time() * 1000.0; }
#define T(label, n, body) do { for (int i_ = 0; i_ < 1000; i_++) { body; } \
  double t0 = now(); for (long i_ = 0; i_ < (n); i_++) { body; } \
  printf("%-28s %8.1f ns\n", label, (now() - t0) / (n)); } while (0)
int main(void) {
  gtk_init();
  GtkWidget *b = gtk_button_new_with_label("x"); g_object_ref_sink(b);
  GtkWidget *bx = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0); g_object_ref_sink(bx);
  volatile int sink = 0;
  T("setter (set_margin_top)", 2000000, gtk_widget_set_margin_top(b, 3));
  T("getter (get_margin_top)", 2000000, sink += gtk_widget_get_margin_top(b));
  T("new button + free", 200000, { GtkWidget *x = gtk_button_new_with_label("y"); g_object_ref_sink(x); g_object_unref(x); });
  g_signal_connect(b, "clicked", G_CALLBACK(on_clicked), NULL);
  T("emit clicked -> handler", 1000000, g_signal_emit_by_name(b, "clicked"));
  T("append + remove child", 200000, { gtk_box_append(GTK_BOX(bx), b); gtk_box_remove(GTK_BOX(bx), b); });
  return 0;
}
