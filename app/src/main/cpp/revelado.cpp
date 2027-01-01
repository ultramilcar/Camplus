#include "revelado.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <mutex>
#include <thread>

#include "jpeg.h"

namespace {
using std::vector;

template <class F>
void paralelo(int hilos, int n, F f) {
    std::atomic<int> i{0};
    auto t = [&] {
        for (int k; (k = i++) < n;) f(k);
    };
    vector<std::thread> v;
    for (int h = 1; h < hilos; h++) v.emplace_back(t);
    t();
    for (auto& h : v) h.join();
}

// El patrón es verde-rojo / azul-verde, en celdas de 1 o de 4 píxeles.
inline int canal(int cx, int cy) { return (cx & 1) == (cy & 1) ? 1 : (cy & 1) ? 2 : 0; }

inline float suave(float a, float b, float x) {
    x = std::clamp((x - a) / (b - a), 0.f, 1.f);
    return x * x * (3 - 2 * x);
}

class Revelador {
public:
    Revelador(const Cruda& c, Resumen& r) : c_(c), r_(r), W(c.ancho), H(c.alto), bw(W / (c.celda == 4 ? 4 : 2)), bh(H / (c.celda == 4 ? 4 : 2)), k(W / bw) {}

    std::string haz(const vector<uint8_t>& cabecera, const std::function<bool(const uint8_t*, size_t)>& escribe) {
        if (c_.bytes < size_t(c_.paso) * (H - 1) + size_t(W) * 5 / 4) return "la imagen llegó incompleta";
        fases();
        miniatura();
        sombreado();
        medirRuido();
        base();
        limpiarBase();
        medirNiveles();
        tono();
        return franjas(cabecera, escribe);
    }

private:
    const Cruda& c_;
    Resumen& r_;
    const int W, H, bw, bh, k;
    static constexpr int LT = 512;
    int tw = 0, th = 0;
    vector<float> fase;              // ganancia de cada una de las 64 posiciones, por zona
    vector<float> B[3];              // imagen a color de 12.5 MP que sirve de base
    vector<float> zona;              // aclarado local
    int zw = 0, zh = 0;
    float expo = 1;
    bool corrige = true;
    float ruidoS[3], ruidoO[3], nivelF[3] = {1, 1, 1};
    vector<uint8_t> curva;
    static constexpr int NC = 8192;
    static constexpr float TOPE = 6;

    void leer(int y, uint16_t* s) const {
        const uint8_t* p = c_.datos + size_t(y) * c_.paso;
        for (int x = 0; x + 3 < W; x += 4, p += 5) {
            int b = p[4];
            s[x] = uint16_t(p[0] << 2 | (b & 3));
            s[x + 1] = uint16_t(p[1] << 2 | (b >> 2 & 3));
            s[x + 2] = uint16_t(p[2] << 2 | (b >> 4 & 3));
            s[x + 3] = uint16_t(p[3] << 2 | (b >> 6));
        }
    }

    /// Cada grupo de píxeles comparte microlente y unos reciben más luz que otros; se mide por zonas y se iguala.
    void fases() {
        tw = std::max(1, W / LT);
        th = std::max(1, H / LT);
        fase.assign(size_t(tw) * th * 64, 1);
        if (c_.celda != 4) return;
        vector<float> crudo(fase.size(), 1);
        paralelo(c_.hilos, th, [&](int ty) {
            vector<uint16_t> l(W + 4);
            vector<double> s(size_t(tw) * 64, 0), n(size_t(tw) * 64, 0);
            int y0 = ty * LT, y1 = ty + 1 == th ? H / 8 * 8 : y0 + LT;
            for (int y = y0; y < y1; y++) {
                leer(y, l.data());
                for (int x = 0; x < W; x++) {
                    if (l[x] > 900) continue;
                    int q = std::min(x / LT, tw - 1) * 64 + (y & 7) * 8 + (x & 7);
                    s[q] += l[x] - c_.negro;
                    n[q]++;
                }
            }
            for (int tx = 0; tx < tw; tx++)
                for (int cy = 0; cy < 2; cy++)
                    for (int cx = 0; cx < 2; cx++) {
                        double m[16], t = 0;
                        bool bien = true;
                        for (int i = 0; i < 16; i++) {
                            int q = tx * 64 + (cy * 4 + i / 4) * 8 + cx * 4 + i % 4;
                            bien &= n[q] > 800;
                            m[i] = s[q] / std::max(1.0, n[q]);
                            t += m[i] / 16;
                        }
                        for (int i = 0; i < 16; i++) {
                            int q = (ty * tw + tx) * 64 + (cy * 4 + i / 4) * 8 + cx * 4 + i % 4;
                            crudo[q] = bien && m[i] > 1 && t > 2 ? std::clamp(float(t / m[i]), 0.7f, 1.45f) : 1;
                        }
                    }
        });
        for (int ty = 0; ty < th; ty++)
            for (int tx = 0; tx < tw; tx++)
                for (int q = 0; q < 64; q++) {
                    float s = 0, n = 0;
                    for (int y = std::max(0, ty - 1); y <= std::min(th - 1, ty + 1); y++)
                        for (int x = std::max(0, tx - 1); x <= std::min(tw - 1, tx + 1); x++) s += crudo[(y * tw + x) * 64 + q], n++;
                    fase[(ty * tw + tx) * 64 + q] = s / n;
                }
    }

