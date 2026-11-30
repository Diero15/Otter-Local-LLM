# 🔐 Guía de Releases y Firma Consistente — Otter Local LLM (`v1.0.2-beta`)

Esta guía documenta cómo mantener **siempre la misma firma criptográfica** en todos los APKs/AABs de **Otter Local LLM** (`com.diero777.otterlocalllm`) sin exponer el archivo `.jks` ni contraseñas en el repositorio.

---

## 1. Identidad del Certificado Oficial (NO cambiar)

- **Alias:** `upload`
- **Application ID:** `com.diero777.otterlocalllm`
- **Huella SHA-256 oficial:**
  ```text
  E9:7F:2A:39:16:1E:05:C7:BB:0B:1F:65:D6:6A:A9:5D:09:3C:AD:9C:29:92:C2:AE:68:9F:31:CE:AC:61:7E:82
  ```

El workflow `.github/workflows/android-release.yml` **fallará automáticamente** si faltan los secrets o si el APK compilado no coincide exactamente con esta huella SHA-256 (no existe fallback que genere claves nuevas).

---

## 2. Convertir tu Keystore a Base64

En tu computadora (donde guardas tu respaldo privado de `my-upload-key.jks`), ejecuta:

```bash
# Linux / Git Bash / WSL:
base64 -w0 my-upload-key.jks

# macOS:
base64 -i my-upload-key.jks | tr -d '\n'
```

Copia la cadena Base64 resultante en una sola línea (sin espacios ni saltos de línea).

---

## 3. Crear los 3 Secrets en GitHub

En tu repositorio de GitHub ve a:
**Settings → Secrets and variables → Actions → New repository secret**

Crea exactamente estos 3 secrets:

| Nombre del Secret | Valor |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | El texto Base64 de una sola línea generado en el paso 2 |
| `RELEASE_STORE_PASSWORD` | La contraseña del keystore (`storePassword` de `my-upload-key.jks`) |
| `RELEASE_KEY_PASSWORD` | La contraseña de la clave `upload` (`keyPassword` de `my-upload-key.jks`) |

> **Seguridad:** Verifica que `my-upload-key.jks` NO esté en el repositorio. El archivo `.gitignore` ya bloquea `*.jks`, `*.keystore` y `app/src/main/assets/pyodide/`. Si alguna vez estuvo en Git, ejecútalo en tu repo local:
> ```bash
> git rm --cached my-upload-key.jks
> git commit -m "chore: remove keystore from version control"
> ```

---

## 4. Cómo Lanzar la Release `v1.0.2-beta`

### Opción A — Por Tag Git (recomendada)
```bash
git add .
git commit -m "release: v1.0.2-beta (Pyodide real, CodeBundler, anti-bucles y RAM dinámica)"
git push origin main
git tag v1.0.2-beta
git push origin v1.0.2-beta
# (o: git push --tags)
```

### Opción B — Manual desde GitHub Actions
1. Ve a la pestaña **Actions** de tu repositorio.
2. Selecciona **Build & Publish Otter Local LLM Release (v1.0.2-beta)**.
3. Pulsa **Run workflow**, escribe `v1.0.2-beta` en `tag_name` y ejecuta.

> **Nota sobre pushes a `main`/`master`:** Hacer push normal a `main` solo compila, ejecuta pruebas unitarias y sube el APK/AAB como *Artifact* (sin crear releases duplicadas). Solo los tags `v*` o `workflow_dispatch` publican en **GitHub Releases**.

---

## 5. Artefactos Generados

Cada release adjunta exactamente dos archivos limpios (con Pyodide v0.27.7 offline ya empaquetado en `assets/pyodide/`):
- `Otter-Local-LLM-v1.0.2-beta-release.apk`
- `Otter-Local-LLM-v1.0.2-beta-release.aab`

---

## 6. Cómo Verificar la Huella del APK en tu PC o Teléfono

### En PC (Android SDK `apksigner`):
```bash
apksigner verify --print-certs Otter-Local-LLM-v1.0.2-beta-release.apk
```
Comprueba que `Signer #1 certificate SHA-256 digest` sea:
```text
e97f2a39161e05c7bb0b1f65d66aa95d093cad9c2992c2ae689f31ceac617e82
```

### En PC (JDK `keytool` como alternativa):
```bash
keytool -printcert -jarfile Otter-Local-LLM-v1.0.2-beta-release.apk
```

### En Teléfono Android:
Puedes inspeccionar el APK descargado con herramientas como **AppVerifier** o **MT Manager** (propiedades de firma → SHA-256) y confirmar que coincide con `E9:7F:2A:39:...61:7E:82`.
