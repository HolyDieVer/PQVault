# PQVault

[English](README.md) · [Українська](README.uk.md) · [Español](README.es.md) · [中文](README.zh.md)

Prototipo de gestor de contraseñas sin conexión para Android, con una interfaz
Kotlin/Jetpack Compose y un núcleo criptográfico en Rust conectado mediante JNI.

**Prototipo sin auditoría. Solo para datos de prueba sintéticos. No almacenes
contraseñas reales hasta que se realice una auditoría de seguridad independiente.**

## Versión actual

Android **0.6.4-biometric-fix-prototype**, `versionCode=11`. Android 26 o superior;
arm64-v8a, armeabi-v7a, x86 y x86_64 (APK universal y APK por ABI);
SDK de compilación y de destino 35. Las compilaciones de distribución usan R8
y reducción de recursos.

Esta compilación de desarrollo corrige la validación de la política de claves
biométricas, añade diagnósticos seguros de la etapa del fallo y mensajes más
breves, y elimina el flujo separado de exportación de copias de seguridad.
Copia un archivo `.pqv` guardado con un gestor de archivos y ábrelo mediante
**Відкрити файл** («Abrir archivo»). La recuperación tras un fallo al guardar
sigue disponible.

La aplicación permite:

- Crear y abrir archivos `.pqv` cifrados mediante Android Storage Access
  Framework (SAF), además de abrir la bóveda anterior en el almacenamiento
  privado de la aplicación.
- Desbloquear con contraseña maestra, buscar, consultar, añadir, editar y
  eliminar entradas, usar grupos por categorías, iconos vectoriales sin
  conexión y temas claro y oscuro.
- Bloquear automáticamente en segundo plano: 30 segundos de forma
  predeterminada, configurable entre 0 y 300; 0 bloquea de inmediato.
  El bloqueo manual es inmediato.
- Mostrar contraseñas temporalmente y copiar contraseñas ocultas con una
  indicación de contenido sensible en el portapapeles y un intento de borrado
  a los 30 segundos, sin garantía de éxito.
- Generar contraseñas de forma nativa, verificar los archivos cifrados al
  guardar y recuperar datos tras un fallo al guardar.

La interfaz de la aplicación está en ucraniano. No hay cuentas, conexiones de
red obligatorias ni servicio en la nube. El código de desarrollo añade
desbloqueo biométrico opcional en Android 30 o superior; aún no se ha confirmado
su funcionamiento con Keystore en dispositivos reales. La aplicación no tiene
el permiso INTERNET. Un proveedor SAF elegido por el usuario puede almacenar
documentos de forma remota.

## Protección local y claves de sesión

La protección local de `.pqv` usa **Argon2id → KEK → DEK aleatoria → AES-256-GCM**.
El coste predeterminado de la KDF es de 64 MiB, 3 iteraciones y 1 vía de
paralelismo. El análisis de archivos y los costes de la KDF tienen límites;
ambas capas de cabecera, incluida la longitud de la carga útil, se autentican.
El formato local **v1 usa KEM=0 y signature=0**.

Una sesión Rust desbloqueada conserva el modelo descifrado y una KEK de trabajo,
junto con su sal y el contexto de la KDF. Ya no conserva una copia permanente
de la contraseña maestra. Cada guardado genera una DEK temporal nueva y nonces
nuevos, y reconstruye ambas capas de AAD. Los guardados de sesión conservan la
sal y los parámetros KDF originales. Abrir una bóveda antigua no la reescribe
ni la migra automáticamente.

La KEK sigue siendo un secreto sensible, equivalente a la contraseña en su
contexto. Eliminar la contraseña almacenada no protege la memoria desbloqueada
frente a un sistema operativo comprometido o un atacante con acceso root.
El borrado de búferes se realiza en la medida de lo posible; pueden persistir
cadenas de la plataforma, datos del método de entrada (IME) y copias temporales.
Se ha eliminado el aprovisionamiento auxiliar de Keystore que no se utilizaba.
La vía biométrica separada usa un espacio local cifrado para la KEK con una
nueva clave de Keystore que exige autenticación biométrica fuerte en cada uso.
Cada registro o reconfiguración requiere una nueva verificación de la
contraseña maestra; añadir datos biométricos invalida la clave anterior.
Este espacio se excluye de las exportaciones portátiles y de las copias de
seguridad de Android. Consulta el [formato biométrico](docs/BIOMETRIC_FORMAT.md)
y las [comprobaciones manuales en dispositivos](docs/BIOMETRIC_DEVICE_CHECKS.md).
Esta política aún necesita confirmación en dispositivos reales.

