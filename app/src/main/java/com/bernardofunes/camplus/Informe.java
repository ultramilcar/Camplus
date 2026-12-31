package com.bernardofunes.camplus;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.os.Build;

import java.lang.reflect.Array;
import java.util.List;

/** Texto con todo lo que el teléfono declara y lo que pasó en cada foto. */
final class Informe {
    private final StringBuilder tomas = new StringBuilder();

    synchronized void anota(String s) {
        tomas.append(s).append('\n');
    }

    synchronized String texto(Context c, List<Lente> lentes) {
        StringBuilder s = new StringBuilder("INFORME DE CAMPLUS ").append(Actualizador.instalada(c).versionName)
                .append("\nTeléfono: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE)
                .append(")\nAndroid ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(") · ")
                .append(Build.DISPLAY).append(" · ").append(Build.VERSION.INCREMENTAL).append("\n\n===== FOTOS TOMADAS =====\n");
        s.append(tomas.length() == 0 ? "Ninguna\n" : tomas);
        for (Lente l : lentes) camara(s, l, c.getSystemService(CameraManager.class));
        return s.toString();
    }

    private static void camara(StringBuilder s, Lente l, CameraManager cm) {
        s.append("\n===== CÁMARA ").append(l.id).append(" · ").append(l.nombre).append(l.oculta ? " · no anunciada" : "").append(" =====\n");
        mapa(s, "Modo normal", l.c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP));
        mapa(s, "Modo de resolución máxima", l.c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION));
        s.append("Lentes físicas: ").append(l.c.getPhysicalCameraIds()).append('\n');
        try {
            s.append("Extensiones: ").append(cm.getCameraExtensionCharacteristics(l.id).getSupportedExtensions()).append('\n');
        } catch (Exception | LinkageError e) {
            s.append("Extensiones: ").append(e).append('\n');
        }
        s.append("-- Características --\n");
        for (CameraCharacteristics.Key<?> k : l.c.getKeys()) {
            if (k.getName().contains("treamConfigurationMap")) continue;
            Object v;
            try {
                v = l.c.get(k);
            } catch (RuntimeException e) {
                v = e;
            }
            s.append(k.getName()).append(" = ").append(valor(v, 400)).append('\n');
        }
        s.append("-- Ajustes que admite --\n");
        for (CaptureRequest.Key<?> k : l.c.getAvailableCaptureRequestKeys()) s.append(k.getName()).append('\n');
        List<CaptureRequest.Key<?>> ses = l.c.getAvailableSessionKeys();
        if (ses != null) {
            s.append("-- Ajustes de sesión --\n");
            for (CaptureRequest.Key<?> k : ses) s.append(k.getName()).append('\n');
        }
    }

    private static void mapa(StringBuilder s, String titulo, StreamConfigurationMap m) {
        s.append(titulo).append(": ");
        if (m == null) {
            s.append("no lo ofrece\n");
            return;
        }
        s.append('\n');
        for (int f : m.getOutputFormats()) {
            String n = f == ImageFormat.JPEG ? "JPEG" : f == ImageFormat.RAW_SENSOR ? "RAW" : f == ImageFormat.RAW10 ? "RAW10"
                    : f == ImageFormat.YUV_420_888 ? "YUV" : f == ImageFormat.HEIC ? "HEIC" : f == ImageFormat.PRIVATE ? "PRIVADO"
                    : "0x" + Integer.toHexString(f);
            s.append("  ").append(n).append(": ").append(Lente.tamanos(m, f)).append('\n');
        }
    }

    static String resultado(CaptureResult r) {
        StringBuilder s = new StringBuilder();
        for (CaptureResult.Key<?> k : r.getKeys()) {
            Object v;
            try {
                v = r.get(k);
            } catch (RuntimeException e) {
                v = e;
            }
            s.append("    ").append(k.getName()).append(" = ").append(valor(v, 160)).append('\n');
        }
        return s.toString();
    }

    private static String valor(Object v, int max) {
        String t;
        if (v != null && v.getClass().isArray()) {
            StringBuilder s = new StringBuilder("[");
            int n = Array.getLength(v);
            for (int i = 0; i < n && s.length() < max; i++) s.append(i == 0 ? "" : ", ").append(Array.get(v, i));
            t = s.append("] (").append(n).append(')').toString();
        } else {
            t = String.valueOf(v);
        }
        t = t.replace('\n', ' ');
        return t.length() > max + 40 ? t.substring(0, max) + "…" : t;
    }
}
