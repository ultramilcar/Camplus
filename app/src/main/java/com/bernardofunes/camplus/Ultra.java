package com.bernardofunes.camplus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Prueba, una por una, las maneras conocidas de pedir la resolución completa del sensor en teléfonos Xiaomi.
 *
 * El método (caso de uso 0x80103, modo de sesión 36868, lector con uso 0x100003 y «xiaomi.remosaic.enabled») se
 * conoce por los apuntes públicos de los proyectos Rawr (CoconutOvO), ProCam (Minher0) y opencamera-vayu-48MP
 * (DestinyofYeet). Aquí está escrito de nuevo, sin copiar su código.
 */
final class Ultra {
    private static final long CASO_COMPLETO = 0x80103L, USO_LECTOR = 0x100003L;
    private static final String REMOSAICO = "xiaomi.remosaic.enabled", MODO = "org.codeaurora.qcamera3.sensor_meta_data.current_mode",
            ZOOM_SENSOR = "org.codeaurora.qcamera3.sessionParameters.EnableInsensorZoom";
    private static final String[] LISTAS = {
            "xiaomi.scaler.availableStreamConfigurations", "xiaomi.scaler.availableSuperResolutionStreamConfigurations",
            "xiaomi.scaler.availableLimitStreamConfigurations", "com.xiaomi.scaler.availableManualRawStreamConfigurations",
            "org.codeaurora.qcamera3.quadra_cfa.is_qcfa_sensor", "org.codeaurora.qcamera3.quadra_cfa.availableStreamConfigurations",
            "org.codeaurora.qcamera3.quadra_cfa.qcfa_dimension", "org.codeaurora.qcamera3.sensor_meta_data.sensor_mode_info",
            "com.xiaomi.qcfa.supported", "com.xiaomi.camera.supportedfeatures.supportedQcfa", "xiaomi.capabilities.quad_cfa",
            "com.xiaomi.camera.supportedfeatures.ultraPixel", "xiaomi.camera.bokehinfo.masterSize"};

    private static final class Intento {
        String id = "0";
        int w, h, formato, op;
        /** -1: no se envía. */
        int remosaico = 1, modo = -1;
        long caso = CASO_COMPLETO;
        /** Salida acompañante: 0 ninguna; 1 pequeña; 2 a 12.5 MP. */
        int acompana = 1;

        Intento(int w, int h, int formato, int op) {
            this.w = w;
            this.h = h;
            this.formato = formato;
            this.op = op;
        }

        Intento r(int v) {
            remosaico = v;
            return this;
        }

        Intento m(int v) {
            modo = v;
            return this;
        }

        Intento a(int v) {
            acompana = v;
            return this;
        }

        Intento c(String v) {
            id = v;
            return this;
        }

        Intento sinCaso() {
            caso = 0;
            return this;
        }

        String nombre() {
            return (w > 10000 ? "200MP" : "50MP") + "_cam" + id + "_" + formato(formato) + "_op" + op + "_rem" + remosaico + "_modo" + modo
                    + "_caso" + Long.toHexString(caso) + "_ac" + acompana;
        }
    }

    private static String formato(int f) {
        return f == ImageFormat.RAW10 ? "RAW10" : f == ImageFormat.RAW_SENSOR ? "RAW16" : "YUV";
    }

    private final Context ctx;
    private final CameraManager cm;
    private final Handler h;
    private final Consumer<String> dice;
    private final BooleanSupplier parar;
    private final File diario;
    private ZipOutputStream zip;
    private CameraDevice disp;
    private final List<ImageReader> lectores = new ArrayList<>();
    private Surface vista;
    private int perdidas;

    Ultra(Context c, Consumer<String> dice, BooleanSupplier parar) {
        ctx = c.getApplicationContext();
        cm = ctx.getSystemService(CameraManager.class);
        this.dice = dice;
        this.parar = parar;
        diario = new File(ctx.getFilesDir(), "ultra.txt");
        HandlerThread t = new HandlerThread("ultra");
        t.start();
        h = new Handler(t.getLooper());
    }

