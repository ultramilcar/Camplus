# Camplus

Cámara para Android. Esta primera versión es de prueba: muestra las opciones al frente y comprueba qué deja
usar el teléfono a las apps que no son del fabricante (12.5, 50 y 200 MP, RAW, ISO, velocidad y enfoque).

- Todo se guarda en **Descargas** con el nombre `Camplus_…`: la foto original, un recorte del centro sin reducir
  y un informe de texto.
- Las fotos JPEG llevan la marca de 300 PPI.
- **Prueba 200 MP** intenta activar la resolución completa del sensor con los modos internos de Xiaomi. El método se
  conoce por los apuntes públicos de [Rawr](https://github.com/CoconutOvO/rawr), [ProCam](https://github.com/Minher0/ProCam) y
  [opencamera-vayu-48MP](https://github.com/DestinyofYeet/opencamera-vayu-48MP).
- Usa Camera2 directamente, sin bibliotecas externas.

## Publicar una versión

Se cambia `version.properties` (`codigo` siempre sube) y se envía a `main`. GitHub construye, firma con el secreto
`FIRMA` y publica; la app la encuentra con el botón **Actualizar**. El secreto `FIRMA` no debe cambiar nunca: de él
sale la firma que permite instalar una versión encima de otra.
