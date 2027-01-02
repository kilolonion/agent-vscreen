<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="latest stable release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Layar latar belakang di ponsel Android Anda untuk semua agent AI, baik yang berjalan di ponsel, komputer, maupun cloud.**

[中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Français](README.fr.md) · [Português](README.pt-BR.md) · [Русский](README.ru.md) · Bahasa Indonesia

<sub>Perlu bahasa lain? [Buat issue](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20) agar kami bisa menambahkan dukungan bahasa tersebut di rilis mendatang.</sub>

<p align="center"><img src="docs/hero.en.gif" width="860" alt="Saat Anda membaca halaman web di layar utama, agent membuka aplikasi Jam, memasukkan 10:00, lalu memulai timer di layar latar belakang"></p>
<p align="center"><sub>Anda tetap membaca, sementara agent menyetel timer di layar latar belakang (video dipercepat).</sub></p>

Agent-VScreen membuka dan mengoperasikan aplikasi lain di layar virtual yang tak terlihat sehingga Anda tetap bisa menggunakan layar utama tanpa gangguan. Lewat jendela melayang berukuran kecil, Anda bisa melihat apa yang sedang dilakukan AI, mengambil alih layar, atau menghentikan AI kapan saja. Agent-VScreen bisa digunakan dengan model apa pun melalui CLI `vscreen`, MCP, atau HTTP biasa.