    /** Devuelve el nombre del archivo guardado en Descargas y el resultado en una línea. */
    String[] correr(SurfaceTexture st, String fecha) throws Exception {
        String anterior = diario.exists() ? texto(diario) : "";
        File z = new File(ctx.getCacheDir(), "ultra.zip");
        boolean logro200 = false, logro50 = false;
        try (ZipOutputStream zo = new ZipOutputStream(new FileOutputStream(z))) {
            zip = zo;
            zo.setLevel(4);
            try (FileOutputStream o = new FileOutputStream(diario)) {
                o.write(("PRUEBA DE 200 MP · Camplus " + Actualizador.instalada(ctx).versionName + " · " + Build.MODEL + " " + Build.DEVICE + " · "
                        + Build.DISPLAY + "\nAnotada en marcha\n").getBytes(StandardCharsets.UTF_8));
            }
            if (anterior.contains("Anotada en marcha") && !anterior.contains("TERMINADA")) nota("La prueba anterior se cortó. Decía:\n" + anterior + "\n---- fin de la anterior ----");
            listas();
            List<Intento> l = intentos();
            for (int i = 0; i < l.size() && !parar.getAsBoolean() && perdidas < 4; i++) {
                Intento t = l.get(i);
                boolean grande = t.w > 10000;
                if (grande ? logro200 : logro50) continue;
                dice.accept("Buscando los 200 MP: intento " + (i + 1) + " de " + l.size() + "\nDeje el teléfono fijo" + (logro50 ? " · 50 MP logrados" : ""));
                boolean bien = intentar(t, st);
                if (bien && grande) logro200 = true;
                if (bien && !grande) logro50 = true;
            }
            String[][] zooms = {{"0", "1", ""}, {"0", "2", ""}, {"0", "4", ""}, {"0", "2", "s"}, {"0", "4", "s"}, {"3", "2", ""}, {"3", "4", ""}};
            for (int i = 0; i < zooms.length && !parar.getAsBoolean() && perdidas < 6; i++) {
                dice.accept("Zoom dentro del sensor: " + (i + 1) + " de " + zooms.length + "\nDeje el teléfono fijo");
                zoom(zooms[i][0], Integer.parseInt(zooms[i][1]), !zooms[i][2].isEmpty(), st);
            }
            nota("\nTERMINADA · 200 MP: " + (logro200 ? "SÍ" : "no") + " · 50 MP: " + (logro50 ? "SÍ" : "no") + (parar.getAsBoolean() ? " · detenida antes de acabar" : ""));
            mete("informe.txt", texto(diario).getBytes(StandardCharsets.UTF_8));
        } finally {
            zip = null;
            soltar();
        }
        String n = "Camplus_prueba200_" + fecha + ".zip";
        Archivos.guardar(ctx, n, "application/zip", o -> {
            try (InputStream i = new FileInputStream(z)) {
                byte[] b = new byte[65536];
                for (int k; (k = i.read(b)) > 0; ) o.write(b, 0, k);
            }
        });
        z.delete();
        return new String[]{n, "200 MP: " + (logro200 ? "sí" : "no") + " · 50 MP: " + (logro50 ? "sí" : "no")};
    }

