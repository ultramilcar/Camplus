package com.bernardofunes.camplus;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.util.Size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Una cámara del teléfono y los tamaños de foto que ofrece a esta app. */
final class Lente {
    /** Una forma concreta de tomar la foto. */
    static final class Modo {
        final Size t;
        final int formato;
        /** Usa el modo de resolución máxima del sensor (sin unir píxeles). */
        final boolean maxima;
        /** Modo interno de Xiaomi: el sensor entrega la imagen cruda completa y la revela Camplus. */
        final boolean completa;

        Modo(Size t, int formato, boolean maxima) {
            this(t, formato, maxima, false);
        }

        Modo(Size t, int formato, boolean maxima, boolean completa) {
            this.completa = completa;
            this.t = t;
            this.formato = formato;
            this.maxima = maxima;
        }

        boolean raw() {
            return formato != ImageFormat.JPEG;
        }

        String nombre() {
            return (raw() ? "RAW_" : "") + mp(t).replace(' ', '_').replace("_MP", "MP") + (maxima ? "_sensorcompleto" : completa ? "_completa" : "");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Modo && ((Modo) o).t.equals(t) && ((Modo) o).formato == formato && ((Modo) o).maxima == maxima && ((Modo) o).completa == completa;
        }

        @Override
        public int hashCode() {
            return t.hashCode() * 31 + formato + (maxima ? 1 : 0) + (completa ? 2 : 0);
        }
    }

    final String id;
    final CameraCharacteristics c;
    final boolean oculta;
    final List<Modo> modos = new ArrayList<>();
    String nombre;

    Lente(String id, CameraCharacteristics c, boolean oculta) {
        this.id = id;
        this.c = c;
        this.oculta = oculta;
        agregar(c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP), false);
        agregar(c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION), true);
        if (trasera() && !puede(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)) {
            int[] d = null;
            try {
                d = c.get(new CameraCharacteristics.Key<>("org.codeaurora.qcamera3.quadra_cfa.qcfa_dimension", int[].class));
            } catch (RuntimeException ignorado) {
                // Solo existe en los teléfonos con este tipo de sensor.
            }
            // El revelado está hecho para este sensor: 200 MP en celdas de 4x4.
            if (d != null && d.length == 2 && d[0] == 16320 && d[1] == 12240) {
                modos.add(new Modo(new Size(d[0], d[1]), ImageFormat.JPEG, false, true));
                modos.add(new Modo(new Size(d[0] / 2, d[1] / 2), ImageFormat.JPEG, false, true));
            }
        }
    }

    private void agregar(StreamConfigurationMap m, boolean maxima) {
        if (m == null) return;
        for (int f : new int[]{ImageFormat.JPEG, ImageFormat.RAW_SENSOR})
            for (Size s : tamanos(m, f)) modos.add(new Modo(s, f, maxima));
    }

    /** Todos los tamaños, incluidos los de alta resolución que Android lista aparte. */
    static Set<Size> tamanos(StreamConfigurationMap m, int formato) {
        Set<Size> r = new LinkedHashSet<>();
        try {
            Size[] a = m.getOutputSizes(formato), b = m.getHighResolutionOutputSizes(formato);
            if (a != null) r.addAll(Arrays.asList(a));
            if (b != null) r.addAll(Arrays.asList(b));
        } catch (RuntimeException ignorado) {
            // Formato no admitido por esta cámara.
        }
        return r;
    }

    boolean trasera() {
        Integer f = c.get(CameraCharacteristics.LENS_FACING);
        return f == null || f != CameraMetadata.LENS_FACING_FRONT;
    }

    boolean puede(int capacidad) {
        int[] a = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
        if (a != null) for (int x : a) if (x == capacidad) return true;
        return false;
    }

    /** El mayor tamaño dentro del rango de megapíxeles, prefiriendo la proporción 4:3 del sensor. */
    Modo busca(double desde, double hasta, int formato, Boolean maxima) {
        Modo r = null;
        double mejor = -1;
        for (Modo m : modos) {
            if (m.formato != formato || maxima != null && m.maxima != maxima) continue;
            double x = megas(m.t);
            if (x < desde || x >= hasta) continue;
            double nota = x + (Math.abs((double) m.t.getWidth() / m.t.getHeight() - 4 / 3.0) < 0.05 ? 1000 : 0) + (m.maxima ? 0.5 : 0);
            if (nota > mejor) {
                mejor = nota;
                r = m;
            }
        }
        return r;
    }

    static double megas(Size s) {
        return s.getWidth() * (double) s.getHeight() / 1e6;
    }

    static String mp(Size s) {
        double m = megas(s);
        return m < 20 ? String.format(Locale.US, "%.1f MP", m) : Math.round(m) + " MP";
    }

    /** Las cámaras publicadas y también las que el fabricante deja abrir sin anunciarlas. */
    static List<Lente> todas(CameraManager cm) throws Exception {
        Set<String> ids = new LinkedHashSet<>(Arrays.asList(cm.getCameraIdList()));
        Set<String> publicas = new LinkedHashSet<>(ids);
        for (int i = 0; i < 130; i++) ids.add(String.valueOf(i));
        List<Lente> r = new ArrayList<>();
        for (String id : ids) {
            try {
                Lente l = new Lente(id, cm.getCameraCharacteristics(id), !publicas.contains(id));
                if (l.busca(0.1, 1000, ImageFormat.JPEG, null) != null) r.add(l);
            } catch (Exception ignorado) {
                // No existe o no se deja leer.
            }
        }
        int t = 0, f = 0;
        for (Lente l : r) {
            if (l.trasera()) l.nombre = ++t == 1 ? "Principal" : "Trasera " + t;
            else l.nombre = ++f == 1 ? "Frontal" : "Frontal " + f;
        }
        return r;
    }
}
