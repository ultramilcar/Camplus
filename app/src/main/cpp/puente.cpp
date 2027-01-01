#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <thread>

#include "revelado.h"

extern "C" JNIEXPORT jstring JNICALL Java_com_bernardofunes_camplus_Revelado_revelar(
    JNIEnv* e, jclass, jobject imagen, jint ancho, jint alto, jint paso, jint celda, jfloatArray neutro, jfloatArray ruido, jfloatArray color,
    jfloat exposicion, jint mapaAncho, jint mapaAlto, jfloatArray mapa, jbyteArray cabecera, jint fd, jfloatArray info, jobjectArray mini) {
    Cruda c;
    c.datos = static_cast<const uint8_t*>(e->GetDirectBufferAddress(imagen));
    c.bytes = size_t(e->GetDirectBufferCapacity(imagen));
    if (!c.datos) return e->NewStringUTF("no se pudo leer la imagen");
    c.ancho = ancho;
    c.alto = alto;
    c.paso = paso;
    c.celda = celda;
    c.exposicion = exposicion;
    float r[6];
    e->GetFloatArrayRegion(neutro, 0, 3, c.neutro);
    e->GetFloatArrayRegion(ruido, 0, 6, r);
    std::copy(r, r + 3, c.ruidoS);
    std::copy(r + 3, r + 6, c.ruidoO);
    e->GetFloatArrayRegion(color, 0, 9, c.color);
    if (mapa && mapaAncho > 1 && mapaAlto > 1) {
        c.mapaAncho = mapaAncho;
        c.mapaAlto = mapaAlto;
        c.mapa.resize(size_t(mapaAncho) * mapaAlto * 4);
        e->GetFloatArrayRegion(mapa, 0, jsize(c.mapa.size()), c.mapa.data());
    }
    std::vector<uint8_t> cab(size_t(e->GetArrayLength(cabecera)));
    e->GetByteArrayRegion(cabecera, 0, jsize(cab.size()), reinterpret_cast<jbyte*>(cab.data()));
    c.hilos = std::clamp(int(std::thread::hardware_concurrency()), 1, 6);
    Resumen s;
    std::string error;
    try {
        error = revelar(c, cab, [fd](const uint8_t* p, size_t n) {
            while (n) {
                ssize_t k = write(fd, p, std::min(n, size_t(1) << 20));
                if (k <= 0) return false;
                p += k;
                n -= size_t(k);
            }
            return true;
        }, s);
    } catch (const std::bad_alloc&) {
        error = "faltó memoria; cierre otras apps e intente de nuevo";
    }
    float i[9] = {float(s.ms), float(s.exposicion), float(s.grano), s.niveles[0], s.niveles[1], s.niveles[2], float(s.vineta), float(s.sombreadoAplicado), float(c.hilos)};
    e->SetFloatArrayRegion(info, 0, 9, i);
    if (mini && !s.mini.empty()) {
        jsize n = jsize(s.mini.size());
        if (jshortArray m = e->NewShortArray(n)) {
            e->SetShortArrayRegion(m, 0, n, reinterpret_cast<const jshort*>(s.mini.data()));
            e->SetObjectArrayElement(mini, 0, m);
        }
    }
    return error.empty() ? nullptr : e->NewStringUTF(error.c_str());
}