    float ganancia(int ch, float u, float v) const {
        if (!c_.mapaAncho || !corrige) return 1;
        float x = std::clamp(u, 0.f, 1.f) * (c_.mapaAncho - 1), y = std::clamp(v, 0.f, 1.f) * (c_.mapaAlto - 1);
        int x0 = std::min(int(x), std::max(0, c_.mapaAncho - 2)), y0 = std::min(int(y), std::max(0, c_.mapaAlto - 2));
        int x1 = std::min(x0 + 1, c_.mapaAncho - 1), y1 = std::min(y0 + 1, c_.mapaAlto - 1);
        x -= x0;
        y -= y0;
        auto m = [&](int a, int b) {
            const float* p = &c_.mapa[size_t(b * c_.mapaAncho + a) * 4];
            return ch == 0 ? p[0] : ch == 2 ? p[3] : (p[1] + p[2]) / 2;
        };
        return (m(x0, y0) * (1 - x) + m(x1, y0) * x) * (1 - y) + (m(x0, y1) * (1 - x) + m(x1, y1) * x) * y;
    }

    /// Fila lista para usar: sin negro, con fases, viñeteo y balance de blancos. 1 = blanco del sensor. `n` es la varianza del ruido.
    void fila(int y, const uint16_t* l, float* v, float* n) const {
        const int S = c_.celda, cy = y / S & 1;
        float gs[2], g0[2], g1[2];
        const float e = 1 / (c_.blanco - c_.negro);
        float fy = std::clamp((y + .5f) / LT - .5f, 0.f, float(th - 1));
        int ty = std::min(int(fy), th - 1), ty1 = std::min(ty + 1, th - 1);
        fy -= ty;
        for (int x0 = 0; x0 < W; x0 += 64) {
            int x1 = std::min(W, x0 + 64);
            for (int cx = 0; cx < 2; cx++) {
                int ch = canal(cx, cy);
                gs[cx] = 1 / c_.neutro[ch];
                g0[cx] = gs[cx] * ganancia(ch, float(x0) / W, (y + .5f) / H);
                g1[cx] = gs[cx] * ganancia(ch, float(x1) / W, (y + .5f) / H);
            }
            float f[8] = {1, 1, 1, 1, 1, 1, 1, 1};
            if (S == 4) {
                float fx = std::clamp((x0 + 32.f) / LT - .5f, 0.f, float(tw - 1));
                int tx = std::min(int(fx), tw - 1), tx1 = std::min(tx + 1, tw - 1);
                fx -= tx;
                for (int i = 0; i < 8; i++) {
                    int q = (y & 7) * 8 + i;
                    f[i] = (fase[(ty * tw + tx) * 64 + q] * (1 - fx) + fase[(ty * tw + tx1) * 64 + q] * fx) * (1 - fy) +
                           (fase[(ty1 * tw + tx) * 64 + q] * (1 - fx) + fase[(ty1 * tw + tx1) * 64 + q] * fx) * fy;
                }
            }
            for (int x = x0; x < x1; x++) {
                int cx = x / S & 1, ch = canal(cx, cy);
                float r = (l[x] - c_.negro) * e, t = (x - x0) / 64.f;
                float g = g0[cx] + (g1[cx] - g0[cx]) * t;
                // Cerca del blanco la fase no se corrige: ahí el píxel ya está lleno.
                float h = 1 + (f[x & 7] - 1) * (1 - std::clamp((r - .8f) * 6, 0.f, 1.f));
                v[x] = r * h * g;
                if (n) n[x] = (ruidoS[ch] * std::max(r, 0.f) + ruidoO[ch]) * h * h * g * g;
            }
        }
    }

    void miniatura() {
        const int P = W / 1020 / 2 * 2, paso = std::max(8, P);
        r_.miniAncho = W / paso;
        r_.miniAlto = H / paso;
        r_.mini.assign(size_t(r_.miniAncho) * r_.miniAlto * 3, 0);
        paralelo(c_.hilos, r_.miniAlto, [&](int my) {
            vector<uint16_t> l(W + 4);
            vector<float> s(size_t(r_.miniAncho) * 3, 0), n(s.size(), 0);
            for (int y = my * paso; y < (my + 1) * paso; y++) {
                leer(y, l.data());
                for (int x = 0; x < r_.miniAncho * paso; x++) {
                    int q = x / paso * 3 + canal(x / c_.celda, y / c_.celda);
                    s[q] += l[x];
                    n[q]++;
                }
            }
            for (size_t i = 0; i < s.size(); i++) r_.mini[size_t(my) * s.size() + i] = uint16_t(s[i] / std::max(1.f, n[i]) * 16);
        });
    }

