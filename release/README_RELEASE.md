# 🔐 Guía de Releases y Firma Consistente — Otter Local LLM (`v1.0.3-beta`)

Esta guía documenta cómo mantener **siempre la misma firma criptográfica** en todos los APKs/AABs de **Otter Local LLM** (`com.diero777.otterlocalllm`) sin exponer el keystore ni contraseñas en el repositorio.

> ⚠️ **Aviso de seguridad importante:** el antiguo keystore `my-upload-key.jks` y su contraseña estuvieron públicos en el historial de Git (tag `v1.0.2-beta` y anteriores). Fueron eliminados del historial mediante reescritura de Git y los tags fueron actualizados, pero **cualquier copia antigua (clones, forks, cachés de GitHub) debe considerarse comprometida**. **No reutilices esa clave ni su contraseña**: genera un keystore nuevo para las próximas releases y configura sus datos únicamente en GitHub Secrets.

---

## 1. Crear un Keystore Nuevo (solo una vez)

Genera el keystore en tu PC, **fuera del repositorio** (o en la raíz del repo, ya que `.gitignore` bloquea `*.jks` y `*.keystore`). Usa el alias fijo `upload` y contraseñas fuertes:

```bash
keytool -genkeypair -v \
  -keystore otter-release-key.jks \
  -storetype PKCS12 \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -alias upload \
  -dname "CN=Otter Local LLM, OU=Diero777, O=OtterStudio, C=US"
```

Guarda un respaldo seguro de `otter-release-key.jks` y de sus contraseñas. Si pierdes este archivo no podrás publicar actualizaciones que se instalen encima de la versión firmada con él.

Obtén la huella SHA-256 del certificado nuevo (la usarás como `RELEASE_CERT_SHA256`):

```bash
keytool -list -v -keystore otter-release-key.jks -alias upload
```

Copia la línea `SHA256:` y pásala a mayúsculas sin dos puntos ni espacios, por ejemplo `AB12CD34...`.

---

## 2. Convertir el Keystore a Base64

```bash
# Linux / Git Bash / WSL:
base64 -w0 otter-release-key.jks

# macOS:
base64 -i otter-release-key.jks | tr -d '\n'
```

Copia la cadena Base64 resultante en una sola línea (sin espacios ni saltos de línea).

---

## 3. Crear los Secrets en GitHub

En tu repositorio de GitHub ve a:
**Settings → Secrets and variables → Actions → New repository secret**

Crea estos secrets:

| Nombre del Secret | Valor |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | El texto Base64 de una sola línea generado en el paso 2 |
| `RELEASE_STORE_PASSWORD` | La contraseña del keystore (`storePassword`) |
| `RELEASE_KEY_PASSWORD` | La contraseña de la clave `upload` (`keyPassword`) |
| `RELEASE_CERT_SHA256` | (Opcional pero muy recomendado) Huella SHA-256 del certificado nuevo, en mayúsculas y sin `:` |

### Comportamiento del workflow `.github/workflows/android-release.yml`

- **Con los 3 Secrets de firma configurados:** decodifica el keystore en `$RUNNER_TEMP/otter-release-key.jks` y firma con él todos los APKs/AABs.
- **Si `RELEASE_CERT_SHA256` está configurado:** verifica con `apksigner verify --print-certs` que la huella del APK firmado coincide exactamente; si no coincide, el job **falla y no publica nada**.
- **Si faltan los Secrets de firma:** el workflow genera un keystore temporal con contraseña aleatoria para poder compilar y publicar, y muestra un aviso. Cada ejecución produce una firma distinta, así que para actualizar sin desinstalar hay que configurar los Secrets.

> **Seguridad:** nunca subas `*.jks`, `*.keystore` ni contraseñas al repositorio. `.gitignore` ya bloquea `*.jks`, `*.keystore`, `.env`, `*.apk` y `*.aab`. El workflow no contiene contraseñas ni huellas hardcodeadas.

---

## 4. Cómo Lanzar la Release `v1.0.3-beta`

### Opción A — Por Tag Git (recomendada)
```bash
git add .
git commit -m "release: v1.0.3-beta"
git push origin main
git tag v1.0.3-beta
git push origin v1.0.3-beta
```

### Opción B — Manual desde GitHub Actions
1. Ve a la pestaña **Actions** de tu repositorio.
2. Selecciona **Build & Publish Otter Local LLM Release (v1.0.3-beta)**.
3. Pulsa **Run workflow**, escribe `v1.0.3-beta` en `tag_name` y ejecuta.

> **Nota sobre pushes a `main`/`master`:** Hacer push normal a `main` solo compila, ejecuta pruebas unitarias y sube el APK/AAB como *Artifact* (sin crear releases duplicadas). Solo los tags `v*` o `workflow_dispatch` publican en **GitHub Releases**.

---

## 5. Artefactos Generados

Cada release adjunta (nombrados con el tag):
- `Otter-Local-LLM-<TAG>-release.apk`
- `Otter-Local-LLM-<TAG>-release.aab`

---

## 6. Cómo Verificar la Huella del APK en tu PC o Teléfono

### En PC (Android SDK `apksigner`):
```bash
apksigner verify --print-certs Otter-Local-LLM-v1.0.3-beta-release.apk
```
Comprueba que `Signer #1 certificate SHA-256 digest` coincida con el secret `RELEASE_CERT_SHA256` configurado (o, si aún no hay Secrets de firma, con la huella del certificado temporal que muestre el log del workflow).

### En PC (JDK `keytool` como alternativa):
```bash
keytool -printcert -jarfile Otter-Local-LLM-v1.0.3-beta-release.apk
```

### En Teléfono Android:
Puedes inspeccionar el APK descargado con herramientas como **AppVerifier** o **MT Manager** (propiedades de firma → SHA-256) y confirmar que coincide con la huella esperada.