## Copias de seguridad y pérdida del teléfono

Completa **Зберегти** («Guardar») y después copia el archivo `.pqv` seleccionado
con un gestor de archivos a una ubicación independiente. Los cambios sin
guardar del editor no se incluyen en el archivo guardado. La aplicación no
tiene un botón ni un selector separado de copias de seguridad, ni conserva una
instantánea para ese fin. Si falla un guardado, siguen disponibles los archivos
temporales cifrados de la versión pendiente y anterior, así como la exportación
de una copia de recuperación. La recuperación requiere un destino separado y
vacío, y una verificación mediante lectura posterior; conserva la copia
pendiente de recuperación original. Los archivos restaurados siguen siendo
candidatos hasta superar las comprobaciones de contraseña, AEAD y modelo;
el archivo actual no se sobrescribe. SAF no garantiza escrituras atómicas ni
cancelación en todos los proveedores; una escritura ya iniciada puede terminar
después del bloqueo.

**Una copia de seguridad solo en el mismo teléfono no protege frente a la
pérdida de ese teléfono.** Conserva una copia independiente del archivo y su
contraseña maestra. Abre el archivo en otro dispositivo compatible mediante
**Відкрити файл** («Abrir archivo»). No se necesita el Keystore del teléfono
anterior. Actualmente no se puede recuperar una contraseña maestra olvidada.
Una instantánea antigua sigue necesitando la contraseña utilizada al crearla,
aunque después cambie la contraseña de la bóveda activa.

## Alcance poscuántico

Las bibliotecas Rust/JNI implementan las versiones finales de **ML-KEM-768**
y **ML-DSA-65** para transferir bóvedas a un destinatario. Se han comprobado
135 casos independientes de los vectores finales de NIST. Esto no constituye
una certificación FIPS ni una auditoría independiente.

No hay un flujo completo de gestión de identidades y claves ni de uso
compartido accesible al usuario. ML-KEM no forma parte del formato local `.pqv`
protegido con contraseña, y no se afirma que toda la aplicación tenga
protección poscuántica.

Las copias de seguridad personales con claves del propietario son **solo una
propuesta**: [especificación de copias de seguridad PQC personales](docs/PERSONAL_PQC_BACKUP_SPEC.md).
Incluye copias independientes de claves privadas y restauración tras perder
el teléfono; este APK no implementa un nuevo formato de archivo ni una forma
de omitir la contraseña maestra.

## Compilación y pruebas

El entorno de desarrollo es Arch Linux ARM dentro de Oma Launcher mediante
proot, sin systemd, Docker ni configuración de kernel/binfmt. Los scripts de
compilación usan Clang nativo para ARM con el sysroot oficial del Android NDK
y herramientas QEMU aisladas cuando es necesario; no sustituyen las bibliotecas
del sistema ARM por binarios x86.

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

