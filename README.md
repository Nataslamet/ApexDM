# ApexDM

Downloader file besar gaya 1DM+ — versi modern, ringan, dan terbuka.
Kotlin + desain Material 3, browser bawaan berbasis WebView sistem,
APK di bawah 1 MB.

Dibuat oleh Nata (Nataslamet) bersama Muse.

## Fitur

### Mesin download
- Multi-koneksi 1/2/4/8/16 part; file dipecah jadi potongan-potongan,
  worker yang selesai duluan mengambil potongan berikutnya
- Pause/resume beneran, termasuk setelah aplikasi ditutup
- Antrean (maks. download bersamaan bisa diatur), retry otomatis
- Batas kecepatan, mode WiFi saja, jadwal malam (00.00–06.00)
- Sheet konfirmasi "Unduh berkas" sebelum download jalan: tautan dan nama
  bisa diedit, badge "Bisa dilanjut", ukuran + ruang penyimpanan, folder
  tujuan/kategori, jumlah part, opsi WiFi/retry/jadwal malam/file
  tersembunyi per download, tombol Tambah (antre jeda) / Batal / Mulai
- Checksum SHA-256 setelah selesai
- Tempel link, deteksi clipboard, share dari aplikasi lain, banyak link sekaligus
- Cookie/referer/User-Agent dari browser ikut terbawa
- Notifikasi foreground: kecepatan, ETA, tombol jeda
- Hasil tersimpan di `Download/ApexDM/<kategori>`
  (Video/Audio/APK/Arsip/Gambar/Dokumen/Lainnya)

### Browser bawaan
- Banyak tab, tab dipulihkan setelah aplikasi ditutup, gandakan/tutup tab
- Mesin pencari bisa dipilih: Google, DuckDuckGo, Bing, Brave Search,
  Ecosia, Yandex
- Menu browser berupa bottom sheet Material 3 berkelompok dengan ikon
- Tangkap audio/video: tombol download melayang + daftar media
- Klik file langsung dicegat ke mesin download, cookie login kebawa
- Blokir iklan + popup, whitelist per situs, filter update diam-diam
- Mode desktop, mode gelap web, JavaScript bisa dimatikan (per situs)
- Riwayat, bookmark (+ bookmark semua tab)
- Tekan lama link/gambar/video, lihat sumber daya halaman
- Cari di halaman, mode penyamaran, bersihkan data
- Buka semua link dari clipboard jadi tab / antrean download

### Lainnya
- Tema terang/gelap/ikut sistem, 4 warna aksen
- Navigasi bawah: Beranda / Browser / Download / Selesai / Atur
- Cek update dari GitHub Release; APK update diunduh ke folder Download
  untuk di-install manual (tanpa izin install khusus)

## Batasan jujur v1

- Server tanpa dukungan Range hanya bisa 1 koneksi dan tidak bisa resume
  (diberitahukan di aplikasi, bukan diam-diam)
- Streaming HLS (.m3u8) terdeteksi tapi belum bisa diunduh (rencana v1.1)
- Torrent/magnet, FTP, dan video DRM (Netflix dkk.) tidak didukung
- Mode penyamaran memakai cookie WebView bersama; cookie dibersihkan
  saat keluar mode penyamaran
- Android 10 (API 29) ke atas

## Membangun

Di komputer biasa (Android Studio / Gradle):

```bash
./gradlew assembleRelease
```

Butuh JDK 17 dan Android SDK platform 34. Signing release diatur sendiri
(keystore tidak ikut di repo ini).

Build manual tanpa Gradle (jalur yang dipakai untuk rilis v1.0):

```bash
./build.sh
```

Butuh JDK 17, Android SDK build-tools 34.0.0 + platform android-34,
Kotlin compiler 1.9.25 (`kotlinc`), dan `tools/kotlin-stdlib.jar`
(lihat `deps.lock` untuk versi + SHA-256). Script membuat keystore
lokal bila belum ada — keystore dan file passwordnya **jangan**
di-commit/di-upload (sudah masuk `.gitignore`).

## Lisensi

GPL-3.0.
