# ApexDM

Downloader file besar gaya 1DM+ — versi modern, ringan, dan terbuka.
Kotlin + desain Material 3, browser bawaan berbasis WebView sistem,
APK sekitar 2 MB (sebagian besar daftar filter iklan).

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
- Blokir iklan full EasyList + EasyPrivacy (107 ribu+ aturan: domain,
  pengecualian, sembunyi elemen iklan), whitelist per situs,
  statistik blokir, update mingguan diam-diam — lihat FILTERS.md
- Mode desktop, mode gelap web, JavaScript bisa dimatikan (per situs)
- Riwayat, bookmark (+ bookmark semua tab)
- Tekan lama link/gambar/video, lihat sumber daya halaman
- Cari di halaman, mode penyamaran, bersihkan data
- Buka semua link dari clipboard jadi tab / antrean download

### Privasi (v1.1.0)
- Sembunyikan bekas download dari daftar, pencarian, dan badge
- Daftar "Tersembunyi" dikunci sidik jari / PIN perangkat
- Pilihan sembunyikan file fisik juga (nama diawali titik, hilang dari
  galeri/file manager biasa), bisa ditampilkan lagi seperti semula
- Download dari tab penyamaran otomatis tersembunyi (bisa dimatikan)
- Notifikasi download tersembunyi generik, tanpa nama file

### Pemutar media (v1.2.0)
- Putar video/audio hasil download di dalam ApexDM: fullscreen landscape,
  gesture kecerahan/volume/seek, double-tap ±10 detik, kecepatan 0,5–2x,
  kunci layar, loop, playlist next/previous, ingat posisi terakhir
- Subtitle .srt/.vtt bernama sama di folder yang sama dimuat otomatis
- Audio jalan di background dengan notifikasi media

### Pengelola arsip (v1.2.0)
- Buka isi ZIP dan TAR/TAR.GZ: pohon folder, cari, pratinjau gambar/teks
- Ekstrak semua/terpilih ke Download/ApexDM/<nama-arsip>/ dengan
  perlindungan zip-slip, progres + batal
- Buat arsip ZIP dari file selesai terpilih
- RAR/7z dan ZIP berpassword belum didukung (pesan jujur di aplikasi)

### Animasi (v1.2.0)
- Transisi tab, kartu masuk bergantian, bottom sheet mulus, tombol
  membal, shimmer saat memeriksa link, centang selesai, ring beranimasi
- Menghormati skala durasi animator / kurangi gerak sistem

### Lainnya
- Tema terang/gelap/ikut sistem, 4 warna aksen
- Navigasi bawah: Beranda / Browser / Download / Selesai / Atur
- Cek update dari GitHub Release; APK update diunduh ke folder Download
  untuk di-install manual (tanpa izin install khusus)

## Batasan jujur v1

- Server tanpa dukungan Range hanya bisa 1 koneksi dan tidak bisa resume
  (diberitahukan di aplikasi, bukan diam-diam)
- Streaming HLS (.m3u8) terdeteksi tapi belum bisa diunduh
- Torrent/magnet, FTP, RAR/7z, ZIP berpassword, dan video DRM
  (Netflix dkk.) tidak didukung
- Pemutar memakai codec perangkat; format yang tidak didukung
  ditawarkan dibuka aplikasi lain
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