    /// El grano crece con la ganancia: si en las esquinas es mayor para la misma luz, el sensor ya corrigió el viñeteo.
    void sombreado() {
        if (!c_.mapaAncho) return;
        auto grano = [&](int x0, int y0) {
            const int N = 1024 / (c_.celda == 4 ? 1 : 2), d = 2 * c_.celda;
            x0 = std::clamp(x0, 0, std::max(0, W - N - d)) & ~7;
            y0 = std::clamp(y0, 0, std::max(0, H - N)) & ~7;
            vector<uint16_t> l(W + 4);
            vector<float> g;
            for (int y = y0; y < std::min(H, y0 + N); y += 8) {
                leer(y, l.data());
                for (int x = x0; x + 64 < std::min(W - d, x0 + N); x += 64) {
                    double s = 0, v = 0;
                    int n = 0;
                    for (int i = x; i < x + 64; i++) {
                        if (canal(i / c_.celda, y / c_.celda) != 1) continue;
                        float a = l[i] - c_.negro, b = l[i + d] - c_.negro;
                        s += a + b;
                        v += (a - b) * (a - b);
                        n++;
                    }
                    if (n && s / n > 24 && s / n < 1500) g.push_back(float(v / n / (s / n)));
                }
            }
            if (g.size() < 60) return -1.f;
            std::nth_element(g.begin(), g.begin() + g.size() / 4, g.end());
            return g[g.size() / 4];
        };
        float centro = grano(W / 2 - 512, H / 2 - 512), s = 0, m = 0;
        int n = 0;
        for (int i = 0; i < 4; i++) {
            float g = grano(i % 2 ? W : 0, i / 2 ? H : 0);
            if (g < 0 || centro <= 0) continue;
            s += g / centro;
            m += ganancia(1, float(i % 2), float(i / 2)) / ganancia(1, .5f, .5f);
            n++;
        }
        if (!n) return;
        r_.vineta = s / n;
        r_.sombreadoAplicado = s / n > std::sqrt(m / n);
        corrige = !r_.sombreadoAplicado;
    }

    /// Compara el grano declarado por el teléfono con el que de verdad tiene la imagen y usa el mayor.
    void medirRuido() {
        vector<float> g;
        std::mutex u;
        const int d = 8, F = 160;
        const float e = 1 / (c_.blanco - c_.negro);
        paralelo(c_.hilos, F, [&](int q) {
            int y = int(int64_t(H - 8) * q / F);
            vector<uint16_t> l(W + 4);
            vector<float> mio;
            leer(y, l.data());
            for (int x = 0; x + 72 < W; x += W > 4000 ? 256 : 64) {
                // Diferencia doble: anula los cambios graduales de luz.
                double s = 0, v = 0;
                int n = 0;
                for (int i = x; i < x + 56 && i + 2 * d < W; i++) {
                    if (canal(i / c_.celda, y / c_.celda) != 1) continue;
                    double a = l[i], b = l[i + d], c = l[i + 2 * d], t = a - 2 * b + c;
                    s += b - c_.negro;
                    v += t * t / 6;
                    n++;
                }
                if (n < 12 || s / n > 800) continue;
                float m = float(std::max(s / n * e, 0.0)), dice = ruidoDe(m);
                mio.push_back(float(v / n * e * e) / dice);
            }
            std::lock_guard<std::mutex> c(u);
            g.insert(g.end(), mio.begin(), mio.end());
        });
        float f = 1;
        if (g.size() > 50) {
            std::nth_element(g.begin(), g.begin() + g.size() * 3 / 10, g.end());
            f = std::clamp(g[g.size() * 3 / 10] * 1.08f, .6f, 60.f);
        }
        r_.grano = f;
        for (int i = 0; i < 3; i++) ruidoS[i] = c_.ruidoS[i] * f, ruidoO[i] = c_.ruidoO[i] * f;
    }
    float ruidoDe(float v) const { return c_.ruidoS[1] * v + c_.ruidoO[1] + 1e-9f; }

    /// Imagen a color a un cuarto (o a la mitad) del tamaño.
    void base() {
        for (auto& b : B) b.assign(size_t(bw) * bh, 0);
        if (c_.celda == 4) {
            vector<float> m(size_t(bw) * bh);
            paralelo(c_.hilos, bh, [&](int by) {
                vector<uint16_t> l(W + 4);
                vector<float> v(W);
                float* s = &m[size_t(by) * bw];
                for (int i = 0; i < 4; i++) {
                    leer(by * 4 + i, l.data());
                    fila(by * 4 + i, l.data(), v.data(), nullptr);
                    for (int x = 0; x < bw * 4; x++) s[x / 4] += v[x] / 16;
                }
            });
            color(m);
        } else {
            const int G = std::max(1, c_.hilos) * 4;
            paralelo(c_.hilos, G, [&](int g) {
                int y0 = int(int64_t(bh) * g / G), y1 = int(int64_t(bh) * (g + 1) / G);
                vector<uint16_t> l(W + 4);
                vector<vector<float>> f(8, vector<float>(W));
                int tiene[8] = {-9, -9, -9, -9, -9, -9, -9, -9};
                auto toma = [&](int y) -> const float* {
                    if (y < 0) y = y + 2 + (y < -2) * 2;
                    if (y >= H) y = y - 2 - (y >= H + 2) * 2;
                    int s = y & 7;
                    if (tiene[s] != y) {
                        leer(y, l.data());
                        fila(y, l.data(), f[s].data(), nullptr);
                        tiene[s] = y;
                    }
                    return f[s].data();
                };
                // Diferencia entre un rojo o azul y el verde que le rodea.
                auto dif = [&](const float* ar, const float* m, const float* ab, int x) {
                    return m[x] - (m[x ? x - 1 : 1] + m[x + 1 < W ? x + 1 : W - 2] + ar[x] + ab[x]) / 4;
                };
                // El rojo y el azul se llevan al centro de cada grupo de 2x2 siguiendo al verde, que es más nítido:
                // si se promediaran solos, las líneas negras finas quedarían rojizas.
                for (int y = y0; y < y1; y++) {
                    const float* r[6];
                    for (int q = 0; q < 6; q++) r[q] = toma(2 * y - 2 + q);
                    for (int x = 0; x < bw; x++) {
                        int p = 2 * x, izq = x ? p - 1 : p + 1, der = x + 1 < bw ? p + 2 : p;
                        size_t i = size_t(y) * bw + x;
                        float g = (r[2][p] + r[3][p + 1]) / 2;
                        B[1][i] = g;
                        B[0][i] = std::max(0.f, g + (9 * dif(r[1], r[2], r[3], p + 1) + 3 * dif(r[1], r[2], r[3], izq) + 3 * dif(r[3], r[4], r[5], p + 1) + dif(r[3], r[4], r[5], izq)) / 16);
                        B[2][i] = std::max(0.f, g + (9 * dif(r[2], r[3], r[4], p) + 3 * dif(r[2], r[3], r[4], der) + 3 * dif(r[0], r[1], r[2], p) + dif(r[0], r[1], r[2], der)) / 16);
                    }
                }
            });
        }
    }

