#include "jpeg.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace {
const uint8_t ZZ[64] = {0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
                        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};
const uint8_t QY[64] = {16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
                        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
const uint8_t QC[64] = {17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
                        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};
// Tablas de Huffman del anexo K de la norma.
const uint8_t DCN[2][16] = {{0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0}, {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0}};
const uint8_t ACN[2][16] = {{0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d}, {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77}};
const uint8_t ACV[2][162] = {
    {0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1,
     0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x34, 0x35, 0x36, 0x37,
     0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a,
     0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3,
     0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3,
     0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa},
    {0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1,
     0x09, 0x23, 0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26, 0x27, 0x28, 0x29, 0x2a, 0x35, 0x36,
     0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
     0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a,
     0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca,
     0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa}};

void tabla(const uint8_t* n, const uint8_t* v, uint16_t* c, uint8_t* l) {
    int codigo = 0, k = 0;
    for (int i = 0; i < 16; i++, codigo <<= 1)
        for (int j = 0; j < n[i]; j++, k++) {
            c[v[k]] = uint16_t(codigo++);
            l[v[k]] = uint8_t(i + 1);
        }
}

// Transformada de Arai, Agui y Nakajima; su escala se compensa en la tabla de cuantización.
inline void dct(float* d, int p) {
    float a0 = d[0] + d[7 * p], a7 = d[0] - d[7 * p], a1 = d[p] + d[6 * p], a6 = d[p] - d[6 * p];
    float a2 = d[2 * p] + d[5 * p], a5 = d[2 * p] - d[5 * p], a3 = d[3 * p] + d[4 * p], a4 = d[3 * p] - d[4 * p];
    float b0 = a0 + a3, b3 = a0 - a3, b1 = a1 + a2, b2 = a1 - a2;
    d[0] = b0 + b1;
    d[4 * p] = b0 - b1;
    float z1 = (b2 + b3) * 0.707106781f;
    d[2 * p] = b3 + z1;
    d[6 * p] = b3 - z1;
    b0 = a4 + a5;
    b1 = a5 + a6;
    b2 = a6 + a7;
    float z5 = (b0 - b2) * 0.382683433f, z2 = 0.541196100f * b0 + z5, z4 = 1.306562965f * b2 + z5, z3 = b1 * 0.707106781f;
    float z11 = a7 + z3, z13 = a7 - z3;
    d[5 * p] = z13 + z2;
    d[3 * p] = z13 - z2;
    d[p] = z11 + z4;
    d[7 * p] = z11 - z4;
}

struct Bits {
    std::vector<uint8_t>& s;
    uint64_t a = 0;
    int n = 0;
    void pon(uint32_t v, int l) {
        a = a << l | v;
        n += l;
        while (n >= 8) {
            uint8_t b = uint8_t(a >> (n - 8));
            s.push_back(b);
            if (b == 0xFF) s.push_back(0);
            n -= 8;
        }
    }
    void fin() {
        if (n > 0) pon((1u << (8 - n)) - 1, 8 - n);
    }
};
}  // namespace

CodificadorJpeg::CodificadorJpeg(int ancho, int alto, int calidad) : ancho_(ancho), alto_(alto) {
    int e = calidad < 50 ? 5000 / calidad : 200 - calidad * 2;
    const float f[8] = {1, 1.387039845f, 1.306562965f, 1.175875602f, 1, 0.785694958f, 0.541196100f, 0.275899379f};
    for (int t = 0; t < 2; t++) {
        for (int i = 0; i < 64; i++) {
            q_[t][i] = uint8_t(std::clamp(((t ? QC : QY)[i] * e + 50) / 100, 1, 255));
            escala_[t][i] = 1 / (q_[t][i] * f[i / 8] * f[i % 8] * 8);
        }
        uint8_t v[12];
        for (int i = 0; i < 12; i++) v[i] = uint8_t(i);
        std::memset(acL_[t], 0, 256);
        tabla(DCN[t], v, dcC_[t], dcL_[t]);
        tabla(ACN[t], ACV[t], acC_[t], acL_[t]);
    }
}

