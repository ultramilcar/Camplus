# Camplus

Cámara para Android, hecha para el sensor de 200 MP del Redmi Note 15 Pro+ 5G.

- **12.5, 50 y 200 MP**, RAW, ISO, velocidad y enfoque, con las opciones al frente.
- Los 50 y 200 MP usan el modo interno de la cámara de Xiaomi, que entrega la imagen cruda del sensor. Camplus la revela
  (`app/src/main/cpp`): iguala los píxeles que comparten microlente, corrige el viñeteo, separa luz y color, quita el grano
  midiéndolo en la propia foto y escribe el JPEG por franjas, sin cargar la foto entera en memoria.
- Todo se guarda en **Descargas** con la marca de 300 PPI.

La manera de pedir ese modo se conoce por los apuntes públicos de [Rawr](https://github.com/CoconutOvO/rawr),
[ProCam](https://github.com/Minher0/ProCam) y
[opencamera-vayu-48MP](https://github.com/DestinyofYeet/opencamera-vayu-48MP). El código de Camplus es propio.

## Publicar una versión

Se cambia `version.properties` (`codigo` siempre sube) y se envía a `main`. GitHub construye, firma con el secreto
`FIRMA` y publica; la app la encuentra con el botón **Actualizar**. El secreto `FIRMA` no debe cambiar nunca: de él
sale la firma que permite instalar una versión encima de otra.