    /// Interpolación de Malvar, He y Cutler.
    void clasica(const vector<float>& m, int x, int y, float* s) const {
        auto q = [&](int dx, int dy) {
            int a = std::abs(x + dx), b = std::abs(y + dy);
            if (a >= bw) a = 2 * bw - 2 - a;
            if (b >= bh) b = 2 * bh - 2 - b;
            return m[size_t(b) * bw + a];
        };
        float p = q(0, 0), h1 = q(-1, 0) + q(1, 0), v1 = q(0, -1) + q(0, 1), h2 = q(-2, 0) + q(2, 0), v2 = q(0, -2) + q(0, 2);
        float d = q(-1, -1) + q(1, -1) + q(-1, 1) + q(1, 1);
        int ch = canal(x, y);
        if (ch == 1) {
            float h = (5 * p + 4 * h1 - d - h2 + .5f * v2) / 8, v = (5 * p + 4 * v1 - d - v2 + .5f * h2) / 8;
            s[1] = p;
            s[0] = (y & 1) ? v : h;
            s[2] = (y & 1) ? h : v;
        } else {
            float o = (6 * p + 2 * d - 1.5f * (h2 + v2)) / 8;
            s[1] = (4 * p + 2 * (h1 + v1) - h2 - v2) / 8;
            s[0] = ch == 0 ? p : o;
            s[2] = ch == 2 ? p : o;
        }
        for (int i = 0; i < 3; i++) s[i] = std::max(s[i], 0.f);
    }

    /// Separa luz y color: cada celda ve un solo color, y su luz se deduce con la proporción de color de las celdas
    /// vecinas de luz parecida. Así el detalle fino en blanco y negro no se convierte en manchas de color.
    void color(const vector<float>& m) {
        const size_t N = m.size();
        const int R = 4;
        float esp[2 * R + 1];
        for (int i = -R; i <= R; i++) esp[i + R] = std::exp(-i * i / (2 * 2.2f * 2.2f));
        vector<float> L(N), M(N), tr(N), tb(N);  // tr y tb: color de la zona, sin detalle
        for (int vez = 0; vez < 3; vez++) {
            paralelo(c_.hilos, bh, [&](int y) {
                for (int x = 0; x < bw; x++) {
                    size_t i = size_t(y) * bw + x;
                    float a[3] = {0, 0, 0}, b[3] = {1e-9f, 1e-9f, 1e-9f}, li = vez ? L[i] : 0;
                    float tol = vez ? 1 / (.0064f * li * li + 12 * varianzaBase(1, li, float(x) / bw, float(y) / bh) + 1e-10f) : 0;
                    for (int dy = -R; dy <= R; dy++) {
                        int yy = std::abs(y + dy);
                        if (yy >= bh) yy = 2 * bh - 2 - yy;
                        const float *fm = &m[size_t(yy) * bw], *fl = &L[size_t(yy) * bw];
                        for (int dx = -R; dx <= R; dx++) {
                            int xx = std::abs(x + dx);
                            if (xx >= bw) xx = 2 * bw - 2 - xx;
                            float w = esp[dy + R] * esp[dx + R];
                            int ch = canal(xx, yy);
                            if (vez) {
                                float d = fl[xx] - li, z = d * d * tol;
                                w /= 1 + z * (1 + z);
                                b[ch] += w * fl[xx];
                            } else {
                                b[ch] += w;
                            }
                            a[ch] += w * fm[xx];
                        }
                    }
                    float r = std::max(a[0], 0.f) / b[0], g = std::max(a[1], 0.f) / b[1], z = std::max(a[2], 0.f) / b[2], l = (r + 2 * g + z) / 4 + 1e-9f;
                    r = std::max(r / l, .02f);
                    g = std::max(g / l, .02f);
                    z = std::max(z / l, .02f);
                    if (!vez) tr[i] = r, tb[i] = z;
                    int ch = canal(x, y);
                    float q = std::max(m[i], 0.f) / (ch == 0 ? r : ch == 1 ? g : z);
                    M[i] = q;
                    if (vez == 2) {
                        // Entre dos colores vivos la luz no se puede deducir así: ahí se interpola a la manera clásica.
                        float cambia = 0;
                        for (int dy = -3; dy <= 3; dy += 3)
                            for (int dx = -3; dx <= 3; dx += 3) {
                                size_t j = size_t(std::clamp(y + dy, 0, bh - 1)) * bw + std::clamp(x + dx, 0, bw - 1);
                                cambia = std::max(cambia, std::abs(tr[j] - tr[i]) + std::abs(tb[j] - tb[i]));
                            }
                        float w = std::max(suave(.16f, .40f, cambia), 1 - suave(.25f, .5f, std::min(tr[i], std::min(tb[i], (4 - tr[i] - tb[i]) / 2)))), k[3];
                        clasica(m, x, y, k);
                        B[0][i] = r * q + (k[0] - r * q) * w;
                        B[1][i] = g * q + (k[1] - g * q) * w;
                        B[2][i] = z * q + (k[2] - z * q) * w;
                    }
                }
            });
            L.swap(M);
        }
    }

