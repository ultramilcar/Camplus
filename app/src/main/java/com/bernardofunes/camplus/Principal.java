package com.bernardofunes.camplus;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Range;
import android.view.Gravity;
import android.view.OrientationEventListener;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntFunction;

public class Principal extends Activity implements TextureView.SurfaceTextureListener {
    private static final int FONDO = 0xFF171717, TARJETA = 0xFF222222, ELEVADO = 0xFF2E2E2E, GRIS = 0xFF858585,
            TENUE = 0xFFB5B5B5, CLARO = 0xFFEDEDEB;
    private static final double[][] GRUPOS = {{9, 20}, {35, 80}, {80, 150}, {150, 260}};

    static volatile boolean visible;
    private static Principal actual;

    private interface Tarea {
        void haz() throws Exception;
    }

    private final Handler hilo = new Handler(Looper.getMainLooper());
    private final ExecutorService trabajo = Executors.newSingleThreadExecutor();
    private final ExecutorService red = Executors.newSingleThreadExecutor();
    private Camara camara;
    private List<Lente> lentes = new ArrayList<>();
    private Lente lente;
    private Lente.Modo modo;
    private volatile SurfaceTexture superficie;
    private volatile boolean parar;
    private boolean ocupada, pedido;
    private OrientationEventListener giro;
    private Actualizador.Nueva nueva;

