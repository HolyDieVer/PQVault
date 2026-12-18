# PQVault

[English](README.md) · [Українська](README.uk.md) · [Español](README.es.md) · [中文](README.zh.md)

Prototipo de gestor de contraseñas Android sin conexión: interfaz Kotlin/Jetpack
Compose y núcleo Rust mediante JNI. La interfaz está en ucraniano.

**Sin auditoría independiente. Solo datos sintéticos. No almacenes contraseñas
reales antes de una auditoría de seguridad independiente.**

## Versión actual

Android **0.7.0-pqc-prototype**, `versionCode=12`, Android 26+, SDK 35 de compilación
y destino. APK universal y por arm64-v8a, armeabi-v7a, x86, x86_64, con R8 y
reducción de recursos. Crear/abrir/guardar la bóveda principal exige PQC local v2.

Hay archivos SAF `.pqv`, apertura explícita de archivos privados, búsqueda, CRUD
de entradas/grupos, iconos sin conexión, temas, revelado temporal, portapapeles
sensible, generador nativo y guardados cifrados verificados con recuperación.
Bloqueo en segundo plano:30 segundos, configurable 0–300; bloqueo manual inmediato.
Sin cuentas, nube obligatoria ni permiso INTERNET; el proveedor SAF elegido puede
ser remoto. Esta versión no ofrece desbloqueo biométrico de la bóveda principal.

## Protección PQC local obligatoria

Cada guardado `.pqv` v2 usa **ML-KEM-768 + AES-256-GCM** y un sobre de clave firmado
con **ML-DSA-65**. AES cifra todos los datos del modelo; ML-KEM protege una DEK
aleatoria nueva. Cada guardado renueva DEK, nonces e identificador de generación.
El contexto autenticado vincula el sobre con cabecera y ciphertext. Versiones o
suites desconocidas, alteraciones, claves erróneas/ausentes y el antiguo formato
de desarrollo v1 se rechazan. No hay lector v1, migración, acceso solo mediante
contraseña ni fallback criptográfico.

Las claves privadas están fuera de `.pqv`, en un paquete cifrado separado de
**320 bytes**, bajo `noBackupFilesDir/pqc/`. La contraseña maestra protege ese
paquete mediante Argon2id → KEK → DEK aleatoria → AES-256-GCM; parámetros64MiB/3/1.
Crear exige una segunda entrada nueva de la contraseña y persistencia atómica
verificada del paquete. Kotlin recibe ciphertext, huellas públicas y handles
opacos; Rust posee semillas/claves privadas. Las huellas de un archivo no fiable
solo ayudan a buscar un paquete; no establecen confianza en una identidad.

La sesión abierta conserva el modelo descifrado y claves del propietario, sin
copia permanente de la contraseña maestra. Bloquear invalida operaciones y cierra
handles de claves/bóveda. Los secretos permanecen durante la espera de bloqueo
en segundo plano. El borrado en Rust/JVM/IME/SO y copias temporales es best-effort.

## Copias y pérdida de claves

Completa **Зберегти** («Guardar») y copia `.pqv` con un gestor de archivos. La
copia conserva el sobre v2 y se abre con **la misma clave privada local
correspondiente** y la contraseña del paquete. No contiene semillas, acceso DEK
solo por contraseña ni una capa v1 intermedia. La recuperación también contiene
ciphertext v2 sin claves. No hay botón separado de exportación ordinaria; el
archivo no incluye cambios sin guardar del editor.

**Perder el paquete local o el teléfono, o borrar los datos de la aplicación,
puede hacer inaccesibles todas las copias. El archivo `.pqv` y la contraseña
maestra por sí solos no recuperan las claves privadas.** No hay exportación/
importación de claves, recuperación de claves perdidas, escrow ni migración.
Trasladar el archivo a otro dispositivo no traslada la clave correspondiente.

Los fallos al guardar conservan recovery pending/previous cifrado. Se exporta a
un destino separado y vacío, con lectura de verificación y conservación de la
copia pending original. Un candidato solo se activa tras validar paquete/claves,
firma, AEAD y modelo. SAF no garantiza escritura atómica/cancelación/CAS; una
escritura ya iniciada puede terminar con ciphertext después del bloqueo.

## Alcance de seguridad

Un `.pqv` robado por sí solo necesita la clave privada ML-KEM que falta en el
archivo. Si también se roba el paquete, una contraseña maestra débil admite
ataques offline. KDBX con keyfile separado ofrece un factor adicional análogo;
no se afirma superioridad general. KEM estático no ofrece forward secrecy; una
copia antigua auténtica admite rollback y el identificador no lo impide. SO/root
y memoria abierta siguen fuera de esta protección. Bibliotecas/composición sin
auditar; vectores NIST finales no equivalen a validación de un módulo FIPS.

La transferencia Rust/JNI es una API sin interfaz de identidades, revocación o
intercambio. KEM híbrido, SLH-DSA, Autofill y sincronización no están implementados.
La [propuesta anterior de archivo personal](docs/PERSONAL_PQC_BACKUP_SPEC.md) es
histórica: se reutilizó el diseño del paquete, no su flujo de recuperación.

## Compilación y verificación

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

[Desarrollo](docs/DEVELOPMENT.md): Arch Linux ARM/Oma Launcher/proot sin systemd,
Docker/binfmt; Clang ARM nativo, sysroot NDK oficial y QEMU aislado sin sustituir
bibliotecas ARM. El JNI optimizado del host se selecciona solo para pruebas JVM;
son el mismo código, parámetros criptográficos y API de producción.
Release: `android/app/build/outputs/apk/release/app-universal-release.apk` y
`app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk`; debug:
`android/app/build/outputs/apk/debug/app-universal-debug.apk`.

[Comandos reales, recuentos, hashes y límites](docs/PQC_V2_VERIFICATION.md).
**La instrumentación solo se compiló; ni ella ni el APK optimizado se ejecutaron
en un dispositivo.** No hubo instalación automática. La aceptación en dispositivos
y revisión independiente de framing/JNI/almacenamiento/composición siguen pendientes
antes de usar datos reales.

Versiones fijadas: Rust 1.94.0, Gradle 8.11.1, AGP 8.9.2, Kotlin 2.1.20,
SDK 35/NDK r27d; argon2 0.5.3, aes-gcm 0.10.3, ml-kem 0.3.4, ml-dsa 0.1.2,
hkdf 0.12.4, sha2 0.10.9, zeroize 1.8.2, keepass 0.18.5. Lockfiles/checksums
versionados; no se afirma reproducibilidad APK bit a bit. Firma de desarrollo,
no clave de producción; certificados distintos no permiten actualización directa.
Desinstalar pierde claves privadas/recovery.

[Criptografía](docs/CRYPTO_SPEC.md) · [v2](docs/LOCAL_PQC_V2_SPEC.md) ·
[Amenazas](docs/THREAT_MODEL.md) · [Archivos/recovery](docs/FILE_STORAGE.md) ·
[Bloqueo](docs/AUTO_LOCK.md) · [Contraseñas](docs/PASSWORD_TOOLS.md) ·
[Dependencias/vectores PQC](docs/PQC_DEPENDENCIES.md) · [KDBX](docs/KDBX_COMPATIBILITY.md).
Los informes históricos se conservan por separado.
[GitHub Releases](https://github.com/HolyDieVer/PQVault/releases). Licencia [MIT](LICENSE);
avisos de iconos/marcas por separado.