    float varianzaBase(int ch, float v, float u, float w) const {
        float g = ganancia(ch, u, w) / c_.neutro[ch];
        float n = (ruidoS[ch] * std::max(v / g, 0.f) + ruidoO[ch]) * g * g;
        return c_.celda == 4 ? n / 16 : ch == 1 ? n * .7f : n * .6f;
    }

    /// Quita el grano de color y suaviza el de luz respetando los bordes, en tres tamaños.
    void limpiarBase() {
        const size_t N = size_t(bw) * bh;
        vector<float>&R = B[0], &G = B[1], &A = B[2];
        // Luz y dos diferencias de color.
        paralelo(c_.hilos, bh, [&](int y) {
            for (size_t i = size_t(y) * bw, f = i + bw; i < f; i++) {
                float r = R[i], g = G[i], b = A[i], l = (r + 2 * g + b) / 4;
                R[i] = r - l;
                A[i] = b - l;
                G[i] = l;
            }
        });
        vector<float> O[3];
        for (auto& o : O) o.resize(N);
        const float K[3] = {.375f, .25f, .0625f};
        for (int paso = 1, nivel = 0; nivel < 4; paso *= 2, nivel++) {
            paralelo(c_.hilos, bh, [&](int y) {
                for (int x = 0; x < bw; x++) {
                    size_t i = size_t(y) * bw + x;
                    float l = G[i], cr = R[i], cb = A[i], u = float(x) / bw, w = float(y) / bh;
                    float vg = varianzaBase(1, l, u, w), vr = varianzaBase(0, std::max(0.f, l + cr), u, w), vb = varianzaBase(2, std::max(0.f, l + cb), u, w);
                    float atenua = nivel == 0 ? 1 : nivel == 1 ? .35f : .15f;
                    float il = 1 / (2 * 3.2f * atenua * (vg * .4f + (vr + vb) * .1f) + 1e-12f), ic = 1 / (2 * 9 * (nivel ? .6f : 1.f) * (vr + vb + vg) + 1e-12f);
                    float ig = 1 / (2 * 16 * (vg + 1e-6f) + l * l * .01f);
                    float sl = 0, pl = 0, sr = 0, sb = 0, pc = 0;
                    for (int dy = -2; dy <= 2; dy++) {
                        int yy = std::clamp(y + dy * paso, 0, bh - 1);
                        for (int dx = -2; dx <= 2; dx++) {
                            size_t j = size_t(yy) * bw + std::clamp(x + dx * paso, 0, bw - 1);
                            float pe = K[std::abs(dx)] * K[std::abs(dy)], d = G[j] - l, er = R[j] - cr, eb = A[j] - cb;
                            float d2 = d * d;
                            float wl = pe / (1 + d2 * il * (1 + d2 * il));
                            float z = (er * er + eb * eb) * ic + d2 * ig, wc = pe / (1 + z * (1 + z));
                            sl += wl * G[j];
                            pl += wl;
                            sr += wc * R[j];
                            sb += wc * A[j];
                            pc += wc;
                        }
                    }
                    O[1][i] = nivel < 3 ? sl / pl : l;
                    O[0][i] = sr / pc;
                    O[2][i] = sb / pc;
                }
            });
            for (int q = 0; q < 3; q++) std::swap(B[q], O[q]);
        }
        paralelo(c_.hilos, bh, [&](int y) {
            for (size_t i = size_t(y) * bw, f = i + bw; i < f; i++) {
                float l = G[i], r = l + R[i], b = l + A[i];
                G[i] = std::max(0.f, 2 * l - (r + b) / 2);
                R[i] = std::max(0.f, r);
                A[i] = std::max(0.f, b);
            }
        });
    }

