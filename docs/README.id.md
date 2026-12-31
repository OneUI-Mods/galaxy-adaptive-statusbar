# Galaxy Adaptive Bar

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · **Bahasa Indonesia** · [Türkçe](README.tr.md) · [Español](README.es.md)

Galaxy Adaptive Bar adalah modul Vector yang mengubah warna teks dan ikon bilah status Galaxy antara hitam dan putih sesuai latar belakang agar tetap mudah dibaca.

Layar pengaturan mempertahankan seluruh fitur sebelumnya dengan tata letak dan warna Material 3 yang seragam. Di Android 16 ke atas, pengaturan dibagi menjadi empat tab: **Warna**, **Tampilan & gerakan**, **Status**, dan **Tentang**.

**Matikan “Aktifkan Galaxy Adaptive Bar” di bagian atas tab mana pun untuk mengembalikan bilah status bawaan.** Pilihan Anda tetap tersimpan dan dapat diedit kembali saat diaktifkan lagi.

## Persyaratan

Memerlukan Android 15 (`minSdk 35`) atau lebih baru dengan target Android 17 (`targetSdk 37`). Dibutuhkan perangkat Galaxy 64-bit ber-root (`arm64-v8a`) serta Vector yang mendukung libxposed API 102.

| Sistem | Fitur yang tersedia |
| --- | --- |
| Android 15 / One UI 7 | Perbaikan ikon notifikasi. Tersedia tiga tab: Warna, Status, dan Tentang. |
| Android 16 / One UI 8 | Warna adaptif, perbaikan ikon notifikasi, kontrol persentase baterai, dan dukungan animasi One UI Home |
| Android 17 / One UI 9 | Semua fitur Android 16, ditambah tampilan saat animasi pengisian daya, pergeseran indikator kamera/mikrofon, serta jarak baris kecepatan jaringan |

## Instalasi dan pembaruan

1. Instal APK rilis bertanda tangan dari [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) atau [GitHub Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases). Pembaruan di atas versi lama tetap mempertahankan pengaturan.
2. Aktifkan modul di Vector lalu pilih SystemUI dan One UI Home (di One UI 7 cukup pilih SystemUI).
3. Setelah instalasi atau pembaruan, buka aplikasi sekali lalu muat ulang target terpilih. Anda bisa menggunakan [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) untuk SystemUI. Anda mungkin perlu membuka kunci layar setelahnya.
4. Aktifkan sakelar utama di atas tab. Perubahan pengaturan biasa berlaku tanpa perlu muat ulang.

Jika fitur berhenti bekerja setelah pembaruan OS atau aplikasi target, buka Galaxy Adaptive Bar, tunggu persiapan selesai, lalu buka kembali aplikasi terkait. Tidak diperlukan aplikasi OneUI Mods lainnya.

## Warna

Di One UI 7, pilih metode perbaikan ikon notifikasi (**Huruf nama aplikasi** atau **Ikon monokrom**) di tab ini. Di Android 16 ke atas, opsi ini berada di **Tampilan & gerakan**.

Di Android 16 ke atas, ketuk pratinjau untuk membuka latar uji (putih, hitam, terbagi, atau bergaris) guna melihat jam dan ikon secara langsung.

- **Per karakter** (default): setiap karakter tanggal dan waktu menyesuaikan warna latar di belakangnya.
- **Per bagian**: tanggal dan waktu masing-masing memakai satu warna; jika format tidak memiliki pemisah jelas, seluruh tampilan memakai satu warna.
- **Otomatis**: beralih ke pewarnaan per karakter hanya saat meningkatkan keterbacaan, lalu kembali per bagian ketika latar stabil.

Pada **Item yang diwarnai**, pilih secara terpisah tanggal dan waktu, ikon notifikasi, ikon jaringan/status, serta baterai dan persentase. Titik luapan notifikasi mengikuti pengaturan ikon notifikasi. Angka persentase dan ikon pengisian daya menyesuaikan latar sekaligus isian baterai agar kontras lebih jelas.

Buka **Pengaturan lanjutan** untuk mengatur durasi pudar, laju pembaruan maksimum, analisis latar, dan pengurangan kedipan (nilai aktif tetap terlihat saat ditutup). Opsi eksperimental 30 Hz meningkatkan beban dan konsumsi daya. Pengambilan latar dijeda saat layar mati atau terkunci sehingga mengurangi IPC tidak perlu saat diam dan pemrosesan ulang bingkai yang tidak berubah. Pada latar statis, mode hemat daya, atau konten terlindungi, interval pengambilan ditingkatkan bertahap (hingga 2 detik) untuk menghemat baterai.

## Tampilan & gerakan

### Baterai

Mode hanya ikon dapat diatur terpisah untuk bilah status dan panel cepat. **Untuk menampilkan ikon saja di bilah status dan melihat angka saat menarik panel, pilih “Bilah status” saja.**