Prepara las herramientas con las versiones fijadas como se describe en
[Desarrollo](docs/DEVELOPMENT.md).
Salida de distribución: `android/app/build/outputs/apk/release/app-universal-release.apk`,
además de `app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk` en el mismo directorio.
Salida universal de depuración: `android/app/build/outputs/apk/debug/app-universal-debug.apk`.
Compilaciones publicadas: [GitHub Releases](https://github.com/HolyDieVer/PQVault/releases).

La verificación de desarrollo de 0.6.4 cubre 77 pruebas Rust, pruebas básicas
JVM/JNI ejecutadas en el equipo de desarrollo y 89 escenarios JVM únicos en cada
classpath de depuración y distribución. Cada APK de distribución optimizado
conserva 15 firmas/exportaciones JNI, 15 rutas explícitas de borrado de arrays
de bytes, todas las comprobaciones esperadas de ABI y alineación ELF, la
factoría de ViewModel y el aviso ISC exacto; las cinco variantes DEX dañadas
se rechazan. Lint de depuración y distribución no presenta errores.

**Las pruebas de instrumentación de Android solo se han compilado. No se han
ejecutado en un dispositivo, y el APK optimizado tampoco se ha ejecutado en un
dispositivo.** Las comprobaciones de archivos de clase JVM y las comprobaciones
estáticas DEX no equivalen a ejecutar en un dispositivo ni demuestran el borrado
físico. Evidencia de versiones anteriores:
[informe de 0.6.3](docs/APK_0.6.3_VERIFICATION.md).
Evidencia de la corrección actual:
[informe de correcciones biométricas](docs/BIOMETRIC_BUGFIX_VERIFICATION.md).

## Repositorio

La [revisión local de SonarQube](docs/LOCAL_SONAR_REVIEW.md) registra correcciones
del código, hallazgos revisados explícitamente y límites comprobados, sin
análisis en la nube. El [flujo en la nube](docs/SONARQUBE.md) está configurado;
el análisis registrado de la rama principal aún corresponde a una revisión
anterior. Estas correcciones biométricas y de Sonar necesitan un nuevo análisis
del commit corregido publicado. No se importan informes de cobertura;
superar el control de calidad no es una auditoría de seguridad. Consulta la
[verificación actual](docs/BIOMETRIC_VERIFICATION.md).

| Directorio | Propósito |
|---|---|
| `crates/pqvault-core` | Entradas, categorías, CRUD y generación de contraseñas |
| `crates/pqvault-crypto` | Argon2id, AES-256-GCM y gestión de la propiedad de claves secretas |
| `crates/pqvault-format` | Formato local v1 autenticado con límites de tamaño y coste |
| `crates/pqvault-pqc` | Transferencia a destinatarios mediante ML-KEM/ML-DSA |
| `crates/pqvault-kdbx` | Migración con informes explícitos de compatibilidad y pérdidas |
| `crates/pqvault-ffi` | Sesiones nativas y frontera JNI |
| `android` | Aplicación Kotlin, Jetpack Compose y Material 3 |
| `scripts`, `tests`, `docs` | Compilación/verificación, datos sintéticos de prueba y especificaciones |

Las dependencias tienen versiones fijadas: Rust 1.94.0; Gradle 8.11.1;
AGP 8.9.2; Kotlin 2.1.20; SDK 35/NDK r27d; `argon2` 0.5.3,
`aes-gcm` 0.10.3, `ml-kem` 0.3.4, `ml-dsa` 0.1.2, `hkdf` 0.12.4,
`sha2` 0.10.9, `zeroize` 1.8.2, `keepass` 0.18.5. Los archivos de bloqueo y los
metadatos de verificación se mantienen bajo control de versiones. No se afirma
que los APK sean reproducibles bit a bit. Los APK actuales del prototipo usan
una firma de desarrollo; no se publican las claves privadas de firma ni las
bóvedas locales. La versión 0.6.3 usa la misma firma de desarrollo que la 0.6.2
de GitHub, lo que permite actualizar directamente desde esa compilación.
Difiere del APK 0.6.1 anterior, compilado en el teléfono. Android no permite
actualizar directamente entre esos certificados. Antes de cambiar de
compilación, conserva una copia cifrada externa verificada y su contraseña
maestra; desinstalar elimina los datos de bóveda y recuperación del
almacenamiento privado de la aplicación.

## Documentación y límites

- [Arquitectura](docs/ARCHITECTURE.md), [modelo de amenazas](docs/THREAT_MODEL.md),
  [especificación criptográfica](docs/CRYPTO_SPEC.md).
- [Almacenamiento de archivos y recuperación](docs/FILE_STORAGE.md),
  [diseño de la clave de trabajo](docs/LOCAL_BACKUP_AND_KEYS.md).
- [Bloqueo automático](docs/AUTO_LOCK.md), [herramientas de contraseñas](docs/PASSWORD_TOOLS.md),
  [licencias de iconos](docs/ICON_LICENSES.md), [R8](docs/R8.md).
- [Movimiento de la interfaz](docs/UI_MOTION.md): animaciones incluidas desde
  0.6.3 y sus restricciones de seguridad.
- [Compatibilidad KDBX](docs/KDBX_COMPATIBILITY.md),
  [dependencias y vectores PQC](docs/PQC_DEPENDENCIES.md).
- [Explicación de seguridad](docs/HOW_IT_WORKS_AND_SECURITY_RU.md).

No hay protección frente a la sustitución por una bóveda auténtica más antigua.
Los fallos de proveedores, la suspensión del proceso, los teclados o servicios
de accesibilidad maliciosos y el compromiso del sistema operativo o el acceso
root siguen siendo limitaciones importantes. No se han implementado el
autorrelleno, la sincronización, el KEM híbrido ni SLH-DSA. El registro y la
invalidación biométricos, así como la ejecución del APK optimizado, requieren
validación en dispositivos; las comprobaciones de código y compilación se
documentan en el [informe de verificación biométrica](docs/BIOMETRIC_VERIFICATION.md).

Licencia: [MIT](LICENSE). Los avisos sobre iconos y marcas se documentan por separado.
