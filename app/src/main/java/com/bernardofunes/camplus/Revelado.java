package com.bernardofunes.camplus;

import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.params.ColorSpaceTransform;
import android.hardware.camera2.params.LensShadingMap;
import android.hardware.camera2.params.RggbChannelVector;
import android.media.Image;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Pair;
import android.util.Rational;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Pasa la imagen cruda de 50 o 200 MP al revelado nativo, con los datos que dio la cámara. */
final class Revelado {
    static {
        System.loadLibrary("camplus");
    }

    private static native String revelar(ByteBuffer imagen, int ancho, int alto, int paso, int celda, float[] neutro, float[] ruido, float[] color,
                                         float exposicion, int mapaAncho, int mapaAlto, float[] mapa, byte[] cabecera, int fd, float[] info, Object[] mini);

    /** La conversión de color que usa el propio teléfono, por si la toma no trae la suya. */
    private static final float[] COLOR = {211 / 128f, -104 / 128f, 21 / 128f, -20 / 128f, 149 / 128f, -1 / 128f, 0, -69 / 128f, 197 / 128f};

    final float[] info = new float[9], neutro = {.46f, 1, .6f}, color = COLOR.clone();
    final Object[] mini = new Object[1];
    float[] mapa;
    int mapaAncho, mapaAlto;

