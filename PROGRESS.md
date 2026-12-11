# PROGRESS

## Terbaru (build #27 -> perbaikan)
- Diimplementasikan: JVM target 17 (Java + Kotlin) lolos; fix `sbn` tidak ada di scope `postEvent` (GoPayNotificationService.kt, kini `postedAt` dikirim sebagai parameter); gradle.properties: Kotlin in-process; workflow web tanpa `cache: npm`.
- Arsitektur: Express + SQLite + Telegram bot (server/), React + Vite (client/), Android listener GoPay (android/, Kotlin, Gradle 8.9, AGP 8.7.3, Kotlin 2.0.21), build via GitHub Actions (job web + android).
- Bug tertunda: belum ada `package-lock.json` (opsional, lalu aktifkan lagi cache npm + `npm ci`); verifikasi build #28.
- Langkah berikutnya: commit perubahan, jalankan build, lanjut fase berikutnya setelah konfirmasi Kitsune.
