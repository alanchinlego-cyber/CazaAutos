# Caza Autos

App de Android que apunta la cámara a la calle y le pone a cada auto una etiqueta flotante con marca, modelo, años y precio aproximado en pesos. La etiqueta sigue al auto mientras se mueve.

## Cómo funciona

- **En tu teléfono, a 20-30 fps y sin internet:** un detector de vehículos (EfficientDet-Lite0 de Google MediaPipe) encuentra los autos y los sigue cuadro por cuadro. Las etiquetas se dibujan a 60 fps con predicción de movimiento, para que se deslicen sin brincos.
- **En internet, una vez por auto:** cuando aparece un auto nuevo, la app manda solo su recorte a Gemini, que contesta marca, modelo, años y precio de usado en México. Mientras espera, la etiqueta dice "Identificando…".

## Instalarla sin computadora (con GitHub, gratis)

1. Crea una cuenta en https://github.com (puede ser desde el celular).
2. Crea un repositorio nuevo (botón **+ → New repository**), ponle `CazaAutos` y déjalo **Public** o **Private**.
3. En el repositorio, toca **Add file → Upload files** y sube **todo el contenido** de esta carpeta, incluida la carpeta `.github` (en la computadora puedes arrastrar la carpeta completa; si tu celular no deja subir carpetas, usa una computadora prestada para este paso).
4. Ve a la pestaña **Actions**. Verás "Compilar APK" corriendo; tarda unos 5 a 8 minutos.
5. Cuando tenga palomita verde, ve a **Releases** (en la página principal del repositorio, a la derecha) y descarga **CazaAutos.apk** desde tu Motorola.
6. Ábrelo. Android te pedirá permitir "instalar apps desconocidas" para tu navegador: acepta. Si Play Protect avisa, toca **Instalar de todas formas** (la app es tuya, no viene de la Play Store).

## Instalarla con computadora (Android Studio)

1. Instala Android Studio: https://developer.android.com/studio
2. **File → Open** y elige esta carpeta. Espera a que termine de sincronizar.
3. Conecta tu Motorola por USB con la **depuración USB** activada (Ajustes → Acerca del teléfono → toca 7 veces "Número de compilación" → Opciones de desarrollador → Depuración USB).
4. Presiona ▶ (Run).

## La clave de Gemini (gratis)

La primera vez, la app te pide una clave:

1. Toca **Obtener clave gratis** (abre https://aistudio.google.com/apikey).
2. Entra con tu cuenta de Google y toca **Create API key**.
3. Copia la clave y pégala en la app. Listo.

Notas:
- El plan gratis tiene límite de solicitudes por minuto y por día. En ⚙ puedes ajustar cuántos autos identifica por minuto (12 por defecto). Si te pasas, la app espera 30 segundos sola.
- En el plan gratis, Google puede usar lo que le mandas para mejorar sus productos.
- Si Google retira el modelo configurado, la app busca otro modelo "flash" disponible en tu cuenta.

## Consejos

- Úsala de copiloto o pasajero, nunca manejando.
- Funciona mejor con buena luz y autos a menos de ~30 metros.
- Los precios son estimaciones de la IA, no un avalúo.