    /** De lo más probable a lo menos; al lograr un tamaño se saltan los demás intentos de ese tamaño. */
    private static List<Intento> intentos() {
        int W = 16320, H = 12240, w = 8160, a = 6120, r10 = ImageFormat.RAW10, r16 = ImageFormat.RAW_SENSOR, y = ImageFormat.YUV_420_888;
        List<Intento> l = new ArrayList<>();
        l.add(new Intento(W, H, r10, 36868));
        l.add(new Intento(W, H, r10, 36868).a(0));
        l.add(new Intento(w, a, r16, 0));
        l.add(new Intento(w, a, r10, 36868));
        l.add(new Intento(W, H, r10, 0));
        l.add(new Intento(W, H, r10, 36868).r(0));
        l.add(new Intento(W, H, y, 36868).a(2));
        l.add(new Intento(W, H, y, 36865).a(2));
        l.add(new Intento(w, a, y, 36868).a(2));
        l.add(new Intento(w, a, y, 36865).a(2));
        l.add(new Intento(W, H, y, 36865).a(2).sinCaso());
        l.add(new Intento(W, H, r10, 33011));
        l.add(new Intento(W, H, r16, 36868));
        l.add(new Intento(W, H, r10, 36868).c("3"));
        l.add(new Intento(w, a, r16, 36868).c("3"));
        for (int m : new int[]{0, 1, 3, 4, 5}) l.add(new Intento(w, a, r16, 0).r(-1).m(m));
        for (int m : new int[]{0, 1, 3, 4, 5}) l.add(new Intento(W, H, r10, 0).r(-1).m(m));
        return l;
    }

    // ---------- Un intento ----------

    private boolean intentar(Intento t, SurfaceTexture st) {
        nota("\n## " + t.nombre());
        long inicio = System.nanoTime();
        try {
            abrir(t.id);
            st.setDefaultBufferSize(1440, 1080);
            vista = new Surface(st);
            List<OutputConfiguration> salidas = new ArrayList<>();
            OutputConfiguration previa = new OutputConfiguration(vista);
            if (Build.VERSION.SDK_INT >= 33 && t.op != 0) previa.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW);
            salidas.add(previa);
            ImageReader junto = null;
            if (t.acompana > 0) {
                junto = t.acompana == 1 ? ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3) : ImageReader.newInstance(4080, 3060, ImageFormat.YUV_420_888, 2);
                junto.setOnImageAvailableListener(l -> {
                    try (Image i = l.acquireLatestImage()) {
                        // Solo se vacía: el teléfono exige esta salida, pero no se usa.
                    } catch (RuntimeException ignorado) {
                        // Lector ya cerrado.
                    }
                }, h);
                lectores.add(junto);
                salidas.add(new OutputConfiguration(junto.getSurface()));
            }
            ImageReader grande = ImageReader.newInstance(t.w, t.h, t.formato, 1, USO_LECTOR);
            lectores.add(grande);
            OutputConfiguration og = new OutputConfiguration(grande.getSurface());
            if (Build.VERSION.SDK_INT >= 33 && t.caso != 0) og.setStreamUseCase(t.caso);
            salidas.add(og);

            CameraCaptureSession s = sesion(salidas, t.op, null);
            nota("  sesión preparada");
            AtomicInteger cuadros = new AtomicInteger();
            CaptureRequest.Builder v = disp.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            v.addTarget(vista);
            comun(v);
            s.setRepeatingRequest(v.build(), cuenta(cuadros), h);
            esperarCuadros(cuadros, 25, 5000);
            nota("  vista previa: " + cuadros.get() + " cuadros");

