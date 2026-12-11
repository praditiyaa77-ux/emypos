# EmyPOS — Full-stack Point of Sale

EmyPOS adalah POS single-store berbasis React, Express, dan SQLite. Pembayaran: tunai, manual, dan GoPay Merchant melalui Android Notification Listener (aplikasi pendamping). Tidak ada integrasi Emy Cash/gateway.

## Menjalankan
```bash
cp .env.example .env
npm install
```
Isi `JWT_SECRET`, `ADMIN_PASSWORD`, `GOPAY_DEVICE_TOKEN`, `GOPAY_MERCHANT_PACKAGE`, dan konfigurasi Telegram bila diperlukan. Buat token dengan `openssl rand -hex 32`, lalu masukkan nilai yang sama ke aplikasi Android. `GOPAY_MERCHANT_PACKAGE` harus sama persis dengan package name aplikasi merchant yang terpasang; jangan menebaknya.
```bash
npm run dev
```
Production: `npm run build && npm start`.

## GoPay Merchant notification listener
Browser tidak bisa membaca notifikasi Android. Build dan install aplikasi pendamping dari `android/` (workflow GitHub Actions menghasilkan APK). Di Android:
1. Buka EmyPOS GoPay Listener.
2. Masukkan URL server HTTPS EmyPOS, device token yang sama dengan `GOPAY_DEVICE_TOKEN`, dan package name resmi GoPay Merchant yang terpasang di perangkat.
3. Simpan konfigurasi, lalu aktifkan Notification Access melalui tombol yang tersedia di aplikasi.
4. Pastikan notifikasi transaksi GoPay Merchant aktif di Android.

Server hanya menerima notifikasi dari package name yang secara eksplisit diizinkan melalui `GOPAY_MERCHANT_PACKAGE`. Listener hanya meneruskan notifikasi yang tampak seperti pembayaran berhasil dan nominal berformat Rupiah. Data notifikasi disimpan untuk audit.

### Cara pencocokan
- Hanya transaksi `gopay` yang masih pending dan dibuat dalam 15 menit terakhir yang dipertimbangkan.
- Nominal notifikasi harus sama persis dengan total transaksi.
- Harus ada tepat satu transaksi yang cocok; jika tidak, transaksi tidak otomatis dilunasi.
- Event duplikat diabaikan. Pembaruan stok dilakukan idempoten.
- Untuk hasil ambigu/tidak terbaca, gunakan verifikasi manual setelah memeriksa aplikasi merchant.

Notifikasi Android bukan API pembayaran resmi dan dapat gagal/terlambat/berubah format. Untuk pembukuan bernilai tinggi, verifikasi akhir tetap dilakukan di aplikasi GoPay Merchant. Jangan menganggap screenshot atau teks notifikasi yang dikirim pengguna sebagai bukti yang cukup.

## Telegram
```env
TELEGRAM_BOT_TOKEN=
TELEGRAM_CHAT_ID=
TELEGRAM_POLLING=true
```

## Foto produk
Google Custom Search opsional:
```env
GOOGLE_CSE_API_KEY=
GOOGLE_CSE_ID=
```

## GitHub Actions
Push ke `main`, lalu buka Actions → Build EmyPOS. Artifact `emypos-build` berisi source dan build web; artifact `emypos-android` berisi APK debug untuk dipasang dan diuji. Atur `.env` hanya di server, jangan commit rahasia.

## Keamanan
- Wajib HTTPS untuk server yang menerima event dari Android.
- Gunakan device token acak panjang dan rahasiakan.
- Masukkan hanya package name GoPay Merchant resmi yang sudah diverifikasi dari App Info Android.
- Notification Access memberi aplikasi pendamping kemampuan membaca notifikasi; gunakan hanya pada perangkat sendiri dan jangan bagikan token.
- Backup SQLite berkala. Gunakan akun admin yang kuat.
