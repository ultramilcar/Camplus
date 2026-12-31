package com.bernardofunes.camplus;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Busca, descarga e instala la versión publicada en GitHub. Es lo único de la app que usa internet. */
final class Actualizador {
    private static final String BASE = "https://github.com/ultramilcar/Camplus/releases/latest/download/";
    static final String RESULTADO = "camplus.RESULTADO";

    static final class Nueva {
        int codigo;
        String nombre, notas, sha256;
    }

    interface Avance {
        void van(int porcentaje);
    }

    static PackageInfo instalada(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** null si ya se tiene la última. */
    static Nueva buscar(Context c) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bajar("version.json", o, 64 * 1024, null);
        try {
            JSONObject j = new JSONObject(new String(o.toByteArray(), StandardCharsets.UTF_8));
            Nueva n = new Nueva();
            n.codigo = j.getInt("codigo");
            n.nombre = j.getString("version");
            n.notas = j.optString("notas", "");
            n.sha256 = j.getString("sha256");
            return n.codigo > instalada(c).getLongVersionCode() ? n : null;
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
    }

    static File descargar(Context c, Nueva n, Avance a) throws IOException {
        File f = new File(c.getCacheDir(), "Camplus.apk");
        try (FileOutputStream o = new FileOutputStream(f)) {
            String sha = bajar("Camplus.apk", o, 100L << 20, a);
            if (!sha.equalsIgnoreCase(n.sha256)) throw new IOException("La descarga llegó incompleta");
        } catch (IOException e) {
            f.delete();
            throw e;
        }
        return f;
    }

    /** Android deja que una app se actualice sin preguntar cuando ella misma instaló su versión anterior. */
    static boolean puedeSola(Context c) {
        if (Build.VERSION.SDK_INT < 31 || !c.getPackageManager().canRequestPackageInstalls()) return false;
        try {
            return c.getPackageName().equals(c.getPackageManager().getInstallSourceInfo(c.getPackageName()).getInstallingPackageName());
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static void instalar(Context c, File f) throws IOException {
        PackageInstaller pi = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(c.getPackageName());
        p.setSize(f.length());
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int id = pi.createSession(p);
        try (PackageInstaller.Session s = pi.openSession(id)) {
            try (InputStream i = new FileInputStream(f); OutputStream o = s.openWrite("Camplus.apk", 0, f.length())) {
                byte[] b = new byte[65536];
                for (int n; (n = i.read(b)) > 0; ) o.write(b, 0, n);
                s.fsync(o);
            }
            Intent r = new Intent(c, Receptor.class).setAction(RESULTADO);
            int mutable = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            s.commit(PendingIntent.getBroadcast(c, 9, r, PendingIntent.FLAG_UPDATE_CURRENT | mutable).getIntentSender());
        } catch (IOException | RuntimeException e) {
            pi.abandonSession(id);
            throw e;
        }
    }

    static void resultado(Context c, Intent i) {
        int estado = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (estado == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirma = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirma != null && Principal.visible) {
                c.startActivity(confirma.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else {
                int s = i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
                try {
                    c.getPackageManager().getPackageInstaller().abandonSession(s);
                } catch (RuntimeException e) {
                    Log.w("Camplus", "Sesión", e);
                }
            }
        } else if (estado != PackageInstaller.STATUS_SUCCESS) {
            Log.w("Camplus", "Instalación " + estado + ": " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
            Principal.fallo(estado);
        }
    }

    private static String bajar(String archivo, OutputStream o, long max, Avance a) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(BASE + archivo).openConnection();
        h.setConnectTimeout(12000);
        h.setReadTimeout(20000);
        h.setRequestProperty("User-Agent", "Camplus");
        h.setUseCaches(false);
        try (InputStream i = h.getInputStream()) {
            if (h.getResponseCode() != 200) throw new IOException("Respuesta " + h.getResponseCode());
            long total = h.getContentLengthLong(), van = 0;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[32768];
            int n, ultimo = -1;
            while ((n = i.read(b)) > 0) {
                van += n;
                if (van > max) throw new IOException("Archivo demasiado grande");
                md.update(b, 0, n);
                o.write(b, 0, n);
                if (a != null && total > 0 && (int) (van * 100 / total) != ultimo) {
                    ultimo = (int) (van * 100 / total);
                    a.van(ultimo);
                }
            }
            StringBuilder s = new StringBuilder();
            for (byte x : md.digest()) s.append(String.format("%02x", x));
            return s.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        } finally {
            h.disconnect();
        }
    }

    private Actualizador() {
    }
}