            CaptureRequest.Builder b = disp.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(grande.getSurface());
            if (t.acompana == 1) b.addTarget(junto.getSurface());
            comun(b);
            if (t.remosaico >= 0) nota("  " + REMOSAICO + ": " + pon(b, REMOSAICO, t.remosaico));
            if (t.modo >= 0) nota("  current_mode: " + pon(b, MODO, t.modo));
            CompletableFuture<Image> fi = new CompletableFuture<>();
            CompletableFuture<TotalCaptureResult> fr = new CompletableFuture<>();
            grande.setOnImageAvailableListener(l -> {
                try {
                    Image i = l.acquireNextImage();
                    if (i != null && !fi.complete(i)) i.close();
                } catch (RuntimeException e) {
                    fi.completeExceptionally(e);
                }
            }, h);
            Surface buscada = grande.getSurface();
            s.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession c, CaptureRequest q, TotalCaptureResult r) {
                    fr.complete(r);
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession c, CaptureRequest q, CaptureFailure x) {
                    IOException e = new IOException("la toma falló, motivo " + x.getReason() + ", imagen capturada: " + x.wasImageCaptured());
                    fr.completeExceptionally(e);
                    fi.completeExceptionally(e);
                }

                @Override
                public void onCaptureBufferLost(CameraCaptureSession c, CaptureRequest q, Surface x, long n) {
                    if (x.equals(buscada)) fi.completeExceptionally(new IOException("el teléfono descartó la imagen"));
                }
            }, h);
            boolean lleno;
            Image im;
            try {
                im = Camara.espera(fi, 12, "la imagen no llegó en 12 s");
            } catch (Exception e) {
                fi.whenComplete((i, x) -> {
                    if (i != null) i.close();
                });
                nota("  resultado de la toma: " + (fr.isDone() && !fr.isCompletedExceptionally() ? resumen(fr.join()) : "ninguno"));
                throw e;
            }
            try {
                s.stopRepeating();
            } catch (Exception ignorado) {
                // La sesión pudo cerrarse sola; la imagen ya está aquí.
            }
            try (Image i = im) {
                lleno = revisar(i, t);
            }
            try {
                TotalCaptureResult r = Camara.espera(fr, 5, "sin datos de la toma");
                nota("  " + resumen(r));
                if (lleno) mete(t.nombre() + "_datos.txt", Informe.resultado(r).getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                nota("  " + e.getMessage());
            }
            nota("  => " + (lleno ? "IMAGEN COMPLETA" : "imagen incompleta") + " en " + (System.nanoTime() - inicio) / 1_000_000 + " ms");
            return lleno;
        } catch (Exception | OutOfMemoryError e) {
            nota("  => FALLÓ: " + e);
            return false;
        } finally {
            soltar();
        }
    }

    private void comun(CaptureRequest.Builder b) {
        b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        // Igual en la vista previa y en la foto: si cambia, Android rehace la sesión y la toma se pierde.
        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(14, 30));
        b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false);
    }

    /** Mira si la imagen llegó llena hasta el final y guarda el centro tal cual sale del sensor. */
    private boolean revisar(Image i, Intento t) throws IOException {
        Image.Plane p = i.getPlanes()[0];
        ByteBuffer d = p.getBuffer();
        int w = i.getWidth(), a = i.getHeight(), paso = p.getRowStride();
        nota("  llegó " + w + " x " + a + " " + formato(t.formato) + " · fila " + paso + " bytes · " + d.limit() / 1_000_000 + " MB");
        byte[] f = new byte[paso], g = new byte[paso];
        int[] vivos = new int[4], total = new int[4];
        for (int k = 0; k < 4; k++)
            for (int y = a * k / 4 + 3; y < a * (k + 1) / 4 - 8; y += a / 160) {
                fila(d, paso, y, f);
                for (int x = 5; x < w - 8; x += w / 90) {
                    total[k]++;
                    if (pixel(f, x, t.formato) > 0) vivos[k]++;
                }
            }
        StringBuilder s = new StringBuilder("  llenado por cuartos:");
        boolean lleno = true;
        for (int k = 0; k < 4; k++) {
            double parte = vivos[k] / (double) total[k];
            s.append(String.format(Locale.US, " %.0f%%", parte * 100));
            lleno &= parte > 0.85;
        }
        nota(s.toString());
        int n = 1200, x0 = (w - n) / 2 & ~7, y0 = (a - n) / 2 & ~7;
        byte[] c = new byte[n * n * 2];
        for (int y = 0, k = 0; y < n; y++) {
            fila(d, paso, y0 + y, f);
            for (int x = 0; x < n; x++) {
                int v = pixel(f, x0 + x, t.formato);
                c[k++] = (byte) v;
                c[k++] = (byte) (v >> 8);
            }
        }
        mete(t.nombre() + "_centro_" + n + "x" + n + "_16bits.raw", c);
        int q = w / 1020, mw = w / q, mh = a / q;
        int[] px = new int[mw * mh];
        int tope = t.formato == ImageFormat.YUV_420_888 ? 255 : 500;
        int negro = tope == 255 ? 0 : 64;
        for (int y = 0; y < mh; y++) {
            fila(d, paso, y * q, f);
            fila(d, paso, y * q + q / 2, g);
            for (int x = 0; x < mw; x++) {
                int u = x * q, m = u + q / 2;
                int v = (pixel(f, u, t.formato) + pixel(f, m, t.formato) + pixel(g, u, t.formato) + pixel(g, m, t.formato)) / 4;
                v = (int) (255 * Math.sqrt(Math.max(0, Math.min(1, (v - negro) / (double) tope))));
                px[y * mw + x] = 0xFF000000 | v << 16 | v << 8 | v;
            }
        }
        Bitmap b = Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, 88, o);
        b.recycle();
        mete(t.nombre() + "_vista.jpg", o.toByteArray());
        return lleno;
    }

    /** Copia una fila; lo que falte al final del búfer queda en cero. */
    private static void fila(ByteBuffer d, int paso, int y, byte[] f) {
        int desde = y * paso, n = Math.max(0, Math.min(paso, d.limit() - desde));
        if (n > 0) {
            ByteBuffer c = d.duplicate();
            c.position(desde);
            c.get(f, 0, n);
        }
        java.util.Arrays.fill(f, n, paso, (byte) 0);
    }

    private static int pixel(byte[] f, int x, int formato) {
        if (formato == ImageFormat.RAW10) {
            int p = x / 4 * 5, k = x % 4;
            return p + 4 >= f.length ? 0 : (f[p + k] & 255) << 2 | (f[p + 4] >> 2 * k & 3);
        }
        if (formato == ImageFormat.RAW_SENSOR) return 2 * x + 1 >= f.length ? 0 : f[2 * x] & 255 | (f[2 * x + 1] & 255) << 8;
        return x >= f.length ? 0 : f[x] & 255;
    }

    // ---------- Zoom dentro del sensor ----------

    /** Con zoom, algunos sensores leen solo el centro a resolución completa: es detalle verdadero, no ampliado. */
    private void zoom(String id, int z, boolean ajuste, SurfaceTexture st) {
        String n = "zoom" + z + "x_cam" + id + (ajuste ? "_ajuste" : "");
        nota("\n## " + n);
        try {
            abrir(id);
            st.setDefaultBufferSize(1440, 1080);
            vista = new Surface(st);
            ImageReader l = ImageReader.newInstance(4080, 3060, ImageFormat.JPEG, 1);
            lectores.add(l);
            List<OutputConfiguration> salidas = new ArrayList<>();
            salidas.add(new OutputConfiguration(vista));
            salidas.add(new OutputConfiguration(l.getSurface()));
            CaptureRequest.Builder v = disp.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            v.addTarget(vista);
            comun(v);
            v.set(CaptureRequest.CONTROL_ZOOM_RATIO, (float) z);
            if (ajuste) nota("  ajuste de sesión: " + pon(v, ZOOM_SENSOR, 1));
            CameraCaptureSession s = sesion(salidas, 0, ajuste ? v.build() : null);
            AtomicInteger cuadros = new AtomicInteger();
            s.setRepeatingRequest(v.build(), cuenta(cuadros), h);
            esperarCuadros(cuadros, 60, 6000);
            CaptureRequest.Builder b = disp.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            b.addTarget(l.getSurface());
            comun(b);
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, (float) z);
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
            if (ajuste) pon(b, ZOOM_SENSOR, 1);
            CompletableFuture<Image> fi = new CompletableFuture<>();
            CompletableFuture<TotalCaptureResult> fr = new CompletableFuture<>();
            l.setOnImageAvailableListener(q -> {
                try {
                    Image i = q.acquireNextImage();
                    if (i != null && !fi.complete(i)) i.close();
                } catch (RuntimeException e) {
                    fi.completeExceptionally(e);
                }
            }, h);
            s.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession c, CaptureRequest q, TotalCaptureResult r) {
                    fr.complete(r);
                }

                @Override
                public void onCaptureFailed(CameraCaptureSession c, CaptureRequest q, CaptureFailure x) {
                    fi.completeExceptionally(new IOException("la toma falló, motivo " + x.getReason()));
                }
            }, h);
            byte[] j;
            try (Image i = Camara.espera(fi, 15, "la foto no llegó")) {
                ByteBuffer d = i.getPlanes()[0].getBuffer();
                j = new byte[d.remaining()];
                d.get(j);
            }
            BitmapRegionDecoder g = BitmapRegionDecoder.newInstance(j, 0, j.length);
            int lado = 400 * z, x = (g.getWidth() - lado) / 2, y = (g.getHeight() - lado) / 2;
            Bitmap m = g.decodeRegion(new Rect(x, y, x + lado, y + lado), new BitmapFactory.Options());
            g.recycle();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            m.compress(Bitmap.CompressFormat.JPEG, 97, o);
            m.recycle();
            mete(n + "_centro.jpg", o.toByteArray());
            TotalCaptureResult r = Camara.espera(fr, 5, "sin datos de la toma");
            nota("  " + resumen(r));
        } catch (Exception | OutOfMemoryError e) {
            nota("  => FALLÓ: " + e);
        } finally {
            soltar();
        }
    }

    // ---------- Piezas ----------

    @SuppressLint("MissingPermission")
    private void abrir(String id) throws Exception {
        for (int vez = 0; ; vez++) {
            CompletableFuture<CameraDevice> f = new CompletableFuture<>();
            try {
                cm.openCamera(id, new CameraDevice.StateCallback() {
                    @Override
                    public void onOpened(CameraDevice d) {
                        if (!f.complete(d)) d.close();
                    }

                    @Override
                    public void onDisconnected(CameraDevice d) {
                        f.completeExceptionally(new IOException("cámara desconectada"));
                        d.close();
                    }

                    @Override
                    public void onError(CameraDevice d, int e) {
                        nota("  aviso de la cámara: error " + e);
                        f.completeExceptionally(new IOException("error " + e + " al abrir"));
                        d.close();
                    }
                }, h);
                disp = Camara.espera(f, 8, "la cámara no abrió");
                perdidas = 0;
                return;
            } catch (Exception e) {
                nota("  no abrió: " + e);
                if (vez == 1) {
                    perdidas++;
                    throw e;
                }
                Thread.sleep(5000);
            }
        }
    }

    private CameraCaptureSession sesion(List<OutputConfiguration> salidas, int op, CaptureRequest ajustes) throws Exception {
        CompletableFuture<CameraCaptureSession> f = new CompletableFuture<>();
        SessionConfiguration c = new SessionConfiguration(op, salidas, h::post, new CameraCaptureSession.StateCallback() {
            @Override
            public void onConfigured(CameraCaptureSession s) {
                f.complete(s);
            }

            @Override
            public void onConfigureFailed(CameraCaptureSession s) {
                f.completeExceptionally(new IOException("el teléfono rechazó la sesión"));
            }
        });
        if (ajustes != null) c.setSessionParameters(ajustes);
        disp.createCaptureSession(c);
        return Camara.espera(f, 10, "la sesión no respondió");
    }

    private static CameraCaptureSession.CaptureCallback cuenta(AtomicInteger n) {
        return new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) {
                n.incrementAndGet();
            }
        };
    }

    private static void esperarCuadros(AtomicInteger n, int cuantos, long ms) throws InterruptedException {
        long fin = System.currentTimeMillis() + ms;
        while (n.get() < cuantos && System.currentTimeMillis() < fin) Thread.sleep(30);
    }

    private void soltar() {
        if (disp != null) {
            disp.close();
            disp = null;
            try {
                Thread.sleep(600);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (ImageReader l : lectores) l.close();
        lectores.clear();
        if (vista != null) vista.release();
        vista = null;
    }

    /** Pone un ajuste del fabricante probando los tipos posibles, porque no están documentados. */
    private static String pon(CaptureRequest.Builder b, String nombre, int v) {
        String error = "";
        Object[][] formas = {{byte[].class, new byte[]{(byte) v}}, {int[].class, new int[]{v}}, {Byte.class, (byte) v}, {Integer.class, v}};
        for (Object[] f : formas) {
            try {
                @SuppressWarnings("unchecked")
                CaptureRequest.Key<Object> k = new CaptureRequest.Key<>(nombre, (Class<Object>) f[0]);
                b.set(k, f[1]);
                return "puesto en " + v + " (" + ((Class<?>) f[0]).getSimpleName() + ")";
            } catch (RuntimeException e) {
                error = String.valueOf(e.getMessage());
            }
        }
        return "no se dejó poner: " + error;
    }

    private void listas() {
        for (String id : new String[]{"0", "3"}) {
            nota("\nListas internas de la cámara " + id);
            CameraCharacteristics c;
            try {
                c = cm.getCameraCharacteristics(id);
            } catch (Exception e) {
                nota("  " + e);
                continue;
            }
            for (String n : LISTAS) {
                String r = null, error = "";
                for (Class<?> t : new Class<?>[]{int[].class, byte[].class, long[].class, float[].class}) {
                    try {
                        Object v = c.get(new CameraCharacteristics.Key<>(n, t));
                        r = v == null ? "sin valor" : lista(v);
                        break;
                    } catch (RuntimeException e) {
                        error = String.valueOf(e.getMessage());
                    }
                }
                nota("  " + n + " = " + (r == null ? "no existe (" + error + ")" : r));
            }
        }
    }

    private static String lista(Object v) {
        StringBuilder s = new StringBuilder("(").append(Array.getLength(v)).append(") ");
        for (int i = 0; i < Array.getLength(v) && i < 1400; i++) s.append(Array.get(v, i)).append(' ');
        return s.toString();
    }

    private static String resumen(CaptureResult r) {
        StringBuilder s = new StringBuilder("datos: ISO ").append(r.get(CaptureResult.SENSOR_SENSITIVITY)).append(" · ns ").append(r.get(CaptureResult.SENSOR_EXPOSURE_TIME));
        for (CaptureResult.Key<?> k : r.getKeys()) {
            String n = k.getName();
            if (!n.matches(".*(current_mode|mode_index|rawBinning|pixelMode|[iI]nSensorZoomState|SensorSwitched|emosaic|qcfa|operationmode|sensorModeCache|cropRegion|noMargin|zoomRatio|RawSize).*")) continue;
            Object v;
            try {
                v = r.get(k);
            } catch (RuntimeException e) {
                v = e;
            }
            String t = v != null && v.getClass().isArray() ? lista(v) : String.valueOf(v);
            s.append(" · ").append(n.substring(n.lastIndexOf('.') + 1)).append('=').append(t.length() > 60 ? t.substring(0, 60) : t);
        }
        return s.toString();
    }

    private void mete(String nombre, byte[] b) throws IOException {
        zip.putNextEntry(new ZipEntry(nombre));
        zip.write(b);
        zip.closeEntry();
    }

    /** Se escribe al momento: si algo se traba, lo anotado no se pierde. */
    private synchronized void nota(String s) {
        try (FileOutputStream o = new FileOutputStream(diario, true)) {
            o.write((s + "\n").getBytes(StandardCharsets.UTF_8));
            o.getFD().sync();
        } catch (IOException e) {
            android.util.Log.w("Camplus", e);
        }
    }

    private static String texto(File f) throws IOException {
        return new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
