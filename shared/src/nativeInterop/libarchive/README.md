# libarchive (solo lettura RAR)

Serve a una cosa sola: aprire i documenti caricati come **RAR** (RAR4 e RAR5).
Zip, tar e gzip li legge il codice Kotlin di `shared/.../archive`, senza C.

## Da dove viene

- libarchive **3.8.11**, licenza BSD 2 clausole (vedi `COPYING`).
- `libarchive-3.8.11.tar.xz` dalle release GitHub di libarchive,
  SHA-256 `a3dc0872b1b39da34dc18ef1b944f0f11ffd37425d70ae04be679279f1cf43d2`,
  firma GPG verificata (chiave `C040B508D63D2B36`, Martin Matuska).

## Cosa c'e'

- `libarchive/`: **solo** i sorgenti che servono a leggere RAR da un file,
  copiati senza modifiche. Niente scrittura, niente altri formati, niente
  dipendenze esterne a parte zlib (per il CRC32), che c'e' gia' su iOS e
  nell'NDK.
- `android/android_lf.h`: da `contrib/android`, file grandi su Android a 32 bit.
- `mensa_config.h`: la configurazione scritta a mano al posto di `configure`,
  valida per Android (bionic) e per iOS.
- `mensa_archive.h` / `mensa_archive.c`: l'unica interfaccia che il resto
  dell'app vede (aprire, scorrere le voci, leggere, chiudere). Tiene i nomi in
  UTF-8 impostando il locale solo sul thread che legge.

## Come si compila

- **Android**: CMake via AGP (`shared/src/androidMain/cpp/CMakeLists.txt`), in
  `libmensaarchive.so` insieme al ponte JNI.
- **iOS**: il task Gradle `buildMensaArchive<Target>` compila con il clang di
  Xcode una libreria statica per target, che cinterop porta dentro
  `Shared.framework`. Su watchOS i RAR non sono supportati.

## Aggiornare

1. Scaricare e verificare la nuova release (hash e firma).
2. Ricopiare gli stessi file `.c` e gli header che includono
   (`clang -MM` sui `.c` elencati in `MENSA_ARCHIVE_SOURCES` nel
   `CMakeLists.txt` di Android e in `shared/build.gradle.kts`).
3. Aggiornare versione e hash qui sopra.
