# PROGRESS
- v2.0.0: app Android all-in-one (WebView + SQLite lokal + listener GoPay terintegrasi), QRIS statis→dinamis, logo Emy Pos,
  pencarian foto Google/Pinterest tanpa API, scan barcode, alur manual diperjelas.
- Belum diuji di perangkat nyata (kode ditulis tanpa akses Android SDK). Build #1 di GitHub Actions perlu diperiksa.
- v2.1.0: bot Telegram dua arah di dalam app (BotService, long polling): /hari /kemarin /minggu /bulan (transaksi, omzet, laba), /stok, /cari, /batas, /tambah (wizard atau satu baris, + foto), /foto; notifikasi stok menipis setelah penjualan; beberapa admin (Chat ID dipisah koma). DB v2: kolom cost di transaction_items. Belum dikompilasi/diuji (tanpa Android SDK).
- v3.0.0: struk digital ke admin Telegram, layar pelanggan Bluetooth, cetak label (TSPL/ESC-POS/PDF), /label. DB v3 (cash_received, receipt_sent_at). Unit test formatter dan label. Belum dikompilasi/diuji di perangkat.
- v3.1.0: backup/pulihkan database via Telegram, bot bertombol. Belum dikompilasi/diuji.
- v3.2.0: kunci tanda tangan tetap (update tanpa uninstall), stok menipis berfoto + tombol isi stok, tombol tetap di chat bot. Belum dikompilasi/diuji.
