package com.bernardofunes.camplus;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** Maneja la cámara paso a paso. Todo se llama desde un único hilo de trabajo, nunca desde la pantalla. */
final class Camara {
    static final int PPI = 300;

    /** Lo elegido por el usuario; la pantalla lo cambia y el hilo de trabajo lo lee. */
    static final class Ajustes {
        volatile boolean manual;
        volatile int iso = 100;
        volatile long exposicion = 10_000_000L;
        /** En dioptrías; negativo es enfoque automático. */
        volatile float enfoque = -1;
        volatile int giro;
    }

    private final Context ctx;
    private final CameraManager cm;
    private final Handler h;
    final Ajustes ajustes = new Ajustes();
    final Informe informe = new Informe();

    private CameraDevice disp;
    private Lente lente;
    private Lente.Modo modo;
    private CameraCaptureSession ses;
    private ImageReader lector;
    private Surface vista;
    private boolean conVista;
    private ImageReader junto;
    /** De la última foto: dónde quedó y, si la reveló Camplus, con qué datos. */
    Uri foto;
    Revelado revelado;
    private volatile CaptureResult ultimo;
    private volatile int cuadros;
    private volatile boolean perdida;

    private final Consumer<String> avisa;

    Camara(Context c, Consumer<String> avisa) {
        this.avisa = avisa;
        ctx = c.getApplicationContext();
        cm = ctx.getSystemService(CameraManager.class);
        HandlerThread t = new HandlerThread("camara");
        t.start();
        h = new Handler(t.getLooper());
    }

    static Size tamanoVista(Lente l) {
        StreamConfigurationMap m = l.c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size r = null;
        if (m != null && m.getOutputSizes(SurfaceTexture.class) != null)
            for (Size s : m.getOutputSizes(SurfaceTexture.class))
                if (s.getWidth() <= 1600 && Math.abs(s.getWidth() * 3 - s.getHeight() * 4) < 40 && (r == null || s.getWidth() > r.getWidth())) r = s;
        return r == null ? new Size(640, 480) : r;
    }

    void preparar(Lente l, Lente.Modo m, SurfaceTexture st) throws Exception {
        if (perdida) cerrar();
        if (disp != null && l == lente && m.equals(modo) && ses != null) return;
        try {
            if (disp == null || l != lente) {
                cerrar();
                ultimo = null;
                abrir(l);
            }
            cerrarSesion();
            Size v = tamanoVista(l);
            st.setDefaultBufferSize(v.getWidth(), v.getHeight());
            vista = new Surface(st);
            lector = m.completa ? ImageReader.newInstance(m.t.getWidth(), m.t.getHeight(), ImageFormat.RAW10, 1, 0x100003L)
                    : ImageReader.newInstance(m.t.getWidth(), m.t.getHeight(), m.formato, 1);
            modo = m;
            try {
                ses = sesion(m, true);
                conVista = true;
            } catch (Exception e) {
                if (m.completa) throw e;
                // Algunos teléfonos no dan la foto completa junto con la vista previa: se intenta sola.
                informe.anota("Aviso: " + l.nombre + " " + m.nombre() + " no se pudo preparar con vista previa: " + e);
                cerrar();
                abrir(l);
                vista = new Surface(st);
                lector = ImageReader.newInstance(m.t.getWidth(), m.t.getHeight(), m.formato, 1);
                ses = sesion(m, false);
                conVista = false;
            }
            modo = m;
            repetir();
        } catch (Exception e) {
            cerrar();
            throw e;
        }
    }

    @SuppressLint("MissingPermission")
    private void abrir(Lente l) throws Exception {
        CompletableFuture<CameraDevice> f = new CompletableFuture<>();
        perdida = false;
        cm.openCamera(l.id, new CameraDevice.StateCallback() {
            @Override
            public void onOpened(CameraDevice d) {
                if (!f.complete(d)) d.close();
            }

            @Override
            public void onDisconnected(CameraDevice d) {
                perdida = true;
                d.close();
                f.completeExceptionally(new IOException("Otra app está usando la cámara"));
            }

            @Override
            public void onError(CameraDevice d, int e) {
                perdida = true;
                d.close();
                f.completeExceptionally(new IOException("La cámara respondió con el error " + e));
            }
        }, h);
        disp = espera(f, 8, "La cámara no abrió");
        lente = l;
    }

