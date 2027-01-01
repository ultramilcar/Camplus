package com.bernardofunes.camplus;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Guarda en la carpeta Descargas. */
final class Archivos {
    interface Escribe {
        void en(FileOutputStream o) throws IOException;
    }

    static Uri guardar(Context c, String nombre, String tipo, Escribe e) throws IOException {
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, nombre);
        v.put(MediaStore.MediaColumns.MIME_TYPE, tipo);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) throw new IOException("Android no dejó crear el archivo en Descargas");
        try (ParcelFileDescriptor d = r.openFileDescriptor(u, "w"); FileOutputStream o = new FileOutputStream(d.getFileDescriptor())) {
            e.en(o);
            o.flush();
        } catch (IOException | RuntimeException | OutOfMemoryError x) {
            r.delete(u, null, null);
            throw x;
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        r.update(u, v, null, null);
        return u;
    }

    /** El centro a tamaño real, abarcando la misma parte de la escena en cualquier resolución. */
    static byte[] centro(Context c, Uri foto) throws IOException {
        try (ParcelFileDescriptor d = c.getContentResolver().openFileDescriptor(foto, "r")) {
            BitmapRegionDecoder g = BitmapRegionDecoder.newInstance(d);
            try {
                int w = g.getWidth(), h = g.getHeight(), l = Math.round(Math.max(w, h) * 400 / 4080f);
                return bytes(g.decodeRegion(new Rect((w - l) / 2, (h - l) / 2, (w + l) / 2, (h + l) / 2), new BitmapFactory.Options()), 95);
            } finally {
                g.recycle();
            }
        }
    }

    /** La foto entera, reducida. */
    static byte[] vista(Context c, Uri foto) throws IOException {
        try (ParcelFileDescriptor d = c.getContentResolver().openFileDescriptor(foto, "r")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFileDescriptor(d.getFileDescriptor(), null, o);
            o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(o.outWidth, o.outHeight) / 1900));
            o.inJustDecodeBounds = false;
            return bytes(BitmapFactory.decodeFileDescriptor(d.getFileDescriptor(), null, o), 92);
        }
    }

    private static byte[] bytes(Bitmap b, int calidad) throws IOException {
        if (b == null) throw new IOException("No se pudo leer la foto");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, calidad, o);
        b.recycle();
        return o.toByteArray();
    }

    private Archivos() {
    }
}