    private TextureView vista;
    private TextView estado, botonManual, botonTodo, botonUltra, botonActualizar;
    private LinearLayout filaLentes, filaModos, filaRaw, panelManual;
    private View obturador;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        actual = this;
        camara = new Camara(this, this::decir);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setDecorFitsSystemWindows(false);
        setContentView(pantalla());
        giro = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int g) {
                if (g != ORIENTATION_UNKNOWN) camara.ajustes.giro = (g + 45) / 90 * 90 % 360;
            }
        };
    }

    @Override
    protected void onResume() {
        super.onResume();
        visible = true;
        parar = false;
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            giro.enable();
            iniciar();
        } else if (!pedido) {
            pedido = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
        } else {
            decir("Falta el permiso de cámara. Actívelo en los ajustes de la app.");
        }
    }

    @Override
    protected void onPause() {
        visible = false;
        parar = true;
        giro.disable();
        trabajo.execute(camara::cerrar);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (actual == this) actual = null;
        trabajo.shutdown();
        red.shutdown();
        super.onDestroy();
    }

    private void iniciar() {
        if (lente != null) {
            preparar();
            return;
        }
        en(() -> {
            List<Lente> l = Lente.todas(getSystemService(CameraManager.class));
            hilo.post(() -> {
                lentes = l;
                if (l.isEmpty()) decir("El teléfono no entregó ninguna cámara.");
                else if (lente == null) elegir(l.get(0));
            });
        });
    }

    // ---------- Elección ----------

    private void elegir(Lente l) {
        lente = l;
        camara.ajustes.enfoque = -1;
        modo = l.busca(9, 20, ImageFormat.JPEG, null);
        if (modo == null) modo = l.busca(0, 1000, ImageFormat.JPEG, null);
        pintar();
        panel();
        proporcion();
        preparar();
    }

    private void elegir(Lente.Modo m) {
        modo = m;
        pintar();
        preparar();
    }

    private void pintar() {
        filaLentes.removeAllViews();
        for (Lente l : lentes) {
            TextView t = boton(l.nombre, l == lente, v -> {
                if (!ocupada) elegir(l);
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(40));
            p.rightMargin = dp(8);
            filaLentes.addView(t, p);
        }
        filaModos.removeAllViews();
        filaRaw.removeAllViews();
        boolean primera = lentes.indexOf(lente) == 0;
        Lente.Modo grande = null;
        for (double[] g : GRUPOS) {
            Lente.Modo m = lente.busca(g[0], g[1], ImageFormat.JPEG, null);
            if (m != null) {
                grande = m;
                opcion(filaModos, Lente.mp(m.t), m);
            } else if (primera && g[0] != 80) {
                opcion(filaModos, (g[0] == 9 ? "12.5" : g[0] == 35 ? "50" : "200") + " MP", null);
            }
        }
        if (grande == null && !primera) {
            Lente.Modo m = lente.busca(0, 1000, ImageFormat.JPEG, null);
            opcion(filaModos, Lente.mp(m.t), m);
        }
        Lente.Modo raw = lente.busca(0, 1000, ImageFormat.RAW_SENSOR, false), rawMax = lente.busca(0, 1000, ImageFormat.RAW_SENSOR, true);
        opcion(filaRaw, raw == null ? "RAW" : "RAW " + Lente.mp(raw.t), raw);
        if (rawMax != null) opcion(filaRaw, "RAW " + Lente.mp(rawMax.t), rawMax);
        botonManual = boton("Manual", camara.ajustes.manual, v -> {
            if (ocupada) return;
            camara.ajustes.manual = !camara.ajustes.manual;
            pintar();
            panel();
            en(camara::repetir);
        });
        pesar(filaRaw, botonManual);
    }

    private void opcion(LinearLayout fila, String texto, Lente.Modo m) {
        TextView t = boton(m == null ? texto + "\nNo disponible" : texto, m != null && m.equals(modo), v -> {
            if (m == null) decir("El teléfono no le ofrece " + texto + " a otras apps con esta cámara.");
            else if (!ocupada) elegir(m);
        });
        if (m == null) {
            t.setTextSize(12);
            t.setTextColor(GRIS);
        }
        pesar(fila, t);
    }

    private void pesar(LinearLayout fila, View v) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(44), 1);
        if (fila.getChildCount() > 0) p.leftMargin = dp(8);
        fila.addView(v, p);
    }

    /** Controles de ISO, velocidad y enfoque, con los límites reales de la cámara elegida. */
    private void panel() {
        panelManual.removeAllViews();
        panelManual.setVisibility(camara.ajustes.manual ? View.VISIBLE : View.GONE);
        Camara.Ajustes a = camara.ajustes;
        Range<Integer> iso = lente.c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        Range<Long> x = lente.c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        if (lente.puede(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) && iso != null && x != null) {
            a.iso = Camara.limitar(iso, a.iso);
            a.exposicion = Camara.limitar(x, a.exposicion);
            control("ISO", sitio(iso.getLower(), iso.getUpper(), a.iso), v -> {
                a.iso = Camara.limitar(iso, (int) Math.round(escala(iso.getLower(), iso.getUpper(), v)));
                return String.valueOf(a.iso);
            });
            control("Velocidad", sitio(x.getLower(), x.getUpper(), a.exposicion), v -> {
                a.exposicion = Camara.limitar(x, Math.round(escala(x.getLower(), x.getUpper(), v)));
                return Camara.velocidad(a.exposicion);
            });
        } else {
            TextView t = texto("El teléfono no permite ISO ni velocidad manual con esta cámara.", 13, TENUE);
            panelManual.addView(t);
        }
        Float cerca = lente.c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
        if (cerca != null && cerca > 0) {
            control("Enfoque", a.enfoque < 0 ? 0 : 1 + Math.round(a.enfoque / cerca * 999), v -> {
                a.enfoque = v == 0 ? -1 : (v - 1) / 999f * cerca;
                return v == 0 ? "Auto" : a.enfoque < 0.02f ? "Lejos" : a.enfoque < 1 ? String.format(Locale.US, "%.1f m", 1 / a.enfoque)
                        : Math.round(100 / a.enfoque) + " cm";
            });
        }
    }

    private static double escala(double min, double max, int v) {
        min = Math.max(1, min);
        return min * Math.pow(max / min, v / 1000.0);
    }

    private static int sitio(double min, double max, double v) {
        min = Math.max(1, min);
        return max <= min ? 0 : (int) Math.round(1000 * Math.log(Math.max(min, v) / min) / Math.log(max / min));
    }

    private void control(String nombre, int inicial, IntFunction<String> cambia) {
        LinearLayout f = new LinearLayout(this);
        f.setGravity(Gravity.CENTER_VERTICAL);
        TextView valor = texto(cambia.apply(inicial), 13, CLARO);
        valor.setGravity(Gravity.END);
        SeekBar s = new SeekBar(this);
        s.setMax(1000);
        s.setProgress(inicial);
        s.setProgressTintList(ColorStateList.valueOf(CLARO));
        s.setThumbTintList(ColorStateList.valueOf(CLARO));
        s.setContentDescription(nombre);
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private long antes;

            @Override
            public void onProgressChanged(SeekBar b, int v, boolean suya) {
                if (!suya) return;
                valor.setText(cambia.apply(v));
                if (System.currentTimeMillis() - antes > 120 && !ocupada) {
                    antes = System.currentTimeMillis();
                    en(camara::repetir);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar b) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar b) {
                if (!ocupada) en(camara::repetir);
            }
        });
        f.addView(texto(nombre, 13, TENUE), new LinearLayout.LayoutParams(dp(72), -2));
        f.addView(s, new LinearLayout.LayoutParams(0, dp(36), 1));
        f.addView(valor, new LinearLayout.LayoutParams(dp(64), -2));
        panelManual.addView(f);
    }

    // ---------- Cámara ----------

    private void preparar() {
        Lente l = lente;
        Lente.Modo m = modo;
        if (l == null || superficie == null || !visible) return;
        en(() -> {
            SurfaceTexture st = superficie;
            if (st == null || parar) return;
            decir("Preparando " + Lente.mp(m.t) + "…");
            camara.preparar(l, m, st);
            decir("Listo: " + (m.raw() ? "RAW " : "") + m.t.getWidth() + " × " + m.t.getHeight() + " (" + Lente.mp(m.t) + ")");
        });
    }

    private void tomar() {
        Lente l = lente;
        Lente.Modo m = modo;
        if (ocupada || l == null || superficie == null) return;
        ocupar(true);
        en(() -> {
            try {
                decir("Tomando la foto. No mueva el teléfono…");
                camara.preparar(l, m, superficie);
                volver(l, m, "Guardada en Descargas\n" + camara.tomar(prefijo(0)));
            } catch (Exception e) {
                camara.informe.anota("\nFALLÓ " + l.nombre + " (cámara " + l.id + ") " + m.nombre() + ": " + e);
                throw e;
            } finally {
                hilo.post(() -> ocupar(false));
            }
        });
    }

    private static final class Paso {
        final Lente l;
        final Lente.Modo m;
        final boolean manual;

        Paso(Lente l, Lente.Modo m, boolean manual) {
            this.l = l;
            this.m = m;
            this.manual = manual;
        }
    }

    /** Toma una foto con cada opción disponible y al final guarda el informe. */
    private void todo() {
        if (lente == null || superficie == null) return;
        if (ocupada) {
            parar = true;
            decir("Deteniendo…");
            return;
        }
        List<Paso> pasos = new ArrayList<>();
        for (Lente l : lentes) {
            boolean alguno = false;
            for (double[] g : GRUPOS)
                for (boolean max : new boolean[]{false, true}) {
                    Lente.Modo m = l.busca(g[0], g[1], ImageFormat.JPEG, max);
                    if (m != null && (l.trasera() || !alguno)) {
                        pasos.add(new Paso(l, m, false));
                        alguno = true;
                    }
                }
            if (!alguno) pasos.add(new Paso(l, l.busca(0, 1000, ImageFormat.JPEG, null), false));
            Lente.Modo raw = l.busca(0, 1000, ImageFormat.RAW_SENSOR, false);
            if (raw != null && l.trasera()) pasos.add(new Paso(l, raw, false));
        }
        Lente p = lentes.get(0);
        if (p.puede(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) pasos.add(new Paso(p, pasos.get(0).m, true));
        // Las cámaras no anunciadas van al final: si alguna traba el servicio, lo importante ya está guardado.
        pasos.sort((x, y) -> Boolean.compare(x.l.oculta, y.l.oculta));
        ocupar(true);
        parar = false;
        Camara.Ajustes a = camara.ajustes;
        boolean eraManual = a.manual;
        int iso = a.iso;
        long exp = a.exposicion;
        float foco = a.enfoque;
        en(() -> {
            int bien = 0, n = 0;
            try {
                for (int s = 3; s > 0 && !parar; s--) {
                    decir("Prueba completa: " + pasos.size() + " fotos. Deje el teléfono fijo… " + s);
                    Thread.sleep(1000);
                }
                for (Paso q : pasos) {
                    if (parar) break;
                    n++;
                    decir("Foto " + n + " de " + pasos.size() + ": " + q.l.nombre + ", " + (q.m.raw() ? "RAW " : "") + Lente.mp(q.m.t)
                            + (q.manual ? ", manual" : "") + "\nNo mueva el teléfono");
                    a.manual = q.manual;
                    a.enfoque = -1;
                    if (q.manual) {
                        a.iso = Camara.limitar(q.l.c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE), 200);
                        a.exposicion = Camara.limitar(q.l.c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE), 10_000_000L);
                    }
                    try {
                        camara.preparar(q.l, q.m, superficie);
                        camara.repetir();
                        camara.tomar(prefijo(n) + (q.manual ? "_manual" : ""));
                        bien++;
                    } catch (Exception | OutOfMemoryError e) {
                        camara.informe.anota("\nFALLÓ la foto " + n + ": " + q.l.nombre + " (cámara " + q.l.id + ") " + q.m.nombre() + ": " + e);
                        camara.cerrar();
                    }
                }
            } finally {
                a.manual = eraManual;
                a.iso = iso;
                a.exposicion = exp;
                a.enfoque = foco;
            }
            int b = bien, t = pasos.size();
            String archivo = informe();
            decir("Prueba terminada: " + b + " de " + t + " fotos\nEn Descargas, junto con " + archivo);
            hilo.post(() -> {
                ocupar(false);
                parar = !visible;
                String fin = estado.getText().toString();
                if (visible) {
                    Lente l = lente;
                    Lente.Modo m = modo;
                    trabajo.execute(() -> {
                        try {
                            if (superficie != null) camara.preparar(l, m, superficie);
                        } catch (Exception e) {
                            decir(fin + "\n" + e.getMessage());
                        }
                    });
                }
            });
        });
    }

    /** La misma escena en 12.5, 50 y 200 MP, y un solo archivo con lo necesario para compararlas. */
    private void dia() {
        if (ocupada || lentes.isEmpty() || superficie == null) return;
        Lente p = lentes.get(0), elegida = lente;
        Lente.Modo elegido = modo;
        List<Lente.Modo> l = new ArrayList<>();
        for (double[] g : GRUPOS) {
            Lente.Modo m = p.busca(g[0], g[1], ImageFormat.JPEG, null);
            if (m != null) l.add(m);
        }
        if (l.isEmpty()) l.add(p.busca(0, 1000, ImageFormat.JPEG, null));
        ocupar(true);
        parar = false;
        boolean eraManual = camara.ajustes.manual;
        en(() -> {
            java.io.ByteArrayOutputStream z = new java.io.ByteArrayOutputStream();
            StringBuilder fin = new StringBuilder();
            String fecha = fecha();
            try (java.util.zip.ZipOutputStream o = new java.util.zip.ZipOutputStream(z)) {
                for (int s = 3; s > 0 && !parar; s--) {
                    decir("Prueba de día: " + l.size() + " fotos. Deje el teléfono fijo… " + s);
                    Thread.sleep(1000);
                }
                camara.ajustes.manual = false;
                for (Lente.Modo m : l) {
                    if (parar) break;
                    String n = Lente.mp(m.t);
                    try {
                        decir("Tomando " + n + ".\nNo mueva el teléfono…");
                        for (int vez = 0; ; vez++) {
                            try {
                                camara.revelado = null;
                                camara.preparar(p, m, superficie);
                                camara.tomar("Camplus_" + fecha);
                                break;
                            } catch (Exception e) {
                                if (vez > 0 || parar) throw e;
                                camara.informe.anota("\n" + n + ": primer intento fallido, se repite: " + e);
                                camara.cerrar();
                                Thread.sleep(1500);
                            }
                        }
                        fin.append(n).append(" ✓  ");
                        decir("Preparando la comparación de " + n + "…");
                        String a = n.replace(" ", "");
                        mete(o, a + "_centro.jpg", Archivos.centro(this, camara.foto));
                        mete(o, a + "_vista.jpg", Archivos.vista(this, camara.foto));
                        Revelado r = camara.revelado;
                        if (r != null) {
                            if (r.mini[0] != null) {
                                short[] q = (short[]) r.mini[0];
                                java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(q.length * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                                b.asShortBuffer().put(q);
                                mete(o, a + "_sensor_1020x765x3.raw", b.array());
                            }
                            mete(o, a + "_mapa.txt", (r.mapaAncho + "x" + r.mapaAlto + "\n" + java.util.Arrays.toString(r.mapa)).getBytes(StandardCharsets.UTF_8));
                        }
                    } catch (Exception | OutOfMemoryError e) {
                        fin.append(n).append(" ✗  ");
                        camara.informe.anota("\nFALLÓ " + n + ": " + e);
                        camara.cerrar();
                        Thread.sleep(1500);
                    }
                }
                mete(o, "informe.txt", camara.informe.texto(this, lentes).getBytes(StandardCharsets.UTF_8));
            } finally {
                camara.ajustes.manual = eraManual;
            }
            String n = "Camplus_dia_" + fecha + ".zip";
            Archivos.guardar(this, n, "application/zip", o -> z.writeTo(o));
            volver(elegida, elegido, "Prueba terminada: " + fin + "\nEn Descargas: las fotos y " + n);
        });
    }

    private static void mete(java.util.zip.ZipOutputStream o, String nombre, byte[] b) throws java.io.IOException {
        o.putNextEntry(new java.util.zip.ZipEntry(nombre));
        o.write(b);
        o.closeEntry();
    }

    /** Deja la cámara lista otra vez sin borrar el mensaje. Se llama desde el hilo de trabajo. */
    private void volver(Lente l, Lente.Modo m, String mensaje) {
        decir(mensaje);
        parar = !visible;
        try {
            if (visible && superficie != null) camara.preparar(l, m, superficie);
        } catch (Exception e) {
            decir(mensaje + "\nLa cámara no volvió a abrir: cierre y abra la app.");
        }
        hilo.post(() -> ocupar(false));
    }

    private String informe() throws Exception {
        String n = "Camplus_informe_" + fecha() + ".txt";
        byte[] t = camara.informe.texto(this, lentes).getBytes(StandardCharsets.UTF_8);
        Archivos.guardar(this, n, "text/plain", o -> o.write(t));
        return n;
    }

    private static String fecha() {
        return new SimpleDateFormat("MMdd_HHmmss", Locale.US).format(new Date());
    }

    private static String prefijo(int n) {
        return "Camplus_" + fecha() + (n > 0 ? String.format(Locale.US, "_%02d", n) : "");
    }

    private void ocupar(boolean si) {
        ocupada = si;
        obturador.setAlpha(si ? 0.35f : 1);
        botonTodo.setText(si ? "Detener" : "Prueba completa");
    }

    private void en(Tarea t) {
        if (trabajo.isShutdown()) return;
        trabajo.execute(() -> {
            try {
                t.haz();
            } catch (Exception | OutOfMemoryError e) {
                android.util.Log.w("Camplus", e);
                decir("No se pudo: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                hilo.post(() -> ocupar(false));
            }
        });
    }

    private void decir(String s) {
        hilo.post(() -> estado.setText(s));
    }

    // ---------- Actualización ----------

    private void actualizar() {
        if (ocupada) return;
        Actualizador.Nueva n = nueva;
        botonActualizar.setEnabled(false);
        red.execute(() -> {
            String r;
            Actualizador.Nueva hallada = null;
            try {
                if (n == null) {
                    hallada = Actualizador.buscar(this);
                    r = hallada == null ? "Ya tiene la última versión." : "Hay una versión nueva: " + hallada.nombre + "\n" + hallada.notas;
                } else {
                    File f = Actualizador.descargar(this, n, v -> decir("Descargando " + v + " %"));
                    Actualizador.instalar(this, f);
                    r = "Instalando…";
                }
            } catch (Exception e) {
                r = "No se pudo actualizar: " + e.getMessage();
            }
            decir(r);
            Actualizador.Nueva h = hallada;
            hilo.post(() -> {
                nueva = h;
                botonActualizar.setEnabled(true);
                botonActualizar.setText(h == null ? "Actualizar" : "Instalar " + h.nombre);
            });
        });
    }

    static void fallo(int codigo) {
        Principal p = actual;
        if (p != null) p.decir("Android no instaló la actualización (código " + codigo + ").");
    }

    // ---------- Pantalla ----------

    private View pantalla() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setBackgroundColor(FONDO);
        r.setPadding(dp(16), dp(4), dp(16), dp(12));
        r.setOnApplyWindowInsetsListener((v, i) -> {
            android.graphics.Insets b = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(b.left + dp(16), b.top + dp(4), b.right + dp(16), b.bottom + dp(12));
            return WindowInsets.CONSUMED;
        });

        LinearLayout barra = fila();
        TextView t = texto("Camplus", 18, CLARO);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        TextView v = texto("  " + Actualizador.instalada(this).versionName + " · prueba", 12, GRIS);
        barra.addView(t);
        barra.addView(v, new LinearLayout.LayoutParams(0, -2, 1));
        botonActualizar = boton("Actualizar", false, x -> actualizar());
        barra.addView(botonActualizar, new LinearLayout.LayoutParams(-2, dp(36)));
        r.addView(barra, new LinearLayout.LayoutParams(-1, dp(48)));

        FrameLayout marco = new FrameLayout(this);
        vista = new TextureView(this);
        vista.setSurfaceTextureListener(this);
        marco.addView(vista, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        marco.addOnLayoutChangeListener((x, a, b, c, d, e, f, g, h) -> {
            if (c - a != g - e || d - b != h - f) hilo.post(this::proporcion);
        });
        r.addView(marco, new LinearLayout.LayoutParams(-1, 0, 1));

        estado = texto("Abriendo la cámara…", 13, CLARO);
        estado.setGravity(Gravity.CENTER);
        estado.setMinLines(2);
        estado.setMaxLines(4);
        agregar(r, estado, 8);

        filaLentes = fila();
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(filaLentes);
        agregar(r, hs, 8);
        filaModos = fila();
        agregar(r, filaModos, 8);
        filaRaw = fila();
        agregar(r, filaRaw, 8);
        panelManual = new LinearLayout(this);
        panelManual.setOrientation(LinearLayout.VERTICAL);
        panelManual.setVisibility(View.GONE);
        agregar(r, panelManual, 4);

        LinearLayout abajo = fila();
        botonUltra = boton("Prueba de día", false, x -> dia());
        abajo.addView(botonUltra, new LinearLayout.LayoutParams(0, dp(48), 1));
        obturador = new View(this);
        GradientDrawable o = new GradientDrawable();
        o.setShape(GradientDrawable.OVAL);
        o.setColor(CLARO);
        o.setStroke(dp(5), GRIS);
        obturador.setBackground(o);
        obturador.setContentDescription("Tomar foto");
        obturador.setOnClickListener(x -> tomar());
        LinearLayout.LayoutParams po = new LinearLayout.LayoutParams(dp(68), dp(68));
        po.setMargins(dp(14), 0, dp(14), 0);
        abajo.addView(obturador, po);
        botonTodo = boton("Prueba completa", false, x -> todo());
        abajo.addView(botonTodo, new LinearLayout.LayoutParams(0, dp(48), 1));
        agregar(r, abajo, 12);
        return r;
    }

    private void agregar(LinearLayout r, View v, int arriba) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(arriba);
        r.addView(v, p);
    }

    private LinearLayout fila() {
        LinearLayout f = new LinearLayout(this);
        f.setGravity(Gravity.CENTER_VERTICAL);
        return f;
    }

    private TextView texto(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView boton(String s, boolean activo, View.OnClickListener l) {
        TextView t = texto(s, 14, activo ? FONDO : CLARO);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(activo ? CLARO : TARJETA);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(ELEVADO), g, null));
        t.setSelected(activo);
        t.setOnClickListener(l);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    /** Ajusta la vista previa para que no se deforme. */
    private void proporcion() {
        if (lente == null) return;
        ViewGroup m = (ViewGroup) vista.getParent();
        android.util.Size s = Camara.tamanoVista(lente);
        int w = m.getWidth(), h = m.getHeight();
        if (w == 0 || h == 0) return;
        float k = Math.min((float) w / s.getHeight(), (float) h / s.getWidth());
        ViewGroup.LayoutParams p = vista.getLayoutParams();
        int nw = Math.round(s.getHeight() * k), nh = Math.round(s.getWidth() * k);
        if (p.width == nw && p.height == nh) return;
        p.width = nw;
        p.height = nh;
        vista.setLayoutParams(p);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
        superficie = s;
        preparar();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
        superficie = null;
        if (trabajo.isShutdown()) return true;
        // Se libera después de cerrar la cámara, que aún puede estar escribiendo en ella.
        trabajo.execute(() -> {
            camara.cerrar();
            s.release();
        });
        return false;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture s) {
    }
}