    /// Exposición general, aclarado suave de las sombras y curva final.
    void tono() {
        const int Z = 16;
        zw = bw / Z;
        zh = bh / Z;
        vector<float> l(size_t(zw) * zh);
        for (int y = 0; y < zh; y++)
            for (int x = 0; x < zw; x++) {
                float s = 0;
                for (int j = 0; j < Z; j += 2)
                    for (int i = 0; i < Z; i += 2) {
                        size_t q = size_t(y * Z + j) * bw + x * Z + i;
                        s += (B[0][q] + 2 * B[1][q] + B[2][q]) / 4;
                    }
                l[size_t(y) * zw + x] = s / (Z * Z / 4);
            }
        vector<float> o = l;
        std::sort(o.begin(), o.end());
        double lg = 0;
        for (float v : o) lg += std::log(std::max(v, 1e-5f));
        float media = float(std::exp(lg / o.size())), alto = o[size_t(o.size() * .99)];
        // Media a gris medio, sin quemar lo claro más allá de lo que la curva recupera.
        expo = std::clamp(std::min(.215f / media, 1.5f / std::max(alto, 1e-4f)), .7f, 60.f);
        if (c_.exposicion > 0) expo = c_.exposicion;
        r_.exposicion = expo;
        // Filtro guiado sobre el logaritmo: aclara zonas enteras sin halos en los bordes.
        for (float& v : l) v = std::log2(std::max(v * expo, 1e-3f) / .18f);
        auto caja = [&](const vector<float>& a) {
            const int R = 10;
            vector<double> s(size_t(zw + 1) * (zh + 1), 0);
            for (int y = 0; y < zh; y++)
                for (int x = 0; x < zw; x++)
                    s[size_t(y + 1) * (zw + 1) + x + 1] = a[size_t(y) * zw + x] + s[size_t(y) * (zw + 1) + x + 1] + s[size_t(y + 1) * (zw + 1) + x] - s[size_t(y) * (zw + 1) + x];
            vector<float> b(a.size());
            for (int y = 0; y < zh; y++)
                for (int x = 0; x < zw; x++) {
                    int a0 = std::max(0, x - R), a1 = std::min(zw, x + R + 1), b0 = std::max(0, y - R), b1 = std::min(zh, y + R + 1);
                    b[size_t(y) * zw + x] = float((s[size_t(b1) * (zw + 1) + a1] - s[size_t(b0) * (zw + 1) + a1] - s[size_t(b1) * (zw + 1) + a0] + s[size_t(b0) * (zw + 1) + a0]) / ((a1 - a0) * (b1 - b0)));
                }
            return b;
        };
        vector<float> c2(l.size());
        for (size_t i = 0; i < l.size(); i++) c2[i] = l[i] * l[i];
        vector<float> m = caja(l), m2 = caja(c2), a(l.size()), b(l.size());
        for (size_t i = 0; i < l.size(); i++) {
            float v = std::max(0.f, m2[i] - m[i] * m[i]);
            a[i] = v / (v + .5f);
            b[i] = m[i] * (1 - a[i]);
        }
        a = caja(a);
        b = caja(b);
        zona.resize(l.size());
        for (size_t i = 0; i < l.size(); i++) {
            float q = a[i] * l[i] + b[i];
            zona[i] = std::exp2(std::clamp(-q * .12f, -.35f, .5f));
        }
        curva.resize(NC + 1);
        for (int i = 0; i <= NC; i++) {
            float x = float(i) / NC;
            x = x * x * TOPE;
            // Calcada de la foto de 12.5 MP del propio teléfono: negros firmes, tonos medios intactos y hombro suave en lo claro.
            float h = x * (.45f + .55f * suave(.02f, .16f, x));
            if (h > .4f) h = .4f + .6f * (1 - std::exp(-(h - .4f) * 1.35f));
            float s = h <= .0031308f ? 12.92f * h : 1.055f * std::pow(h, 1 / 2.4f) - .055f;
            curva[i] = uint8_t(std::lrintf(std::clamp(s, 0.f, 1.f) * 255));
        }
    }

    std::string franjas(const vector<uint8_t>& cabecera, const std::function<bool(const uint8_t*, size_t)>& escribe) {
        CodificadorJpeg jpeg(W, H, c_.calidad);
        vector<uint8_t> ini = jpeg.inicio(cabecera);
        if (!escribe(ini.data(), ini.size())) return "no se pudo escribir el archivo";
        const int FM = W > 10000 ? 4 : 8, total = (jpeg.filas() + FM - 1) / FM;  // franjas de 64 o 128 px, según la memoria
        vector<vector<uint8_t>> listas(total);
        vector<char> hecha(total, 0);
        std::mutex cierre;
        std::condition_variable aviso;
        int escritas = 0;
        bool mal = false;
        paralelo(c_.hilos, total, [&](int f) {
            {
                // No adelantarse demasiado: lo revelado y no escrito ocupa memoria.
                std::unique_lock<std::mutex> u(cierre);
                aviso.wait(u, [&] { return mal || f < escritas + 3 * c_.hilos; });
                if (mal) return;
            }
            vector<uint8_t> s;
            franja(f * FM * 16, std::min(H, (f + 1) * FM * 16), jpeg, s);
            std::lock_guard<std::mutex> u(cierre);
            listas[f] = std::move(s);
            hecha[f] = 1;
            while (!mal && escritas < total && hecha[escritas]) {
                if (!escribe(listas[escritas].data(), listas[escritas].size())) mal = true;
                vector<uint8_t>().swap(listas[escritas]);
                escritas++;
            }
            aviso.notify_all();
        });
        return mal ? "no se pudo escribir el archivo (¿falta espacio?)" : "";
    }

    /// Base interpolada a tamaño completo para una fila.
    void baseFila(int y, float* r, float* g, float* b) const {
        float fy = std::clamp((y + .5f) / k - .5f, 0.f, float(bh - 1));
        int y0 = int(fy), y1 = std::min(y0 + 1, bh - 1);
        fy -= y0;
        float* s[3] = {r, g, b};
        for (int q = 0; q < 3; q++) {
            const float *a = &B[q][size_t(y0) * bw], *c = &B[q][size_t(y1) * bw];
            for (int x = 0; x < W; x++) {
                float fx = (x + .5f) / k - .5f;
                int x0 = fx < 0 ? 0 : std::min(int(fx), bw - 1), x1 = std::min(x0 + 1, bw - 1);
                fx = fx < 0 ? 0 : fx - x0;
                float u = a[x0] + (a[x1] - a[x0]) * fx, v = c[x0] + (c[x1] - c[x0]) * fx;
                s[q][x] = u + (v - u) * fy;
            }
        }
    }

    static constexpr int M = 20;

