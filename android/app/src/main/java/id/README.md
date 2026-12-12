# Emy Pos — aplikasi Android (POS + Listener GoPay Merchant)

Satu aplikasi, tanpa server. UI React yang sama dengan versi web dibungkus WebView; data disimpan di SQLite di HP;
listener notifikasi GoPay Merchant sudah menyatu di dalam app.

## Build APK
1. Push ke GitHub (branch `main`) → tab **Actions → Build Emy Pos → emypos-apk** → unduh `app-debug.apk`.
2. Install di HP kasir (izinkan "install dari sumber tidak dikenal").

Lokal: `npm install && npm run build`, salin `dist/` ke `android/app/src/main/assets/www/`, lalu `cd android && gradle assembleDebug`.

## Setup pertama (di HP kasir)
1. Buka Emy Pos → isi username + password (login pertama = membuat akun, minimal 6 karakter).
2. **Pengaturan → QRIS Toko**: unggah screenshot QRIS statis dari GoPay Merchant (atau scan pakai kamera).
3. **Pengaturan → Listener GoPay Merchant**: tekan *Aktifkan akses notifikasi*, nyalakan Emy Pos. Package default `com.gojek.gopaymerchant`
   (cek di Info Aplikasi bila beda). Tekan *Izinkan di latar belakang* supaya tidak dimatikan penghemat baterai.
4. Tambah produk (scan barcode → nama & foto terisi otomatis bila ditemukan).

## Bot Telegram (jalan di dalam app, tanpa server)
Pengaturan → Telegram Bot: isi **Bot token** (@BotFather) dan **Chat ID admin** (boleh beberapa, pisahkan koma; ID kamu bisa dilihat dengan /id ke bot).
Hanya Chat ID yang terdaftar yang boleh memakai perintah. HP harus online; muncul notifikasi kecil "Bot Telegram aktif". Matikan bot/server lain yang memakai token yang sama (konflik 409).
- `/hari` `/kemarin` `/minggu` `/bulan` — jumlah transaksi, omzet, laba (laba = penjualan − modal − diskon)
- `/stok` produk menipis · `/batas 5` ubah batas · `/cari kata` · notifikasi otomatis saat penjualan membuat stok ≤ batas
- `/tambah` (ditanya satu per satu) atau `/tambah Nama | harga | modal | stok | barcode | kategori`; kirim sebagai **caption foto** untuk menyertakan foto
- `/foto BARCODE` (caption pada foto) untuk menambah/ganti foto produk

## Alur pembayaran
- **QRIS GoPay**: QRIS statis diubah menjadi dinamis (tag 01 = 12, tag 54 = nominal, CRC16 dihitung ulang) → pelanggan scan → notifikasi
  "QRIS diterima" dibaca listener → transaksi lunas otomatis (nominal harus sama, transaksi maksimal 15 menit terakhir; bila ada beberapa
  dengan nominal sama, yang paling lama menunggu dilunasi lebih dulu).
- **Manual**: transfer/e-wallet lain. Cek sendiri uang masuk → tekan *Uang sudah diterima*. Stok baru berkurang saat itu.
- **Tunai**: langsung lunas.
Notifikasi Android bukan API resmi; untuk nominal besar tetap cek saldo di GoPay Merchant.

## Foto produk tanpa API
Pencarian membaca hasil Google Images / Pinterest (cadangan: Bing). Foto yang dipilih diunduh, dikecilkan, dan disimpan di HP.
Struktur halaman mereka bisa berubah sewaktu-waktu; bila gagal, tempel URL foto manual. Scan barcode memakai Google code scanner
(butuh Google Play Services); info produk dari Open Food Facts (gratis, tanpa key) bila tersedia.

## Struktur
- `client/` UI React (sama dengan web). `client/src/native.js` = jembatan ke Kotlin.
- `android/` app: `Api.kt` (pengganti server), `Db.kt` (SQLite), `Qris.kt`, `ImageSearch.kt`, `Payments.kt`, `GoPayNotificationService.kt`.
- `server/` = versi web lama (Express), tidak dipakai app; dibiarkan sebagai referensi/dev browser.

## Struk digital (v3.0)
Pengaturan → Info Toko & Struk. Struk dikirim ke Chat ID admin bot (otomatis saat lunas atau lewat tombol; kiriman ulang bertanda SALINAN).

## Layar pelanggan
1. Pasang APK yang sama di HP kedua, di layar login pilih Mode Layar Pelanggan.
2. Pasangkan kedua HP lewat Bluetooth Android.
3. Di HP kasir: Pengaturan → Layar Pelanggan → pilih HP tersebut. Keluar dari mode display: tombol ⚙ dua kali.

## Label produk
Pengaturan → Printer Label (TSPL atau ESC/POS), lalu halaman Produk → centang → Cetak label. Tanpa printer Bluetooth: tombol PDF.
Bot: /label nama-atau-barcode jumlah (maks 100).

## Backup & pulihkan (v3.1)
Pengaturan → Backup & Pulihkan, atau tombol 💾 di bot. File .zip (database + foto) dikirim ke Chat ID admin.
Setelah instal ulang: unduh file dari Telegram → di layar login tekan *Pulihkan dari file backup* → buat akun login seperti biasa.
Memulihkan menimpa seluruh data. File berisi token bot: jangan diteruskan.

## v3.2
- APK ditandatangani dengan `android/app/emypos.keystore`, jadi update bisa langsung menimpa. Simpan file ini; jaga repo tetap private.
- Pindah dari v3.1 atau lebih lama: backup dulu, uninstall sekali, instal v3.2, lalu pulihkan.
- Bot: stok menipis dikirim per produk beserta foto dan tombol isi stok.