- **Bilah status**: layar utama, aplikasi, dan layar kunci.
- **Panel cepat**: bagian atas panel cepat dan panel notifikasi.

Di area mode hanya ikon, simbol pengisian dan hemat daya tampil di tengah baterai, dan persentase tetap disembunyikan termasuk saat animasi mulai mengisi daya.

Di Android 17, **Tampilkan bilah status saat animasi pengisian** aktif secara default sehingga jam dan notifikasi tetap terlihat sementara ikon di sekitarnya bergeser mengikuti baterai.

### Animasi dan pergerakan

Bilah status mengikuti One UI Home saat membuka/menutup aplikasi, masuk ke Terbaru, membatalkan gestur, maupun penyesuaian Home Up.

Di Android 17 mode potret, Anda dapat menggeser ikon kanan untuk memberi ruang bagi indikator kamera dan mikrofon serta sedikit memperbesar titik hijau. Menonaktifkan kembali otomatis ke tata letak bawaan saat ruang sempit dapat menyebabkan tumpang tindih.

### Ikon dan kecepatan jaringan

Pilih cara memperbaiki ikon notifikasi. Di Android 17, aktifkan **Ikon jaringan dan status** di **Warna** untuk menyesuaikan jarak baris angka dan satuan kecepatan jaringan, atau kembalikan ke jarak standar.

## Status dan pemecahan masalah

Periksa status modul dan akses root di **Status**, lalu buka **Status terperinci** untuk menyalin laporan. Di Android 16+, **Alat pengembang & pengujian** menyediakan latar uji dan pergantian hitam/putih pada jam. Gambar latar hanya disimpan bila **Simpan log diagnostik dan gambar latar** aktif.

### Perlindungan crash

CrashGuard tidak menghitung ANR latar belakang sebagai crash dan otomatis mengatur ulang perlindungan saat modul atau aplikasi target diperbarui.

Jika sakelar utama nonaktif karena peringatan perlindungan crash, atasi penyebabnya lalu reset di **Status → Perlindungan crash** (muat ulang memerlukan root). Jika reset tertunda, mulai ulang ponsel lalu aktifkan kembali sakelar utama. Untuk menonaktifkan sepenuhnya, matikan di Vector dan muat ulang target.

### Kompatibilitas dan efisiensi

Untuk menangani perbedaan versi SystemUI dan One UI Home, modul menggunakan DexKit untuk mendeteksi kelas dan metode secara dinamis bersama `xposed-runtime-kit` untuk perlindungan crash dan deoptimisasi. Proses bantu di luar target segera dilepaskan.

APK rilis hanya mendukung `arm64-v8a`, memakai R8 untuk mengecilkan kode dan sumber daya, menyertakan sumber daya untuk 10 bahasa yang didukung saja, serta membuang metadata yang tidak diperlukan agar ukuran APK dan memori DEX tetap hemat.

## Tentang

### Pengaturan aplikasi

- **Bahasa aplikasi**: mengikuti sistem atau pilih salah satu dari 10 bahasa yang didukung.
- **Tema**: Otomatis, Terang, atau Gelap.
- **Material You**: aktif secara default pada perangkat yang mendukung untuk menerapkan warna dinamis dari wallpaper; saat nonaktif memakai tema biru standar.
- **Mulai otomatis saat perangkat dinyalakan**: aktif secara default untuk menyiapkan pengaturan setelah buka kunci pertama; jika dimatikan, pengaturan tetap berlaku saat aplikasi target dibuka.

### Lisensi

Buka **Tentang → Lisensi** untuk melihat [lisensi MIT](../LICENSE) aplikasi dan daftar pustaka sumber terbuka dalam layar penuh, lengkap dengan pencarian dan salin teks lisensi.

## Bahasa yang didukung

Antarmuka aplikasi dan layar pengaturan mendukung 10 bahasa berikut:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Bahasa dapat diganti langsung melalui pemilih dalam aplikasi di **Tentang → Bahasa aplikasi**, maupun melalui pengaturan bahasa per aplikasi Android 13+ (**Pengaturan → Aplikasi → Galaxy Adaptive Bar → Bahasa**).

## Batasan dan dukungan

Dirancang untuk satu layar dalam orientasi potret. Mode lanskap, layar terpisah, DeX, dan beberapa efek Home Up mungkin berbeda hasilnya. Layar terlindungi atau latar yang tidak dapat dianalisis akan menggunakan warna bawaan.

Laporkan masalah di [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues) dengan menyertakan model perangkat, versi OS dan aplikasi target, serta langkah reproduksi.

Galaxy Adaptive Bar bukan aplikasi resmi Samsung.

[Katalog aplikasi OneUI Mods](https://github.com/OneUI-Mods)

## Dukung pengembangan

Jika proyek ini bermanfaat bagi Anda, Anda bisa mendukung pengembangannya melalui [GitHub Sponsors](https://github.com/sponsors/ryuya0124).

[![Dukung pengembangan](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
