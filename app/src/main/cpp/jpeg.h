// Codificador JPEG básico (4:2:0) que escribe cada fila de bloques por separado, para repartirla entre hilos.
#pragma once
#include <cstdint>
#include <vector>

class CodificadorJpeg {
public:
    CodificadorJpeg(int ancho, int alto, int calidad);
    /// SOI + cabecera propia + tablas. Las filas van después, en orden.
    std::vector<uint8_t> inicio(const std::vector<uint8_t>& cabecera) const;
    /// Una fila de bloques de 16 px. y: 16 filas de `paso`; cb y cr: 8 filas de `paso / 2`.
    void fila(int n, const uint8_t* y, const uint8_t* cb, const uint8_t* cr, int paso, std::vector<uint8_t>& sale) const;
    int bloques() const { return (ancho_ + 15) / 16; }
    int filas() const { return (alto_ + 15) / 16; }

private:
    int ancho_, alto_;
    uint8_t q_[2][64];
    float escala_[2][64];
    uint16_t dcC_[2][12], acC_[2][256];
    uint8_t dcL_[2][12], acL_[2][256];
};