<!-- version:start -->
- Versi di `main`: 2.1.2-beta2 (versionCode 128) · [APK stabil terbaru](https://github.com/kilolonion/agent-vscreen/releases/latest) · [Semua rilis / beta](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- Persyaratan: Android 11+ (arm64, disarankan Android 14+) · Nama paket `com.kilon.agentvscreen` · Sumber izin: [Shizuku](https://shizuku.rikka.app/) / fork yang kompatibel atau Root

## Fitur utama

- **Berjalan sepenuhnya di latar belakang** — Agent membuka aplikasi, mengetuk, menggeser, mengetik, menekan tombol, dan memeriksa hasil setiap langkah di layar virtual yang terisolasi tanpa mengambil alih adb atau proses debug nirkabel.
- **Pembacaan layar dan linimasa** — Agent-VScreen menggabungkan data aksesibilitas hanya baca dengan OCR yang berjalan di ponsel (PP-OCRv6 / ML Kit), lalu melaporkan perubahan layar dan pop-up yang muncul sesaat di antara giliran agent. Fitur lain mencakup pembesaran area layar, pemutaran ulang rekaman, pengumpulan data per halaman, dan pemantauan di latar belakang.
- **Anda bisa mengambil alih kapan saja** — Warna bingkai jendela melayang menunjukkan siapa yang mengendalikan layar. Tahan 0,5 detik untuk mengambil alih atau ketuk sekali untuk menghentikan agent. Agent bisa meminta Anda menunjukkan bagian layar (`ask`), merekam langkah yang Anda contohkan agar bisa dijalankan ulang (`teach`), atau mengalihkan pengisian sandi dan kode ke layar utama (`handoff`).
- **Izin per agent dan konfirmasi kuat** — Setiap agent memiliki token dan tabel izin tersendiri dengan 6 baris (Hanya lihat / Hati-hati / Mudah / Penuh). Anda bisa memblokir aplikasi tertentu atau membatasi aksesnya menjadi hanya baca. Pembayaran dan tindakan berisiko tinggi memerlukan konfirmasi biometrik atau PIN di ponsel.
- **Bebas memilih agent dan model** — Semua agent yang mendukung CLI, MCP, atau HTTP bisa terhubung. Agent-VScreen sendiri tidak memanggil model apa pun untuk agent.
- **Kendali langsung** (eksperimental) — Masuk dengan ChatGPT agar OpenAI Skydive bisa melihat tampilan layar latar belakang dalam bentuk video dan mengoperasikannya secara langsung. Anda bisa memberi instruksi lewat teks atau suara dan mengoreksinya saat Skydive bekerja. Fitur ini memerlukan ChatGPT Pro (di luar Wilayah Ekonomi Eropa, Inggris Raya, dan Swiss) atau Business Premium. Skydive menggunakan antarmuka yang belum dipublikasikan dan bisa berhenti berfungsi kapan saja. Agent-VScreen hanya mengirim tampilan layar latar belakang dan suara Anda ke OpenAI selama sesi berlangsung. Anda bisa melanjutkan percakapan sebelumnya. Agent Anda juga bisa menyerahkan seluruh tugas ke Skydive (`vscreen live`).

<p align="center"><img src="docs/control.en.png" width="860" alt="Tahan jendela melayang untuk mengambil alih layar latar belakang, ketuk sekali untuk menyerahkannya kembali ke agent, dan atur tindakan yang boleh dilakukan setiap agent"></p>

<p align="center"><img src="docs/app.en.png" width="860" alt="Halaman Sekarang, Hubungkan, Riwayat, dan Setelan di Agent-VScreen"></p>

## Panduan singkat

<details>
<summary>Video panduan awal 2 menit</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="Video panduan awal untuk memberikan izin, menghubungkan agent, memberikan tugas pertama, mengambil alih layar, dan meninjau riwayat tindakan agent"></a></p>
<p align="center"><sub>Video panduan awal 2 menit (antarmuka dan narasi dalam bahasa Inggris) · <a href="docs/promo/tutorial.en.mp4?raw=true">Unduh MP4</a></sub></p>

</details>

### 1. Instalasi dan penyiapan

1. Unduh dan instal APK, lalu buka Agent-VScreen.
2. Di halaman "**Penyiapan**", pilih salah satu sumber izin berikut:
   - **Shizuku / fork yang kompatibel (default)** — Jalankan Shizuku (atau fork yang kompatibel dengan `API_V23`, seperti Sui atau AXManager), lalu ketuk "**Berikan izin Shizuku**". Jalankan kembali layanan penyedia izin setiap kali ponsel dimulai ulang.
   - **Root** — Jika ponsel sudah memiliki akses Root atau Android 17+ membatasi penggunaan Shizuku versi resmi, ketuk "**Beralih ke Root (tanpa Shizuku)**", lalu setujui permintaan izin.
3. Ketuk "**Aktifkan otomatis**" untuk mengizinkan aplikasi tampil di atas aplikasi lain, mengirim notifikasi, dan menggunakan aksesibilitas hanya baca, serta mengecualikannya dari pengoptimalan baterai. Jika menggunakan ROM dari produsen ponsel (Honor, Huawei, Xiaomi, OPPO, vivo), izinkan juga aplikasi dimulai otomatis dan berjalan di latar belakang.

<a id="verify-a-downloaded-apk"></a>
<details>
<summary>Verifikasi tanda tangan APK yang diunduh</summary>

Sebelum menginstal APK, verifikasi tanda tangannya dengan [`apksigner`](https://developer.android.com/tools/apksigner) dari Android SDK Build Tools, lalu cocokkan sidik jari SHA-256 sertifikat dengan sidik jari sertifikat rilis resmi (`CN=Agent-VScreen`) berikut:

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner` menampilkan sidik jari dalam huruf kecil tanpa tanda titik dua. Pastikan Anda membandingkan sidik jari sertifikat, bukan checksum file APK. Jangan instal APK jika sidik jari tidak cocok.

</details>

### 2. Hubungkan agent

Buka "**Hubungkan › Hubungkan agent baru**", pilih lokasi agent berjalan dan cara menghubungkannya, lalu ketuk "**Salin pesan penyiapan**". Kirim pesan ke agent tanpa mengubah isinya. Secara default, token baru berlaku tanpa batas waktu. Anda juga bisa memilih masa berlaku 30 hari, 7 hari, atau 1 hari. Untuk CLI, HTTP, dan Operit, tersedia juga **kode penyiapan sekali pakai yang berlaku 10 menit (`avc_...`)** agar token tidak tersimpan di riwayat percakapan atau perintah shell. Agent-VScreen menandai kredensial yang disalin dengan `IS_SENSITIVE` agar pratinjaunya tidak muncul di papan klip.

<p align="center"><img src="docs/connect.en.png" width="860" alt="Agent di ponsel, komputer, atau cloud terhubung ke Agent-VScreen dan mendapatkan layar latar belakang sendiri yang terpisah dari layar utama Anda"></p>
<p align="center"><sub>Minis, Eta, RikkaHub, dan Muse bisa terhubung dengan perintah instalasi yang sama.</sub></p>

| Mode | Cara terhubung | Catatan |
|---|---|---|
| **Lokal** (default) | CLI `vscreen` / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | Hanya menerima koneksi di `127.0.0.1:18765` dan tidak bisa diakses dari luar ponsel |
| **Jarak jauh via jaringan pribadi** | Tailscale terintegrasi (disarankan, mendukung Headscale) / aplikasi Tailscale / EasyTier / jaringan lokal / SSH | Hanya untuk perangkat di tailnet pribadi. Secara default, permintaan jarak jauh yang tidak melalui Tailscale terintegrasi harus ditandatangani |
| **MCP publik untuk cloud** (default nonaktif) | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | Kartu penyandingan di ponsel menampilkan kode penyandingan dan alamat sumber serta meminta konfirmasi biometrik atau PIN. `system` tidak pernah bisa diakses lewat jalur ini. Akses otomatis ditutup jika tidak ada permintaan terautentikasi selama 24 jam |

Lihat [API.md](API.md) untuk rincian lengkap protokol, batas keamanan, daftar kemampuan, dan keterbatasan yang diketahui.

## Dokumentasi

- [API.md](API.md) (bahasa Mandarin) — Referensi CLI, MCP, dan HTTP, daftar kemampuan, sesi, pemantauan, model keamanan, MCP jarak jauh dan publik, serta keterbatasan yang diketahui.
- [docs/REFERENCE.md](docs/REFERENCE.md) — Daftar lengkap opsi perintah dan kode hasil (dibuat dari kode sumber).
- [docs/CHANGELOG.md](docs/CHANGELOG.md) — Riwayat lengkap rilis ([versi bahasa Mandarin](docs/CHANGELOG.zh-CN.md)).
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) — Daftar periksa pengujian di perangkat sebelum rilis dan persyaratan penandatanganan rilis.

## Kompilasi dari kode sumber

Kompilasi memerlukan JDK 21 dan Android SDK (compileSdk 37):

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

Untuk menyertakan saluran Tailscale/ngrok (`tsbridge/`) dan Cloudflare Tunnel (`cloudflared/`) terintegrasi dalam paket aplikasi, jalankan `./tsbridge/build.sh` dan `./cloudflared/build.sh` terlebih dahulu. Lihat [`keystore.properties.example`](keystore.properties.example) untuk penandatanganan lokal dan [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) untuk alur rilis.

## Lisensi dan ucapan terima kasih

Agent-VScreen menggunakan lisensi MIT. Model OCR yang disertakan (`app/src/main/assets/vscreen-ocr/`) berasal dari PaddleOCR (Apache-2.0). Model opsional untuk mendeteksi ikon tanpa teks (`app/src/main/assets/vscreen-detector/model.onnx` dan [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)) merupakan file data terpisah berlisensi AGPL-3.0. Aplikasi hanya mengaktifkan model ini setelah pengguna memberikan persetujuan. Deteksi suara manusia untuk percakapan langsung menggunakan [Silero VAD](https://github.com/snakers4/silero-vad) (`app/src/main/assets/vscreen-voice/`, MIT).

Fitur kendali langsung menggunakan [WebRTC](https://webrtc.org) (BSD-3-Clause) yang dikemas oleh [webrtc-sdk](https://github.com/webrtc-sdk/android) (MIT). Kami mempelajari protokol Skydive dari kode sumber klien terbuka [joyride-2.0](https://github.com/xy-byt/joyride-2.0), [Skydive-Android](https://github.com/Whom001x/Skydive-Android), [skyphone](https://github.com/qybaihe/skyphone), [skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms), [freefall](https://github.com/colonelpanic8/freefall), dan [ripcord](https://github.com/INotSleep/ripcord) (semuanya berlisensi MIT).

Terima kasih kepada [LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)
