# Kasir Warung Android — project sumber

Project Android Studio yang membungkus aplikasi kasir HTML offline dan menyediakan jembatan Bluetooth native:

- Bluetooth Classic memakai RFCOMM/SPP standar (`00001101-0000-1000-8000-00805F9B34FB`). Printer harus sudah dipasangkan dari Setelan Bluetooth Android.
- Bluetooth BLE memakai pemindaian perangkat dan UUID service/characteristic yang dapat diisi saat menghubungkan. Nilai awal FFE0/FFE1 hanya nilai umum, bukan jaminan cocok untuk semua printer.
- Data struk dikirim sebagai ESC/POS; layout teks disiapkan untuk kertas 58 mm.
- Data kasir tetap disimpan di localStorage WebView dan tidak memerlukan internet.

## Membuat APK

1. Buka folder `kasir-warung-android` lewat Android Studio (versi yang mendukung Android Gradle Plugin 8.7.3).
2. Pastikan Android SDK Platform 35 terpasang, lalu tunggu Gradle Sync.
3. Pilih **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. APK debug akan muncul di `app/build/outputs/apk/debug/app-debug.apk`.

## Cara menyambungkan printer

**Classic:** pasangkan printer terlebih dahulu lewat Setelan HP > Bluetooth. Buka struk > Hubungkan Printer > ketik `CLASSIC` > pilih nama printer.

**BLE:** buka struk > Hubungkan Printer > ketik `BLE` > pilih perangkat yang ditemukan > masukkan UUID service dan characteristic tulis. UUID FFE0/FFE1 yang terisi otomatis hanyalah tebakan awal yang sering dipakai sebagian printer murah; bila gagal, perlu UUID dari manual/aplikasi vendor atau hasil pemeriksaan printer.

## Catatan kompatibilitas dan pengujian

Ini adalah project sumber, belum APK terkompilasi. Lingkungan kerja saat dibuat tidak memiliki Android SDK/Gradle sehingga APK tidak bisa dibangun dan diuji di sini. Koneksi BLE generik tidak dapat dijamin untuk semua printer: beberapa perangkat memakai UUID/protokol khusus, pairing vendor, atau format ESC/POS yang berbeda. Uji cetak kecil terlebih dahulu sebelum dipakai transaksi sungguhan.
