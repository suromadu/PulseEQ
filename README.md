# PulseEQ — Pemutar Musik Android + Equalizer 5-Band

Aplikasi pemutar musik lokal Android (Kotlin + Material 3) lengkap dengan pemutaran latar belakang (*foreground service*), kontrol notifikasi/lockscreen, filter folder, pencarian cepat, **Equalizer 5-Band**, **Bass Boost**, **Virtualizer / 3D**, dan **Preamp / Loudness**.

## Cara Build Menjadi `.apk` Lewat GitHub Actions (Tanpa PC / Android Studio)
1. Buat repositori baru di https://github.com/new (mode *Public* atau *Private*).
2. Ekstrak file ZIP ini, lalu unggah **seluruh isi** (termasuk `.github`, `app`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`) langsung ke **root** repositori GitHub.
   - Jika upload lewat browser HP menyembunyikan folder `.github`, buat manual via **Add file → Create new file**, beri nama `.github/workflows/build.yml`, lalu tempel isi workflow-nya.
3. Buka tab **Actions** → workflow **Build PulseEQ APK** berjalan otomatis (atau klik **Run workflow**).
4. Setelah selesai (centang hijau, ±2–4 menit), unduh artifact **`PulseEQ-MusicPlayer-APK`**.
5. Ekstrak ZIP artifact tersebut, lalu instal `app-debug.apk`.