    /// Detalle fino de una franja, en proporción a la base. Con `muestras` no lo calcula: mide el grano de cada tamaño.
    void detalle(int y0, int y1, vector<float>* rgb, vector<float>& suma, vector<float>* muestras) const {
        const int h = y1 - y0 + 2 * M;
        const size_t N = size_t(W) * h;
        vector<float> d(N), p(N), v(N);
        for (int q = 0; q < 3; q++) rgb[q].resize(N);
        suma.assign(N, 0);
        vector<uint16_t> l(W + 4);
        vector<float> val(W), var(W);
        auto real = [&](int j) {
            int y = y0 - M + j;
            return y < 0 ? -y : y >= H ? 2 * H - 2 - y : y;
        };
        // Detalle: cuánto se aparta cada píxel de la base de su mismo color, en proporción.
        for (int j = 0; j < h; j++) {
            int y = real(j), cy = y / c_.celda & 1;
            size_t i = size_t(j) * W;
            baseFila(y, &rgb[0][i], &rgb[1][i], &rgb[2][i]);
            leer(y, l.data());
            fila(y, l.data(), val.data(), var.data());
            for (int x = 0; x < W; x++) {
                float b = rgb[canal(x / c_.celda & 1, cy)][i + x] + 2e-4f, e = 1 / b;
                float n = var[x] * e * e + 1e-8f;
                d[i + x] = std::clamp((val[x] - rgb[canal(x / c_.celda & 1, cy)][i + x]) * e, -1.f, 3.f);
                v[i + x] = n;
                // Un píxel lleno no aporta detalle fiable.
                p[i + x] = l[x] > 1000 ? 1e-3f / n : 1 / n;
            }
        }
        // Tres tamaños de detalle; en cada uno se conserva lo que sobresale del grano.
        vector<float> a(N), q(N), t(N), e(N), ruido(N);
        // Un punto que se sale de todos sus vecinos es grano o un píxel defectuoso, no detalle.
        t = d;
        for (int j = 1; j + 1 < h; j++)
            for (int x = 1; x + 1 < W; x++) {
                size_t i = size_t(j) * W + x;
                const float *o = &t[i - W - 1], *q1 = &t[i - 1], *u = &t[i + W - 1];
                float mn = std::min({o[0], o[1], o[2], q1[0], q1[2], u[0], u[1], u[2]}), mx = std::max({o[0], o[1], o[2], q1[0], q1[2], u[0], u[1], u[2]});
                d[i] = std::clamp(t[i], mn, mx);
            }
        for (size_t i = 0; i < N; i++) a[i] = d[i] * p[i], ruido[i] = p[i];
        const float K0 = .375f, K1 = .25f, K2 = .0625f, queda[3] = {.79f, .040f, .0074f}, fuerza[3] = {2.1f, 1.9f, 1.7f}, realce[3] = {1.15f, 1.3f, 1.12f};
        auto borroso = [&](const vector<float>& ent, vector<float>& sal, int ps) {
            for (int j = 0; j < h; j++) {
                const float* c = &ent[size_t(j) * W];
                float* o = &t[size_t(j) * W];
                for (int x = 0; x < W; x++) {
                    if (x >= 2 * ps && x < W - 2 * ps) {
                        o[x] = K0 * c[x] + K1 * (c[x - ps] + c[x + ps]) + K2 * (c[x - 2 * ps] + c[x + 2 * ps]);
                    } else {
                        auto z = [&](int w) { return c[w < 0 ? -w : w >= W ? 2 * W - 2 - w : w]; };
                        o[x] = K0 * c[x] + K1 * (z(x - ps) + z(x + ps)) + K2 * (z(x - 2 * ps) + z(x + 2 * ps));
                    }
                }
            }
            for (int j = 0; j < h; j++) {
                auto f = [&](int w) { return &t[size_t(w < 0 ? -w : w >= h ? 2 * h - 2 - w : w) * W]; };
                const float *c = f(j), *a1 = f(j - ps), *b1 = f(j + ps), *a2 = f(j - 2 * ps), *b2 = f(j + 2 * ps);
                float* o = &sal[size_t(j) * W];
                for (int x = 0; x < W; x++) o[x] = K0 * c[x] + K1 * (a1[x] + b1[x]) + K2 * (a2[x] + b2[x]);
            }
        };
        vector<float> x0 = d, na(N), np(N), m(N);
        for (int nivel = 0; nivel < 3; nivel++) {
            borroso(a, na, 1 << nivel);
            borroso(ruido, np, 1 << nivel);
            for (size_t i = 0; i < N; i++) m[i] = na[i] / (np[i] + 1e-9f);
            for (size_t i = 0; i < N; i++) {
                q[i] = x0[i] - m[i];
                e[i] = q[i] * q[i];
            }
            borroso(e, e, 1);
            if (nivel < 2) borroso(e, e, 2);
            if (muestras) {
                for (int y = M; y < h - M; y += 6)
                    for (int x = 16; x < W - 16; x += 29) {
                        size_t i = size_t(y) * W + x;
                        if (p[i] * v[i] > .5f) muestras[nivel].push_back(e[i] / (queda[nivel] * (nivel ? 1 / (np[i] + 1e-9f) : v[i])));
                    }
            }
            for (size_t i = 0; i < N; i++) {
                float s = queda[nivel] * fuerza[nivel] * nivelF[nivel] * (nivel ? 1 / (np[i] + 1e-9f) : v[i]);
                float w = std::max(0.f, e[i] - s) / (e[i] + 1e-9f);
                suma[i] += q[i] * w * realce[nivel];
            }
            x0 = m;
            a.swap(na);
            ruido.swap(np);
        }
    }

