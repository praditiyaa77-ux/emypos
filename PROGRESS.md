# PROGRESS
- v2.0.0: app Android all-in-one (WebView + SQLite lokal + listener GoPay terintegrasi), QRIS statis→dinamis, logo Emy Pos,
  pencarian foto Google/Pinterest tanpa API, scan barcode, alur manual diperjelas.
- Belum diuji di perangkat nyata (kode ditulis tanpa akses Android SDK). Build #1 di GitHub Actions perlu diperiksa.
- v2.1.0: bot Telegram dua arah di dalam app (BotService, long polling): /hari /kemarin /minggu /bulan (transaksi, omzet, laba), /stok, /cari, /batas, /tambah (wizard atau satu baris, + foto), /foto; notifikasi stok menipis setelah penjualan; beberapa admin (Chat ID dipisah koma). DB v2: kolom cost di transaction_items. Belum dikompilasi/diuji (tanpa Android SDK).
