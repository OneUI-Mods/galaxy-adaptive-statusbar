# Galaxy Adaptive Bar

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · **Español**

Galaxy Adaptive Bar es un módulo de Vector que alterna el texto y los iconos de la barra de estado de los dispositivos Galaxy entre blanco y negro según el fondo para mantenerlos legibles.

Las pantallas de ajustes conservan todas las funciones existentes con un diseño y esquema de color Material 3 uniforme. En Android 16 o posterior, los ajustes se organizan en cuatro pestañas: **Colores**, **Pantalla y movimiento**, **Estado** y **Acerca de**.

**Desactiva “Activar Galaxy Adaptive Bar” en la parte superior de cualquier pestaña para restaurar la barra de estado original.** Tus ajustes se conservan; vuelve a activarlo para seguir editando **Colores** y **Pantalla y movimiento**.

## Requisitos

Requiere Android 15 (`minSdk 35`) o posterior y tiene como objetivo Android 17 (`targetSdk 37`). Necesitas un dispositivo Galaxy de 64 bits con root (`arm64-v8a`) y una versión de Vector compatible con libxposed API 102.

| Sistema | Funciones disponibles |
| --- | --- |
| Android 15 / One UI 7 | Corrección de iconos de notificación. Tres pestañas: Colores, Estado y Acerca de. |
| Android 16 / One UI 8 | Colores adaptativos, corrección de iconos de notificación, control del porcentaje de batería y seguimiento de animaciones de Inicio de One UI |
| Android 17 / One UI 9 | Todas las funciones de Android 16, además de visibilidad durante la animación de carga, desplazamiento por indicadores de cámara/micrófono y espaciado de velocidad de red |

## Instalación y actualizaciones

1. Instala el APK de lanzamiento firmado desde [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) o [GitHub Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases). Al actualizar sobre la versión anterior se conservan los ajustes.
2. Activa el módulo en Vector y selecciona SystemUI e Inicio de One UI (en One UI 7, solo SystemUI).
3. Tras instalar o actualizar, abre la app una vez y recarga las apps seleccionadas. Puedes usar [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) para SystemUI. Es posible que debas desbloquear el teléfono después.
4. Activa el interruptor principal sobre las pestañas. Los cambios habituales se aplican sin recargar.

Si alguna función deja de responder tras actualizar el sistema o una app objetivo, abre Galaxy Adaptive Bar, espera a que termine la preparación y vuelve a abrir la app afectada. No requiere otras apps de OneUI Mods.

## Colores

En One UI 7 puedes elegir aquí entre **Letras del nombre de la app** o **Icono monocromo** para reparar iconos de notificación. En Android 16 o posterior, esta opción está en **Pantalla y movimiento**.

En Android 16 o posterior, toca la vista previa para abrir fondos de prueba (blanco, negro, dividido o a rayas) y comprobar el reloj y los iconos reales.

- **Por carácter** (predeterminado): cada carácter de la fecha y hora se adapta al fondo detrás de él.
- **Por parte**: asigna un color a la fecha y otro a la hora; si el formato no tiene un separador reconocible, usa un solo color.
- **Automático**: cambia a color por carácter solo donde mejora la legibilidad y vuelve a un color por parte cuando el fondo se estabiliza.

En **Elementos para colorear**, selecciona de forma independiente fecha y hora, iconos de notificación, iconos de red/estado y batería con porcentaje. El punto de notificaciones adicionales sigue la opción de iconos de notificación. El porcentaje y el símbolo de carga se adaptan tanto al fondo como al relleno de la batería para mejorar el contraste.

Abre **Ajustes avanzados** para cambiar duración del fundido, frecuencia máxima de actualización, análisis de fondo y reducción de parpadeo (los valores actuales siguen visibles al cerrar la sección). La opción experimental de 30 Hz aumenta la carga y el consumo. Al apagar o bloquear la pantalla se pausa el muestreo, evitando IPC innecesario en reposo y el reprocesado de fotogramas sin cambios. En fondos estáticos, ahorro de energía o contenido protegido, el intervalo de captura se amplía progresivamente (hasta 2 segundos) para ahorrar batería.

## Pantalla y movimiento

### Batería

Puedes activar el modo solo icono por separado para la barra de estado y el panel rápido. **Si quieres ver solo el icono en la barra de estado y el porcentaje al desplegar el panel, selecciona únicamente “Barra de estado”.**

- **Barra de estado**: pantalla de inicio, apps y pantalla de bloqueo.
- **Panel rápido**: encabezados del panel rápido y del panel de notificaciones.