    private CameraCaptureSession sesion(Lente.Modo m, boolean previa) throws Exception {
        List<OutputConfiguration> salidas = new ArrayList<>();
        if (m.completa) {
            // Así lo pide la cámara de Xiaomi: vista previa primero, una salida pequeña y la imagen completa con su caso de uso.
            OutputConfiguration v = new OutputConfiguration(vista), g = new OutputConfiguration(lector.getSurface());
            junto = ImageReader.newInstance(640, 480, ImageFormat.YUV_420_888, 3);
            junto.setOnImageAvailableListener(l -> {
                try {
                    Image i = l.acquireLatestImage();
                    if (i != null) i.close();
                } catch (RuntimeException ignorado) {
                    // Lector ya cerrado.
                }
            }, h);
            if (Build.VERSION.SDK_INT >= 33) {
                v.setStreamUseCase(CameraMetadata.SCALER_AVAILABLE_STREAM_USE_CASES_PREVIEW);
                g.setStreamUseCase(0x80103L);
            }
            salidas.add(v);
            salidas.add(new OutputConfiguration(junto.getSurface()));
            salidas.add(g);
            return sesion(36868, salidas);
        }
        if (previa) salidas.add(new OutputConfiguration(vista));
        OutputConfiguration foto = new OutputConfiguration(lector.getSurface());
        if (m.maxima) foto.addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
        salidas.add(foto);
        return sesion(SessionConfiguration.SESSION_REGULAR, salidas);
    }

