# Báscula → Garmin

App Android que lee las básculas **Silvercrest SBF76 / SBF77** (perfil Bluetooth estándar, como la Beurer BF950) y **SBF75** (Sanitas SBF70) por Bluetooth, sin HealthForYou, y sube cada pesada a **Garmin Connect → Peso y composición corporal**, igual que una Index S2.

## Instalar

Descarga `BasculaGarmin.apk` de la última versión en **Releases** e instálala. Si Android lo pide, permite instalar apps desconocidas desde el navegador o desde Archivos. Las versiones nuevas se instalan encima sin perder nada.

## Primera vez

1. **Ajustes → Iniciar sesión en Garmin.** Se abre la página oficial de Garmin; entras con tu cuenta y el código 2FA. La contraseña no se guarda en la app.
   - Si el login no avanza, pulsa abajo «Probar el modo Android». Si tampoco, usa «Importar sesión del PC» y pega el `garmin_tokens.json` de `C:\Users\<tú>\.garminconnect\`.
2. **Ajustes → Tu perfil:** altura, fecha de nacimiento, sexo y actividad. Solo hacen falta si vas a crear un usuario nuevo en la báscula.
3. Desempareja la báscula de HealthForYou, o cierra esa app, para que no se adelante.
4. Pulsa **Pesarme**, pisa la báscula y elige tu usuario. Si ya tenías uno de HealthForYou, puedes usar ese.

Desde ahí: pulsas **Pesarme**, te pesas y la pesada sube sola a Garmin.

## Cómo funciona

- Báscula: protocolo Beurer/Sanitas (servicio BLE 0xFFE0), sacado de [openScale](https://github.com/oliexdev/openScale) (GPL-3.0). Recupera también las pesadas guardadas en la memoria de la báscula.
- Garmin: el mismo camino que [python-garminconnect](https://github.com/cyberjunky/python-garminconnect). El ticket de SSO se canjea por un token DI y se sube un FIT de báscula a `upload-service`. El FIT es idéntico byte a byte al de esa librería; hay un test que lo comprueba.
- Las APK las compila GitHub Actions en cada push.

No es oficial: ni Garmin ni Lidl tienen nada que ver.