Donde esté activo el modo solo icono, los símbolos de carga y ahorro aparecen centrados en la batería y el número permanece oculto incluso durante la animación inicial de carga.

En Android 17, **Mostrar la barra de estado durante la animación de carga** viene activado de forma predeterminada: el reloj y las notificaciones siguen visibles mientras los iconos cercanos acompañan la expansión y contracción de la batería.

### Animaciones y seguimiento

La barra de estado sigue a Inicio de One UI al abrir o cerrar apps, entrar en Recientes, revertir un gesto o aplicar ajustes de Home Up.

En Android 17 en vertical, puedes desplazar los iconos de la derecha para los indicadores de cámara y micrófono y agrandar ligeramente el punto verde. Si desactivas el retorno automático al diseño original con poco espacio, los iconos pueden solaparse.

### Iconos y velocidad de red

Elige cómo reparar iconos de notificación. En Android 17, al seleccionar **Iconos de red y estado** en **Colores**, también puedes ajustar el espaciado entre el número y la unidad de velocidad de red o restablecer el estándar.

## Estado y solución de problemas

Comprueba el estado del módulo y el acceso root en **Estado**, y abre **Estado detallado** para seleccionar y copiar el informe. En Android 16+, **Herramientas de desarrollo y prueba** permite abrir fondos de prueba o alternar el reloj entre blanco y negro. Las imágenes de fondo solo se guardan si activas **Guardar registros de diagnóstico e imagen de fondo**.

### Protección contra fallos

CrashGuard excluye los bloqueos ANR en segundo plano del conteo de fallos y restablece automáticamente la protección al detectar una actualización del módulo o de una app objetivo.

Si el interruptor principal muestra una advertencia de protección contra fallos, corrige la causa y restablece en **Estado → Protección contra fallos** (recargar requiere root). Si el restablecimiento queda pendiente, reinicia el dispositivo y vuelve a activar el interruptor. Para desactivarlo por completo, desactívalo en Vector y recarga los objetivos.

### Compatibilidad y ligereza

Para adaptarse a distintas versiones de SystemUI e Inicio de One UI, el módulo usa DexKit para localizar clases y métodos dinámicamente junto con la librería común `xposed-runtime-kit` para protección contra fallos y desoptimización. Se desvincula al instante de procesos auxiliares fuera de alcance.

El APK de lanzamiento solo incluye `arm64-v8a`, utiliza R8 para reducir código y recursos, conserva únicamente los 10 idiomas compatibles y excluye metadatos innecesarios para mantener bajos el tamaño del APK y el uso de memoria DEX.

## Acerca de

### Ajustes de la app

- **Idioma de la app**: puede seguir el idioma del sistema o elegir cualquiera de los 10 idiomas compatibles.
- **Tema**: Automático, Claro u Oscuro.
- **Material You**: activado por defecto en dispositivos compatibles para aplicar colores dinámicos del fondo de pantalla; si se desactiva, usa el tema azul estándar.
- **Iniciar automáticamente al encender el dispositivo**: activado por defecto para preparar los ajustes tras el primer desbloqueo; si se desactiva, los ajustes se aplican igualmente al abrir una app compatible.

### Licencias

Abre **Acerca de → Licencias** para ver a pantalla completa la [licencia MIT](../LICENSE) de la app y las bibliotecas de código abierto, buscar por nombre, ID, licencia o versión y copiar los textos.

## Idiomas compatibles

La interfaz de la app y las pantallas de ajustes son compatibles con 10 idiomas:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Puedes cambiar el idioma directamente desde el selector interno en **Acerca de → Idioma de la app** y también mediante los ajustes de idioma por aplicación de Android 13+ (**Ajustes → Aplicaciones → Galaxy Adaptive Bar → Idioma**).

## Limitaciones y soporte

Funciona mejor en una sola pantalla en vertical. En horizontal, pantalla dividida, DeX y algunos efectos de Home Up el comportamiento puede variar. Las pantallas protegidas o fondos no analizables usan los colores originales.

Informa problemas en [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues) indicando modelo de dispositivo, versiones de OS y apps, y pasos para reproducirlo.

Galaxy Adaptive Bar no es una aplicación oficial de Samsung.

[Catálogo de apps de OneUI Mods](https://github.com/OneUI-Mods)

## Apoya el desarrollo

Si este proyecto te resulta útil, puedes apoyar mi trabajo a través de [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Apoya el desarrollo](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
