package com.bernardofunes.camplus;

import java.util.Arrays;

/** Marca 300 PPI en la cabecera de un JPEG y lee su tamaño real, sin volver a comprimir la foto. */
final class Jpeg {
    int ancho, alto;
    /** PPI que traía la foto de la cámara; 0 si no traía ninguno. */
    int ppiOriginal;
    /** Cabecera corregida; sustituye a los primeros {@link #consumidos} bytes del archivo. */
    byte[] cabecera;
    int consumidos;

    static Jpeg preparar(byte[] b, int ppi) {
        Jpeg j = new Jpeg();
        j.consumidos = b.length;
        j.cabecera = b;
        boolean marcado = false;
        int p = 2;
        while (p + 4 <= b.length && (b[p] & 255) == 0xFF) {
            int m = b[p + 1] & 255;
            if (m == 0xFF) {
                p++;
                continue;
            }
            if (m == 0xDA || m == 0xD9) break;
            int largo = u16(b, p + 2, false), d = p + 4, fin = p + 2 + largo;
            if (largo < 2 || fin > b.length) break;
            if (m == 0xE0 && largo >= 16 && b[d] == 'J' && b[d + 1] == 'F' && b[d + 2] == 'I' && b[d + 3] == 'F') {
                if (b[d + 7] == 1 && j.ppiOriginal == 0) j.ppiOriginal = u16(b, d + 8, false);
                b[d + 7] = 1;
                p16(b, d + 8, ppi, false);
                p16(b, d + 10, ppi, false);
                marcado = true;
            } else if (m == 0xE1 && largo > 16 && b[d] == 'E' && b[d + 1] == 'x' && b[d + 2] == 'i' && b[d + 3] == 'f') {
                marcado |= j.exif(b, d + 6, fin, ppi);
            } else if (m >= 0xC0 && m <= 0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC && largo >= 8) {
                j.alto = u16(b, d + 1, false);
                j.ancho = u16(b, d + 3, false);
            }
            p = fin;
        }
        if (!marcado && b.length > 2) {
            byte[] app0 = {(byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F', 0, 1, 1, 1,
                    (byte) (ppi >> 8), (byte) ppi, (byte) (ppi >> 8), (byte) ppi, 0, 0};
            byte[] n = Arrays.copyOf(b, b.length + app0.length);
            System.arraycopy(b, 2, n, 2 + app0.length, b.length - 2);
            System.arraycopy(app0, 0, n, 2, app0.length);
            j.cabecera = n;
        }
        return j;
    }

    private boolean exif(byte[] b, int t, int fin, int ppi) {
        boolean le = b[t] == 'I';
        long ifd = t + u32(b, t + 4, le);
        if (ifd < t || ifd + 2 > fin) return false;
        int i0 = (int) ifd, n = u16(b, i0, le), hechos = 0;
        for (int k = 0; k < n; k++) {
            int e = i0 + 2 + 12 * k;
            if (e + 12 > fin) break;
            int etiqueta = u16(b, e, le);
            if (etiqueta == 0x011A || etiqueta == 0x011B) {
                long v = t + u32(b, e + 8, le);
                if (v < t || v + 8 > fin) continue;
                long den = u32(b, (int) v + 4, le);
                if (etiqueta == 0x011A && den > 0) ppiOriginal = (int) (u32(b, (int) v, le) / den);
                p32(b, (int) v, ppi, le);
                p32(b, (int) v + 4, 1, le);
                hechos++;
            } else if (etiqueta == 0x0128) {
                p16(b, e + 8, 2, le);
            }
        }
        return hechos == 2;
    }

    private static int u16(byte[] b, int p, boolean le) {
        int x = b[p] & 255, y = b[p + 1] & 255;
        return le ? y << 8 | x : x << 8 | y;
    }

    private static long u32(byte[] b, int p, boolean le) {
        long x = u16(b, p, le), y = u16(b, p + 2, le);
        return le ? y << 16 | x : x << 16 | y;
    }

    private static void p16(byte[] b, int p, int v, boolean le) {
        b[le ? p : p + 1] = (byte) v;
        b[le ? p + 1 : p] = (byte) (v >> 8);
    }

    private static void p32(byte[] b, int p, int v, boolean le) {
        p16(b, le ? p : p + 2, v & 0xFFFF, le);
        p16(b, le ? p + 2 : p, v >>> 16, le);
    }

    private Jpeg() {
    }
}