    private CameraCaptureSession sesion(int modoSesion, List<OutputConfiguration> salidas) throws Exception {
        CompletableFuture<CameraCaptureSession> f = new CompletableFuture<>();
        disp.createCaptureSession(new SessionConfiguration(modoSesion, salidas, h::post,
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession s) {
                        f.complete(s);
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession s) {
                        f.completeExceptionally(new IOException("El teléfono rechazó este modo"));
                    }
                }));
        return espera(f, 10, "El teléfono no preparó este modo");
    }

    /** Vuelve a enviar la vista previa, por ejemplo al mover un control manual. */
    void repetir() throws Exception {
        if (ses == null || !conVista || perdida) return;
        CaptureRequest.Builder b = disp.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
        b.addTarget(vista);
        controles(b, true);
        cuadros = 0;
        ses.setRepeatingRequest(b.build(), new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) {
                ultimo = r;
                cuadros++;
            }
        }, h);
    }

    private void controles(CaptureRequest.Builder b, boolean previa) {
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
        if (tiene(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
        // Igual en la vista previa y en la foto: si cambia, Android rehace la sesión y la toma se pierde.
        if (modo != null && modo.completa) {
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, new Range<>(14, 30));
            b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false);
        }
        if (!ajustes.manual) return;
        if (lente.puede(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, ajustes.iso);
            // La vista previa se limita a 1/8 s para que no se congele; la foto usa el tiempo completo.
            long x = previa ? Math.min(ajustes.exposicion, 125_000_000L) : ajustes.exposicion;
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, x);
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(x, 33_333_333L));
        }
        if (ajustes.enfoque >= 0) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, ajustes.enfoque);
        }
    }

    private boolean tiene(CameraCharacteristics.Key<int[]> k, int v) {
        int[] a = lente.c.get(k);
        if (a != null) for (int x : a) if (x == v) return true;
        return false;
    }

    /** Espera a que la luz y el enfoque se asienten. */
    private void asentar() throws InterruptedException {
        long fin = System.nanoTime() + 3_500_000_000L;
        while (conVista && System.nanoTime() < fin && !perdida) {
            CaptureResult r = ultimo;
            if (cuadros >= 20 && r != null) {
                Integer ae = r.get(CaptureResult.CONTROL_AE_STATE), af = r.get(CaptureResult.CONTROL_AF_STATE), am = r.get(CaptureResult.CONTROL_AF_MODE);
                boolean luz = ajustes.manual || ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED
                        || ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED || ae == CaptureResult.CONTROL_AE_STATE_LOCKED;
                boolean foco = af == null || am == null || am == CaptureResult.CONTROL_AF_MODE_OFF
                        || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED || af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED;
                if (luz && foco) return;
            }
            Thread.sleep(40);
        }
    }

    /** Toma la foto con el modo preparado, la guarda en Descargas y devuelve un resumen. */
    String tomar(String prefijo) throws Exception {
        if (ses == null || perdida) throw new IOException("La cámara no está lista");
        asentar();
        long inicio = System.nanoTime();
        CaptureRequest.Builder b = disp.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
        b.addTarget(lector.getSurface());
        controles(b, false);
        b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false);
        if (!modo.completa && tiene(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON))
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON);
        if (modo.completa) {
            b.addTarget(junto.getSurface());
            b.set(new CaptureRequest.Key<>("xiaomi.remosaic.enabled", byte[].class), new byte[]{1});
        }
        if (modo.maxima) b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
        CaptureResult previo = ultimo;
        if (!conVista && !ajustes.manual && previo != null) fijar(b, previo);
        Integer so = lente.c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int sensor = so == null ? 90 : so;
        if (!modo.raw() && !modo.completa) {
            b.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
            b.set(CaptureRequest.JPEG_ORIENTATION, angulo(sensor));
        }
        CompletableFuture<Image> fi = new CompletableFuture<>();
        CompletableFuture<TotalCaptureResult> fr = new CompletableFuture<>();
        lector.setOnImageAvailableListener(l -> {
            try {
                Image i = l.acquireNextImage();
                if (i != null && !fi.complete(i)) i.close();
            } catch (RuntimeException e) {
                fi.completeExceptionally(e);
            }
        }, h);
        ses.capture(b.build(), new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult r) {
                fr.complete(r);
            }

            @Override
            public void onCaptureFailed(CameraCaptureSession s, CaptureRequest q, CaptureFailure x) {
                IOException e = new IOException("El teléfono no completó la foto (motivo " + x.getReason() + ")");
                fr.completeExceptionally(e);
                fi.completeExceptionally(e);
            }
        }, h);
        TotalCaptureResult r = null;
        Image im;
        try {
            im = espera(fi, 45, "La foto no llegó");
        } catch (Exception e) {
            fi.whenComplete((i, x) -> {
                if (i != null) i.close();
            });
            throw e;
        }
        String detalle;
        try (Image i = im) {
            try {
                r = espera(fr, 25, "Faltaron los datos de la foto");
            } catch (IOException e) {
                // El JPEG ya está completo; solo el RAW necesita esos datos para poder guardarse.
                if (modo.raw()) throw e;
                informe.anota("Aviso: " + e.getMessage());
            }
            detalle = modo.completa ? revelar(i, r, previo, angulo(sensor), prefijo + "_" + modo.nombre()) : guardar(i, r, prefijo + "_" + modo.nombre());
        }
        Integer iso = r == null ? null : r.get(CaptureResult.SENSOR_SENSITIVITY);
        Long ex = r == null ? null : r.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        String resumen = detalle + (iso == null ? "" : " · ISO " + iso) + (ex == null ? "" : " · " + velocidad(ex));
        informe.anota("\n[" + prefijo + "] " + lente.nombre + " (cámara " + lente.id + ") · pedido " + modo.t + (modo.raw() ? " RAW" : " JPEG")
                + (modo.maxima ? " en resolución máxima del sensor" : " en modo normal") + (conVista ? "" : " sin vista previa") + (modo.completa ? " por el modo interno" : "")
                + "\n  Recibido: " + resumen + " · " + (System.nanoTime() - inicio) / 1_000_000 + " ms"
                + (ajustes.manual ? "\n  Manual pedido: ISO " + ajustes.iso + " · " + velocidad(ajustes.exposicion) + " · enfoque " + ajustes.enfoque : "")
                + "\n" + (r == null ? "" : Informe.resultado(r)));
        // El modo interno entrega una foto por sesión con seguridad; la siguiente empieza de nuevo.
        if (modo.completa) cerrar();
        return resumen;
    }

    private int angulo(int sensor) {
        return (sensor + (lente.trasera() ? ajustes.giro : 360 - ajustes.giro)) % 360;
    }

    private String revelar(Image i, TotalCaptureResult r, CaptureResult previa, int angulo, String nombre) throws IOException {
        try {
            ses.stopRepeating();
        } catch (Exception ignorado) {
            // La imagen ya está aquí; la sesión se cierra al terminar.
        }
        avisa.accept("Ya puede mover el teléfono.\nRevelando " + Lente.mp(modo.t) + "…");
        Revelado v = new Revelado();
        float exposicion = 0;
        if (ajustes.manual) {
            Integer iso = r == null ? null : r.get(CaptureResult.SENSOR_SENSITIVITY);
            // El sensor no llega a todos los ISO en este modo: lo que falte se completa al revelar.
            exposicion = iso == null || iso <= 0 ? 1 : Math.max(1, ajustes.iso / (float) iso);
        }
        float x = exposicion;
        int o = angulo == 90 ? 6 : angulo == 180 ? 3 : angulo == 270 ? 8 : 1;
        long[] n = new long[1];
        foto = Archivos.guardar(ctx, nombre + ".jpg", "image/jpeg", a -> {
            v.haz(i, r, previa, o, x, a);
            n[0] = a.getChannel().size();
        });
        revelado = v;
        informe.anota("  " + v.resumen());
        return i.getWidth() + " × " + i.getHeight() + " · " + Lente.mp(modo.t) + " · " + String.format(Locale.US, "%.1f MB", n[0] / 1e6) + " · " + PPI + " PPI";
    }

    /** Sin vista previa no hay medición de luz: se repite la última conocida. */
    private void fijar(CaptureRequest.Builder b, CaptureResult p) {
        Integer iso = p.get(CaptureResult.SENSOR_SENSITIVITY);
        Long x = p.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Float d = p.get(CaptureResult.LENS_FOCUS_DISTANCE);
        if (iso != null && x != null && lente.puede(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso);
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, x);
        }
        if (d != null && tiene(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, CameraMetadata.CONTROL_AF_MODE_OFF)) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF);
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, d);
        }
    }

    private String guardar(Image i, TotalCaptureResult r, String nombre) throws IOException {
        if (modo.raw()) {
            long[] n = new long[1];
            try (DngCreator d = new DngCreator(lente.c, r)) {
                Archivos.guardar(ctx, nombre + ".dng", "image/x-adobe-dng", o -> {
                    d.writeImage(o, i);
                    n[0] = o.getChannel().size();
                });
            }
            return i.getWidth() + " × " + i.getHeight() + " · RAW · " + n[0] / 1_000_000 + " MB";
        }
        ByteBuffer d = i.getPlanes()[0].getBuffer();
        int total = d.remaining();
        byte[] c = new byte[Math.min(total, 512 * 1024)];
        d.get(c);
        Jpeg j = Jpeg.preparar(c, PPI);
        Uri u = Archivos.guardar(ctx, nombre + ".jpg", "image/jpeg", o -> {
            o.write(j.cabecera);
            while (d.hasRemaining()) o.getChannel().write(d);
        });
        foto = u;
        return j.ancho + " × " + j.alto + " · " + Lente.mp(new Size(Math.max(1, j.ancho), Math.max(1, j.alto))) + " · "
                + String.format(Locale.US, "%.1f MB", total / 1e6) + " · " + PPI + " PPI (traía " + j.ppiOriginal + ")";
    }

    static String velocidad(long ns) {
        return ns >= 300_000_000L ? String.format(Locale.US, "%.1f s", ns / 1e9) : "1/" + Math.max(1, Math.round(1e9 / ns)) + " s";
    }

    static <T extends Comparable<? super T>> T limitar(Range<T> r, T v) {
        return r == null ? v : r.clamp(v);
    }

    private void cerrarSesion() {
        if (ses != null) {
            try {
                ses.close();
            } catch (RuntimeException ignorado) {
                // Ya estaba cerrada.
            }
        }
        ses = null;
        modo = null;
        if (lector != null) lector.close();
        lector = null;
        if (junto != null) junto.close();
        junto = null;
        if (vista != null) vista.release();
        vista = null;
        cuadros = 0;
    }

    void cerrar() {
        cerrarSesion();
        if (disp != null) disp.close();
        disp = null;
        lente = null;
    }

    static <T> T espera(CompletableFuture<T> f, int seg, String error) throws Exception {
        try {
            return f.get(seg, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(false);
            throw new IOException(error);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
        }
    }
}