    /// El grano de este sensor no es parejo en todos los tamaños: se mide en las partes más lisas de la propia foto.
    void medirNiveles() {
        vector<float> todas[3];
        std::mutex u;
        const int F = 10, alto = std::min(48, H);
        paralelo(c_.hilos, F, [&](int q) {
            int y = std::min(H - alto, int(int64_t(H) * (2 * q + 1) / (2 * F)));
            vector<float> rgb[3], suma, mias[3];
            detalle(y, y + alto, rgb, suma, mias);
            std::lock_guard<std::mutex> c(u);
            for (int n = 0; n < 3; n++) todas[n].insert(todas[n].end(), mias[n].begin(), mias[n].end());
        });
        for (int n = 0; n < 3; n++) {
            auto& t = todas[n];
            if (t.size() < 200) continue;
            size_t k = t.size() / 4;
            std::nth_element(t.begin(), t.begin() + k, t.end());
            r_.niveles[n] = nivelF[n] = std::clamp(t[k] / (n < 2 ? .86f : .74f), .3f, n ? 12.f : 4.f);
        }
    }

    void franja(int y0, int y1, const CodificadorJpeg& jpeg, vector<uint8_t>& sale) const {
        vector<float> rgb[3], suma;
        detalle(y0, y1, rgb, suma, nullptr);
        const int ps = jpeg.bloques() * 16;
        vector<uint8_t> Y(size_t(ps) * 16), Cb(size_t(ps) * 4), Cr(size_t(ps) * 4);
        vector<float> cb(size_t(ps) / 2), cr(size_t(ps) / 2);
        const float* C = c_.color;
        for (int f = y0 / 16; f * 16 < y1; f++) {
            for (int j = 0; j < 16; j++) {
                int y = std::min(f * 16 + j, y1 - 1);
                size_t i = size_t(y - y0 + M) * W;
                uint8_t* oy = &Y[size_t(j) * ps];
                if (!(j & 1)) std::fill(cb.begin(), cb.end(), 0.f), std::fill(cr.begin(), cr.end(), 0.f);
                float zy = std::clamp((y + .5f) / (k * 16) - .5f, 0.f, float(zh - 1));
                int z0 = int(zy), z1 = std::min(z0 + 1, zh - 1);
                zy -= z0;
                for (int x = 0; x < ps; x++) {
                    size_t w = i + std::min(x, W - 1);
                    float zx = std::clamp((x + .5f) / (k * 16) - .5f, 0.f, float(zw - 1));
                    int a0 = int(zx), a1 = std::min(a0 + 1, zw - 1);
                    zx -= a0;
                    float z = (zona[size_t(z0) * zw + a0] * (1 - zx) + zona[size_t(z0) * zw + a1] * zx) * (1 - zy) + (zona[size_t(z1) * zw + a0] * (1 - zx) + zona[size_t(z1) * zw + a1] * zx) * zy;
                    float r = rgb[0][w], g = rgb[1][w], b = rgb[2][w];
                    // Lo que llegó al tope en algún color se lleva a blanco neutro, para que no quede rosado.
                    float mx = std::max(r, std::max(g, b)), ll = suave(.82f, 1.f, std::max(g, mx * std::min(c_.neutro[0], c_.neutro[2])));
                    r += (mx - r) * ll;
                    g += (mx - g) * ll;
                    b += (mx - b) * ll;
                    float s = expo * z * std::max(0.f, 1 + suma[w]);
                    r *= s;
                    g *= s;
                    b *= s;
                    float R = C[0] * r + C[1] * g + C[2] * b, G = C[3] * r + C[4] * g + C[5] * b, A = C[6] * r + C[7] * g + C[8] * b;
                    auto cv = [&](float n) { return float(curva[int(std::sqrt(std::clamp(n, 0.f, TOPE) / TOPE) * NC)]); };
                    R = cv(R);
                    G = cv(G);
                    A = cv(A);
                    float l8 = .299f * R + .587f * G + .114f * A;
                    oy[x] = uint8_t(std::clamp(l8 + .5f, 0.f, 255.f));
                    cb[x / 2] += (A - l8) * .564f / 4;
                    cr[x / 2] += (R - l8) * .713f / 4;
                }
                if (j & 1)
                    for (int x = 0; x < ps / 2; x++) {
                        Cb[size_t(j / 2) * (ps / 2) + x] = uint8_t(std::clamp(cb[x] * 1.2f + 128.5f, 0.f, 255.f));
                        Cr[size_t(j / 2) * (ps / 2) + x] = uint8_t(std::clamp(cr[x] * 1.2f + 128.5f, 0.f, 255.f));
                    }
            }
            jpeg.fila(f, Y.data(), Cb.data(), Cr.data(), ps, sale);
        }
    }
};
}  // namespace

std::string revelar(const Cruda& c, const std::vector<uint8_t>& cabecera, const std::function<bool(const uint8_t*, size_t)>& escribe, Resumen& r) {
    auto t = std::chrono::steady_clock::now();
    if (c.ancho < 64 || c.alto < 64 || c.ancho % 8 || c.alto % 4) return "tamaño de imagen no previsto";
    std::string e = Revelador(c, r).haz(cabecera, escribe);
    r.ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t).count();
    return e;
}
