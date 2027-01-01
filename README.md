# Galería Propia — versión fuente 0.3.0

Aplicación Android nativa original. QuickPic se utiliza únicamente como referencia funcional; no se clona su código ni su interfaz.

## Funciones incluidas
- Galería de fotografías consultada mediante MediaStore.
- Vista de álbumes/carpetas y entrada a cada álbum.
- Ordenación ascendente y descendente por fecha.
- Ajuste de densidad de cuadrícula mediante pellizco (2 a 7 columnas).
- Selección múltiple, información y compartir fotografías.
- Permisos iniciales de lectura para Android 13, 14 y 15.

## Pendiente
El acceso parcial de Android 14/15, optimización de miniaturas, visor avanzado, gestión de archivos, editor y organizador inteligente local requieren desarrollo y pruebas posteriores.

## Compilación
Android Gradle Plugin 8.9.2, compileSdk 35, minSdk 26. No se declara APK compilado ni probado hasta que GitHub Actions termine correctamente.


## Versión de pruebas 0.9.0

Rama de trabajo: `interfaz-gestos-videos`. Incluye visor con zoom por doble toque, desplazamiento y navegación lateral; catálogo de videos con apertura mediante reproductor externo; interfaz negro AMOLED con acento rojo.
La base estable 0.8.0 se conserva en `estable-0.8.0-recycler`.


OTG preview 0.18.0: native photo viewer integration and lower-impact asynchronous thumbnail loading.