std::vector<uint8_t> CodificadorJpeg::inicio(const std::vector<uint8_t>& cabecera) const {
    std::vector<uint8_t> s = {0xFF, 0xD8};
    s.insert(s.end(), cabecera.begin(), cabecera.end());
    auto p16 = [&](int v) {
        s.push_back(uint8_t(v >> 8));
        s.push_back(uint8_t(v));
    };
    for (int t = 0; t < 2; t++) {
        p16(0xFFDB);
        p16(67);
        s.push_back(uint8_t(t));
        for (int i = 0; i < 64; i++) s.push_back(q_[t][ZZ[i]]);
    }
    p16(0xFFC0);
    p16(17);
    s.push_back(8);
    p16(alto_);
    p16(ancho_);
    for (int v : {3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1}) s.push_back(uint8_t(v));
    for (int t = 0; t < 2; t++) {
        p16(0xFFC4);
        p16(19 + 12);
        s.push_back(uint8_t(t));
        s.insert(s.end(), DCN[t], DCN[t] + 16);
        for (int i = 0; i < 12; i++) s.push_back(uint8_t(i));
        p16(0xFFC4);
        p16(19 + 162);
        s.push_back(uint8_t(0x10 | t));
        s.insert(s.end(), ACN[t], ACN[t] + 16);
        s.insert(s.end(), ACV[t], ACV[t] + 162);
    }
    // Cada fila de bloques se reinicia: así no depende de la anterior.
    p16(0xFFDD);
    p16(4);
    p16(bloques());
    p16(0xFFDA);
    p16(12);
    for (int v : {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0}) s.push_back(uint8_t(v));
    return s;
}

void CodificadorJpeg::fila(int n, const uint8_t* y, const uint8_t* cb, const uint8_t* cr, int paso, std::vector<uint8_t>& sale) const {
    Bits b{sale};
    int antes[3] = {0, 0, 0};
    auto bloque = [&](const uint8_t* p, int ps, int comp) {
        float d[64];
        for (int i = 0; i < 8; i++)
            for (int j = 0; j < 8; j++) d[i * 8 + j] = float(p[i * ps + j]) - 128;
        for (int i = 0; i < 8; i++) dct(d + i * 8, 1);
        for (int i = 0; i < 8; i++) dct(d + i, 8);
        int t = comp > 0, c[64];
        for (int i = 0; i < 64; i++) c[i] = int(std::lrintf(d[i] * escala_[t][i]));
        int dif = c[0] - antes[comp];
        antes[comp] = c[0];
        auto largo = [](int v) { return v ? 32 - __builtin_clz(unsigned(v < 0 ? -v : v)) : 0; };
        int l = largo(dif);
        b.pon(dcC_[t][l], dcL_[t][l]);
        if (l) b.pon(uint32_t(dif < 0 ? dif + (1 << l) - 1 : dif), l);
        int ceros = 0;
        for (int i = 1; i < 64; i++) {
            int v = c[ZZ[i]];
            if (!v) {
                ceros++;
                continue;
            }
            for (; ceros > 15; ceros -= 16) b.pon(acC_[t][0xF0], acL_[t][0xF0]);
            v = std::clamp(v, -1023, 1023);
            l = largo(v);
            b.pon(acC_[t][ceros << 4 | l], acL_[t][ceros << 4 | l]);
            b.pon(uint32_t(v < 0 ? v + (1 << l) - 1 : v), l);
            ceros = 0;
        }
        if (ceros) b.pon(acC_[t][0], acL_[t][0]);
    };
    for (int m = 0; m < bloques(); m++) {
        for (int k = 0; k < 4; k++) bloque(y + (k / 2 * 8) * paso + m * 16 + k % 2 * 8, paso, 0);
        bloque(cb + m * 8, paso / 2, 1);
        bloque(cr + m * 8, paso / 2, 2);
    }
    b.fin();
    sale.push_back(0xFF);
    sale.push_back(n + 1 == filas() ? 0xD9 : uint8_t(0xD0 | (n & 7)));
}
