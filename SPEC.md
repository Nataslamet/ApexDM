# ApexDM — Spesifikasi v1

Downloader file besar gaya 1DM+, versi modern dan ringan.
Kotlin + Material 3, target APK 2–4 MB, browser WebView bawaan Android.
Nama dipilih Nata 2026-12-19. Rencana upload GitHub (Nata membuat repo kosong, Muse push + release).
Tanpa nama "Nata" di nama aplikasi. Tanpa REQUEST_INSTALL_PACKAGES (Play Protect).

## Mesin download
- Multi-koneksi 1–16 part, part selesai membantu part lambat
- Pause/resume beneran, termasuk setelah aplikasi ditutup / HP restart
- Antrean, atur download bersamaan, batas kecepatan
- Retry otomatis, jadwal malam, mode WiFi saja
- Cek info sebelum download: nama, ukuran, tipe, dukungan resume (badge "Bisa dilanjut")
- Checksum SHA-256 setelah selesai
- Tempel link, deteksi clipboard, share dari aplikasi lain, banyak link sekaligus
- Header/cookie/referer/User-Agent kebawa dari browser
- Notifikasi foreground: kecepatan, ETA, tombol jeda/lanjut
- Folder simpan per kategori (Video/Audio/APK/Zip/Dokumen)

## Daftar download (dari screenshot 1DM+ Nata)
- Tab/chip: Semua / Mengunduh / Selesai + filter kategori
- Cari + urutkan (nama, ukuran, tanggal, status)
- Kartu: ikon tipe, nama, %, ukuran, kecepatan, ETA, badge bisa dilanjut, durasi download
- Menu per item: jeda/lanjut, buka, bagikan, salin link, hapus file/riwayat

## Browser bawaan (fitur penting pilihan dari menu 1DM+)
Wajib v1:
- Banyak tab + angka tab, tab dipulihkan setelah aplikasi ditutup, gandakan/tutup tab
- Address/search bar, kembali/maju/muat ulang, progress muat halaman
- Tangkap audio/video (nyala default): tombol download melayang + badge jumlah media,
  daftar media berisi kualitas/ukuran, unduh pakai mesin ApexDM
- Cegat klik file (apk/zip/mp4/mp3/dll) langsung ke mesin download, cookie login kebawa
- Blokir iklan + blokir popup/redirect, matikan adblock per situs, filter diperbarui diam-diam
  (tanpa popup "filter usang" seperti 1DM+)
- Mode desktop, mode gelap halaman web, JavaScript bisa dimatikan
- Riwayat + bookmark (tambah, daftar, bookmark semua tab)
- Tekan lama link/gambar/video: unduh, salin tautan, buka tab baru, bagikan
- Lihat sumber daya halaman: daftar video/audio/gambar/file di halaman, unduh dari situ
- Buka dengan aplikasi lain, bagikan/salin tautan, cari di halaman
- Mode penyamaran: cookie terpisah, tanpa riwayat
- Bersihkan data: cache/cookie/riwayat, bisa pilih
- Buka semua tautan dari clipboard jadi tab / masuk antrean download
- Pengaturan per situs: adblock, JavaScript, desktop, tangkap media

Tahap berikutnya (v1.1+):
- Scan QR (butuh izin kamera)
- Import cookies (dengan peringatan keamanan)
- Simpan halaman offline, mode pembaca, baca halaman dengan suara, cetak, lihat sumber halaman
- Download streaming HLS (.m3u8) digabung jadi satu file

Di luar cakupan v1: torrent/magnet, FTP, video DRM.

## Lainnya
- Tema terang/gelap/ikut sistem, warna aksen bisa diganti, ikon outline bersih (tanpa emoji)
- Navigasi bawah: Beranda / Browser / Download / Selesai / Atur
- Cek update dari GitHub Release, unduh APK ke folder Download untuk tap-install manual
- Bahasa Indonesia, proyek Gradle standar di repo agar bisa dibangun ulang di komputer biasa
