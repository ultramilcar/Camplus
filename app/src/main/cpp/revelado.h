// Revelado de Camplus: convierte la imagen cruda del sensor (RAW10) en un JPEG a color, por franjas y en paralelo.
#pragma once
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

struct Cruda {
    const uint8_t* datos = nullptr;
    size_t bytes = 0;
    int ancho = 0, alto = 0, paso = 0;
    int celda = 1;               // píxeles por lado que comparten color: 4 en 200 MP, 1 en 50 MP
    float negro = 64, blanco = 1023;
    float neutro[3] = {1, 1, 1}; // respuesta del sensor a un gris, por canal
    float ruidoS[3] = {0, 0, 0}, ruidoO[3] = {0, 0, 0};
    float color[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1}; // sensor balanceado -> sRGB lineal
    int mapaAncho = 0, mapaAlto = 0;
    std::vector<float> mapa;     // ganancia por viñeteo: R, G par, G impar, B
    float exposicion = 0;        // 0: automática
    int hilos = 4, calidad = 95;
};

struct Resumen {
    double exposicion = 0, vineta = 0, grano = 1, ms = 0;
    float niveles[3] = {1, 1, 1};
    bool sombreadoAplicado = false;
    std::vector<uint16_t> mini;  // media por color, sin corregir, para calibrar
    int miniAncho = 0, miniAlto = 0;
};

/// Escribe el JPEG con `escribe`. `cabecera` son los segmentos que siguen a SOI (EXIF con los PPI).
std::string revelar(const Cruda& c, const std::vector<uint8_t>& cabecera, const std::function<bool(const uint8_t*, size_t)>& escribe, Resumen& r);