    void haz(Image i, CaptureResult toma, CaptureResult previa, int orientacion, float exposicion, FileOutputStream o) throws IOException {
        Rational[] n = toma == null ? null : toma.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT);
        if (n != null && n.length == 3 && n[0].floatValue() > .05f && n[2].floatValue() > .05f && n[1].floatValue() > .05f) {
            neutro[0] = n[0].floatValue() / n[1].floatValue();
            neutro[2] = n[2].floatValue() / n[1].floatValue();
        } else if (previa != null) {
            RggbChannelVector g = previa.get(CaptureResult.COLOR_CORRECTION_GAINS);
            if (g != null && g.getRed() > .5f && g.getBlue() > .5f) {
                neutro[0] = g.getGreenEven() / g.getRed();
                neutro[2] = g.getGreenEven() / g.getBlue();
            }
        }
        for (CaptureResult r : new CaptureResult[]{toma, previa}) {
            ColorSpaceTransform t = r == null ? null : r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM);
            // La identidad significa que no la informó.
            if (t == null || Math.abs(t.getElement(1, 0).floatValue()) < .01f || t.getElement(0, 0).floatValue() < .8f) continue;
            for (int f = 0; f < 3; f++) for (int c = 0; c < 3; c++) color[f * 3 + c] = t.getElement(c, f).floatValue();
            break;
        }
        float[] ruido = {1e-4f, 1e-4f, 1e-4f, 1e-6f, 1e-6f, 1e-6f};
        Pair<Double, Double>[] p = toma == null ? null : toma.get(CaptureResult.SENSOR_NOISE_PROFILE);
        if (p != null && p.length == 4) {
            // El sensor ordena verde, rojo, azul, verde.
            int[] orden = {1, 0, 2};
            for (int c = 0; c < 3; c++) {
                ruido[c] = Math.max(1e-7f, p[orden[c]].first.floatValue());
                ruido[c + 3] = Math.max(1e-9f, p[orden[c]].second.floatValue());
            }
        }
        LensShadingMap m = toma == null ? null : toma.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
        if (m != null) {
            mapaAncho = m.getColumnCount();
            mapaAlto = m.getRowCount();
            mapa = new float[m.getGainFactorCount()];
            m.copyGainFactors(mapa, 0);
        }
        Image.Plane q = i.getPlanes()[0];
        byte[] cabecera = exif(i.getWidth(), i.getHeight(), orientacion, toma);
        try (ParcelFileDescriptor d = ParcelFileDescriptor.dup(o.getFD())) {
            String error = revelar(q.getBuffer(), i.getWidth(), i.getHeight(), q.getRowStride(), i.getWidth() > 10000 ? 4 : 1, neutro, ruido, color, exposicion,
                    mapaAncho, mapaAlto, mapa, cabecera, d.getFd(), info, mini);
            if (error != null) throw new IOException(error);
        }
    }

    String resumen() {
        return String.format(Locale.US, "revelado en %.1f s con %.0f hilos · exposición x%.2f · grano x%.1f (%.2f %.2f %.2f) · viñeteo: razón %.2f, ya corregido: %s · neutro %.3f %.3f · color %s",
                info[0] / 1000, info[8], info[1], info[2], info[3], info[4], info[5], info[6], info[7] > 0 ? "sí" : "no", neutro[0], neutro[2], java.util.Arrays.toString(color));
    }

    // ---------- EXIF ----------

    private static final class Dato {
        final int etiqueta, tipo, cuantos;
        final byte[] valor;

        Dato(int etiqueta, int tipo, int cuantos, byte[] valor) {
            this.etiqueta = etiqueta;
            this.tipo = tipo;
            this.cuantos = cuantos;
            this.valor = valor;
        }
    }

    private static Dato corto(int e, int v) {
        return new Dato(e, 3, 1, new byte[]{(byte) (v >> 8), (byte) v, 0, 0});
    }

    private static Dato largo(int e, int v) {
        return new Dato(e, 4, 1, ByteBuffer.allocate(4).putInt(v).array());
    }

    private static Dato razon(int e, long a, long b) {
        return new Dato(e, 5, 1, ByteBuffer.allocate(8).putInt((int) a).putInt((int) b).array());
    }

    private static Dato letras(int e, String s) {
        byte[] b = (s + "\0").getBytes(StandardCharsets.US_ASCII);
        return new Dato(e, 2, b.length, java.util.Arrays.copyOf(b, Math.max(4, b.length)));
    }

    static byte[] exif(int ancho, int alto, int orientacion, CaptureResult r) {
        String fecha = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date());
        List<Dato> dos = new ArrayList<>();
        if (r != null) {
            Long x = r.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Float f = r.get(CaptureResult.LENS_APERTURE), d = r.get(CaptureResult.LENS_FOCAL_LENGTH);
            Integer iso = r.get(CaptureResult.SENSOR_SENSITIVITY);
            if (x != null) dos.add(razon(0x829A, Math.round(x / 1000.0), 1_000_000));
            if (f != null) dos.add(razon(0x829D, Math.round(f * 100), 100));
            if (iso != null) dos.add(corto(0x8827, Math.min(65535, iso)));
            dos.add(new Dato(0x9000, 7, 4, "0230".getBytes(StandardCharsets.US_ASCII)));
            dos.add(letras(0x9003, fecha));
            if (d != null) dos.add(razon(0x920A, Math.round(d * 100), 100));
        }
        dos.add(corto(0xA001, 1));
        dos.add(largo(0xA002, ancho));
        dos.add(largo(0xA003, alto));
        List<Dato> uno = new ArrayList<>();
        uno.add(letras(0x010F, Build.MANUFACTURER));
        uno.add(letras(0x0110, Build.MODEL));
        uno.add(corto(0x0112, orientacion));
        uno.add(razon(0x011A, Camara.PPI, 1));
        uno.add(razon(0x011B, Camara.PPI, 1));
        uno.add(corto(0x0128, 2));
        uno.add(letras(0x0131, "Camplus"));
        uno.add(letras(0x0132, fecha));
        int largoUno = 2 + 12 * (uno.size() + 1) + 4, extra = 0;
        for (Dato d : uno) if (d.valor.length > 4) extra += d.valor.length + (d.valor.length & 1);
        uno.add(largo(0x8769, 8 + largoUno + extra));
        ByteArrayOutputStream t = new ByteArrayOutputStream();
        t.write(new byte[]{'M', 'M', 0, 42, 0, 0, 0, 8}, 0, 8);
        carpeta(t, uno);
        carpeta(t, dos);
        int n = t.size() + 8;
        ByteArrayOutputStream s = new ByteArrayOutputStream();
        s.write(new byte[]{(byte) 0xFF, (byte) 0xE1, (byte) (n >> 8), (byte) n, 'E', 'x', 'i', 'f', 0, 0}, 0, 10);
        s.write(t.toByteArray(), 0, t.size());
        return s.toByteArray();
    }

    private static void carpeta(ByteArrayOutputStream t, List<Dato> l) {
        int datos = t.size() + 2 + 12 * l.size() + 4;
        ByteArrayOutputStream fuera = new ByteArrayOutputStream();
        ByteBuffer b = ByteBuffer.allocate(2 + 12 * l.size() + 4);
        b.putShort((short) l.size());
        for (Dato d : l) {
            b.putShort((short) d.etiqueta).putShort((short) d.tipo).putInt(d.cuantos);
            if (d.valor.length <= 4) {
                b.put(d.valor);
            } else {
                b.putInt(datos + fuera.size());
                fuera.write(d.valor, 0, d.valor.length);
                if ((d.valor.length & 1) != 0) fuera.write(0);
            }
        }
        b.putInt(0);
        t.write(b.array(), 0, b.capacity());
        t.write(fuera.toByteArray(), 0, fuera.size());
    }
}
