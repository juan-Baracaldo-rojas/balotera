# Balotera de Bingo
1. Abre esta carpeta en Android Studio y espera la sincronización (necesita internet esta vez).
2. Conecta el Edge 60 Fusion con depuración USB y pulsa Run. Para un APK: Build > Build APK(s).

## Protocolo para la app Tarjetones
WebSocket `ws://IP:8765/bingo`, JSON con campo `tipo`.
Tarjetón envía:
- `unirse` {codigo, nombre, dispositivo}
- `elegir_tarjetas` {cantidad: 1-3}
- `bingo` {carton: 25 números por filas, centro 0}
La Balotera envía: aceptado, rechazado, tarjetas, estado, ronda_iniciada, balota, ganador, ronda_anulada, mesa_cerrada.
