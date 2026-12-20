# BUILD-RESULT — ApexDM v1.0

- **Selesai:** 2026-12-19 18:23 WIB (build bersih terakhir; build pertama 18:20 WIB)
- **APK:** `ApexDM-v1.0.apk` — **710.466 byte (±694 KB)**, universal (tanpa native lib)
- **SHA-256:** `37eb60a2e592231ff6da1fc1f48bc28347a0bfc944420ba55c60d77ff1471ec6`
- **Package/versi:** `com.apexdm.app`, versionName 1.0, versionCode 1,
  minSdk 29, targetSdk 34, label "ApexDM", launchable `MainActivity`
- **Izin persis:** `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`.
  Tanpa `REQUEST_INSTALL_PACKAGES`, tanpa `MANAGE_EXTERNAL_STORAGE`,
  tanpa kamera/lokasi/kontak.
- **Signing:** keystore khusus ApexDM (`apexdm-release.keystore`) di folder
  proyek, password di file terpisah chmod 600 (tidak dicatat di sini).
  Keystore + password masuk `.gitignore`, **tidak untuk diupload ke GitHub**.
  Build berikutnya wajib keystore yang sama.
- **Bahasa/UI:** Kotlin murni (3.764 baris, 9 file), desain Material 3
  programmatic (komponen M3 digambar sendiri di `Ui.kt`, tanpa AndroidX/
  Material Components — pohon dependensinya belasan AAR dan menggemukkan APK;
  hasil akhirnya tampilan M3 sesuai mockup dengan APK jauh di bawah target
  2–4 MB). Satu-satunya dependensi: kotlin-stdlib 1.9.25 (dipin di `deps.lock`).

## Yang benar-benar masuk v1

Mesin: multi-koneksi 1/2/4/8/16 (chunk = koneksi×4, worker mengambil chunk
berikutnya), pause/resume persisten (state + segmen di JSON, file `.part`),
antrean maks. bersamaan bisa diatur (default 2), retry otomatis 5× backoff,
batas kecepatan global, mode WiFi saja, jadwal malam 00.00–06.00, probe
(nama/ukuran/tipe/resume → badge "Bisa dilanjut"), checksum SHA-256,
tempel/clipboard/share/banyak link, cookie+referer+UA per download,
notifikasi foreground kecepatan/ETA/jeda, simpan ke
`Download/ApexDM/<kategori>` via MediaStore.

UI: navigasi bawah Beranda/Browser/Download/Selesai/Atur, kartu download
(ikon tipe, progress, %, ukuran, kecepatan, ETA, badge bisa dilanjut,
durasi), chip Semua/Mengunduh/Selesai + kategori, cari, urutkan
(terbaru/nama/ukuran/status), menu per item, detail (ring progress, bar
potongan, grafik kecepatan, info + SHA-256), tema terang/gelap/sistem,
4 warna aksen, ikon launcher adaptif (apex + panah unduh, gradien biru-ungu).

Browser: banyak tab + angka tab + pulihkan tab + gandakan/tutup, address/
search, kembali/maju/muat ulang + progress, tangkap audio/video (sniff
request + scan JS, tombol melayang + badge, daftar media), cegat download
file dengan cookie login, adblock host-list bawaan (~120 host) + update
diam-diam mingguan dari daftar AdAway + whitelist per situs + blokir popup
tanpa gestur, mode desktop, mode gelap web (injeksi CSS), toggle JavaScript,
riwayat, bookmark + bookmark semua tab, tekan lama, sumber daya halaman,
buka aplikasi lain, bagikan/salin, cari di halaman, penyamaran, bersihkan
data (cache/cookie/riwayat pilihan), link clipboard jadi tab/antrean,
pengaturan per situs.

Pengaturan: koneksi, bersamaan, batas kecepatan, WiFi/jadwal malam,
adblock, tangkap media, update filter manual, tema, aksen, cek update
GitHub (`Nataslamet/ApexDM`, repo belum ada → gagal anggun; APK update
diunduh ke Download untuk tap-install manual).

## Ditunda / batas jujur

- HLS (.m3u8) terdeteksi dan ditandai, belum bisa diunduh (v1.1).
- Torrent/magnet, FTP, DRM: tidak didukung.
- Server tanpa Range: 1 koneksi, resume mengulang dari awal (diberitahukan).
- Penyamaran memakai cookie WebView bersama; cookie dibersihkan saat keluar.
- Gradle project disertakan tapi **tidak** dijalankan di VM ini (Gradle tidak
  bisa jalan di sandbox); yang terbukti adalah `build.sh` manual.
  Wrapper jar Gradle tidak disertakan (hanya `gradle-wrapper.properties`);
  di komputer biasa pakai Android Studio / Gradle 8.9 untuk generate wrapper.
- Belum di-push/upload ke GitHub, repo belum dibuat (tahap setelah tes HP).

## Verifikasi lokal

- `./build.sh` dari bersih sukses (aapt2 compile/link → kotlinc 1.9.25 →
  d8 → zipalign → apksigner), termasuk rebuild kedua keystore sama.
- `apksigner verify`: **Verifies**, skema v3 true, 1 signer.
- `zipalign -c -p 4`: OK.
- `aapt2 dump badging`: package/versi/label/izin/launchable sesuai;
  tidak ada baris native-code (universal).
- Isi APK 25 file; classes.dex 2.220.464 byte (mayoritas kotlin-stdlib).

### Uji mesin di JVM (harness transport HTTP palsu, 29 pass 0 fail)

Java di VM ini tidak bisa membuka TCP (bahkan localhost), jadi `Engine` +
`Util` diuji melawan `HttpURLConnection` palsu in-process:
format/ETA/persen, perencanaan chunk (total pas, urut tanpa celah, chunk >
koneksi), nama file Content-Disposition (`filename*=UTF-8''…`, path Windows)
dan URL, ekstrak banyak URL, kategori, Content-Range, host adblock
(subdomain), probe redirect + nama + ukuran + Range terbukti, cookie dan
referer terbawa, download 8 MB 8 koneksi di-pause di tengah (progres
parsial tersimpan), resume dengan 3 koneksi putus di awal (retry) sampai
selesai, **SHA-256 hasil == asli**, fallback tanpa Range 1 koneksi + catatan
jujur + hash cocok, 404 error jelas, batas kecepatan 1 MB/dtk terbukti
memperlambat unduhan 2 MB.

### Link file uji publik (terverifikasi hidup 2026-12-19 18:21 WIB)

- `https://proof.ovh.net/files/10Mb.dat` — `Accept-Ranges: bytes`,
  probe Range menjawab 206. Cocok untuk tes multi-koneksi + pause/resume.

## Belum teruji di HP asli — langkah tes di Galaxy A56

1. Install `ApexDM-v1.0.apk` (izinkan install dari aplikasi pembuka file),
   izinkan notifikasi saat diminta.
2. Beranda → tempel `https://proof.ovh.net/files/10Mb.dat` → **Cek & Unduh**:
   harus tampil ukuran ±10 MB + "Bisa dilanjut (multi-koneksi)".
3. Saat jalan: jeda di tengah → tutup aplikasi (swipe dari recents) →
   buka lagi → **Lanjut**: harus meneruskan, bukan mengulang dari 0.
4. Selesai: file ada di `Download/ApexDM/Lainnya`, detail menampilkan SHA-256.
5. Browser: buka situs video/file apa pun, putar videonya — tombol unduh
   melayang harus muncul dengan angka media; ketuk → pilih → masuk antrean.
6. Browser: klik link file (.zip/.apk) di web — harus dicegat ApexDM,
   bukan download bawaan. Coba juga tab banyak, mode desktop, adblock.
7. Share link dari Chrome ke ApexDM — harus langsung masuk antrean.

---

# BUILD-RESULT — ApexDM v1.0.1

- **Selesai:** 2026-12-19 18:42 WIB
- **APK:** `ApexDM-v1.0.1.apk` — **744.812 byte (±727 KB)**
- **SHA-256:** `1f51154f6d19d8dfa64e0765df9c00462a9b4ed3d06e4aaddea2420dec1c7475`
- **Package/versi:** `com.apexdm.app`, versionName 1.0.1, versionCode 2,
  minSdk 29, targetSdk 34. Izin tidak berubah dari v1.0.
- **Signing:** keystore yang sama persis dengan v1.0 (digest sertifikat
  signer identik), jadi install menimpa dan data tersimpan utuh.

## Perbaikan dari umpan balik tes HP (screenshot 18:32 WIB)

1. **Menu browser jadi bottom sheet Material 3** (sebelumnya dialog daftar
   penuh layar di tengah): muncul dari bawah, sudut atas membulat, drag
   handle (geser turun untuk tutup), tinggi maks ±70% layar dan bisa
   di-scroll, latar teredup, ketuk luar untuk tutup. Item ringkas ±52dp
   dengan ikon outline vektor, dikelompokkan Tab / Halaman / Tautan /
   Pengaturan situs ini (toggle adblock, tangkap media, desktop, gelap
   web, JavaScript dengan switch) / Browser. Pola sheet yang sama dipakai
   di: daftar tab, media tertangkap, sumber daya halaman (+sub-aksi),
   riwayat/bookmark (+sub-aksi), tekan lama, cari di halaman, link
   clipboard, pengaturan situs, bersihkan data, menu per item download,
   urutkan, dan semua pilihan pengaturan.
2. **Mesin pencari bisa dipilih**: Google (default), DuckDuckGo, Bing,
   Brave Search, Ecosia, Yandex — di tab Atur → Browser → Mesin pencari
   dan dari menu browser. Tersimpan persisten; kata kunci di address bar
   memakai mesin terpilih, URL/domain/IP/localhost dibuka langsung.
3. **Sheet konfirmasi "Unduh berkas"** gaya 1DM+ versi bottom sheet untuk
   semua jalur masuk (tempel link, share, buka link file, cegat download
   browser, media tertangkap, sumber daya halaman, tekan lama; banyak
   link dikonfirmasi berurutan satu per satu): ikon tipe file + judul,
   tautan bisa diedit (+cek ulang, salin, bagikan) dengan badge
   Bisa dilanjut / Tidak bisa dilanjut / N/A, "Simpan sebagai" nama bisa
   diedit dengan ekstensi terpisah di kanan, ukuran file (manusia + byte
   persis), penyimpanan bebas/total + persen dari StatFs dengan
   peringatan (tombol Mulai nonaktif) bila ruang tidak cukup, folder
   tujuan Download/ApexDM/<kategori> dengan kategori bisa diganti,
   chip jumlah part 1/2/4/8/16, switch Hanya WiFi / Coba lagi otomatis /
   Jadwal malam per download (dihormati mesin: gate per item, retry
   Engine per job), opsi lanjutan buka-tutup berisi File tersembunyi
   (nama tampil diawali titik via MediaStore). Tombol footer lengket:
   Batal / Tambah (antre dalam keadaan jeda) / Mulai. Sheet tampil
   seketika berstatus "memeriksa…", terisi hasil probe; tidak ada angka
   karangan. Nama pilihan pengguna tidak lagi ditimpa hasil probe ulang.

## Verifikasi lokal

- `./build.sh` bersih sukses; `apksigner verify` Verifies (v3, 1 signer,
  digest sama dengan v1.0); `zipalign -c -p 4` OK.
- `aapt2 dump badging`: versionCode 2 / versionName 1.0.1, izin persis
  sama seperti v1.0, launchable MainActivity, tanpa native-code.
- Harness JVM lama + tes baru: **46 pass 0 fail** (29 lama termasuk
  pause/resume hash utuh, ditambah 17 tes mesin pencari: URL keenam
  mesin + encoding, deteksi domain/subdomain/IP/localhost vs kata kunci).

## Belum teruji di HP asli — langkah tes di Galaxy A56

1. Install `ApexDM-v1.0.1.apk` menimpa v1.0 (data/tab/download lama utuh).
2. Browser → menu titik tiga: harus bottom sheet dari bawah (bukan dialog
   tengah), bisa di-scroll, geser handle ke bawah / ketuk luar untuk tutup,
   toggle situs bekerja.
3. Atur → Browser → Mesin pencari: ganti ke DuckDuckGo (misalnya), lalu
   di address bar ketik kata kunci (bukan URL) → hasil pencarian harus
   dari mesin terpilih; ketik `example.com` → langsung membuka situsnya.
4. Tempel link file (mis. `https://proof.ovh.net/files/10Mb.dat`) →
   sheet "Unduh berkas" muncul, ukuran + badge "Bisa dilanjut" terisi,
   coba edit nama, ganti kategori/part, lalu **Tambah** (masuk jeda) dan
   ulangi dengan **Mulai** (langsung jalan).
5. Dari browser: klik link file / ketuk tombol media tertangkap →
   sheet konfirmasi yang sama harus muncul sebelum download jalan.

---

# BUILD-RESULT — ApexDM v1.0.2

- **Selesai:** 2026-12-20 01:49 WIB
- **APK:** `ApexDM-v1.0.2.apk` — **744.812 byte (±727 KB)**
- **SHA-256:** `c29eadf84b9de768223391949d76c3525839ae9857809b4990655a753d4fec72`
- **Package/versi:** `com.apexdm.app`, versionName 1.0.2, versionCode 3,
  izin tidak berubah. Signing keystore sama persis dengan v1.0.1
  (digest sertifikat signer identik), install menimpa, data utuh.
- **Belum diupload ke GitHub** (menunggu unduhan penting Nata selesai).

## Akar bug progres 0% / 0 B (screenshot 20 Des 2026 01:44 WIB)

Bukan chunk: byte memang dihitung per buffer di Engine. Bug-nya referensi
list segmen: `item.segments` masih kosong saat download pertama dimulai,
Engine membuat list segmen BARU (`job.segments = planSegments(...)`)
sehingga UI, notifikasi, dan penyimpanan berkala membaca list lama yang
kosong -> persen dan "X dari Y" selalu 0, sementara kecepatan/ETA (dari
callback onProgress mesin) jalan normal. Segmen baru tersimpan saat
download berhenti (pause/selesai) ketika Manager menyalin balik list-nya;
kalau aplikasi mati di tengah, progres bisa hilang.

## Perbaikan

- Engine mengisi list segmen yang sama (`addAll`), tidak mengganti
  referensi: UI detail/daftar, notifikasi, ETA, dan `downloads.json`
  berkala semuanya membaca byte live yang sama, termasuk byte parsial di
  dalam chunk yang belum selesai.
- Laporan progres dibatasi ±2x/detik (hemat baterai), plus laporan posisi
  awal saat segmen terencana/resume dan laporan angka akhir persis saat
  pause/selesai.
- Penghitungan kecepatan di Manager disinkronkan antar-worker.
- Format penyimpanan job/segmen TIDAK berubah: data v1.0.1 (termasuk
  segmen parsial hasil pause) terbaca dan dilanjutkan apa adanya.

## Verifikasi lokal

- `./build.sh` bersih sukses; `apksigner verify` Verifies (v3, 1 signer,
  digest sama dengan v1.0.1); `zipalign -c -p 4` OK; badging
  versionCode 3 / versionName 1.0.2, izin persis sama.
- Harness JVM baru (transport palsu in-process) **10 pass 0 fail**:
  file simulasi 256 MB 8 koneksi — segmen terisi di list bersama,
  progres live >0 dan persen naik sebelum chunk pertama selesai,
  laporan onProgress live, pause menyimpan byte parsial dan laporan
  akhir persis; pause/resume 8 MB selesai dengan SHA-256 utuh;
  resume dari segmen parsial format lama selesai, hash utuh.

---

# BUILD-RESULT — ApexDM v1.1.0

- **Selesai:** 2026-12-20 02:18 WIB
- **APK:** `ApexDM-v1.1.0.apk` — **753.146 byte (±735 KB)**
- **SHA-256:** `2243418a99dc2cbdc0a006abf2fec15d61a5d9505f7f4469fb6dfa4887205783`
- **Package/versi:** `com.apexdm.app`, versionName 1.1.0, versionCode 4,
  izin tidak berubah. **[KOREKSI 20 Des 2026: klaim lama bahwa
  BiometricPrompt framework tidak butuh USE_BIOMETRIC itu SALAH —
  `BiometricManager.canAuthenticate()` melempar SecurityException
  tanpa izin itu, terbukti crash di Galaxy A56 pada v1.2.1. Izin
  USE_BIOMETRIC ditambahkan di v1.2.2.]** Signing keystore sama persis dengan
  v1.0.2 (digest sertifikat signer identik), install menimpa, data utuh.
- **Belum diupload ke GitHub.**

## Fitur privasi "sembunyikan bekas download"

- Menu per item: "Sembunyikan dari daftar" (ikon mata dicoret) /
  "Tampilkan lagi". Item tersembunyi hilang dari Semua/Mengunduh/Selesai,
  tab Selesai, pencarian di sana, badge nav, dan ringkasan/terakhir di
  Beranda. Field baru opsional `hiddenFromList` di downloads.json;
  data v1.0.2 terbaca apa adanya. Field lama `hidden` tetap berarti
  file fisik bertitik.
- Chip filter "Tersembunyi" di tab Download, dikunci BiometricPrompt
  framework (biometrik lemah + kredensial perangkat PIN/pola/password;
  API 29 memakai setDeviceCredentialAllowed). Perangkat tanpa kunci
  layar: peringatan jujur lalu tetap boleh masuk. Keluar filter,
  pindah tab, atau aplikasi ke background (onStop) mengunci lagi;
  detail item tersembunyi ikut ditutup saat terkunci.
- Sheet "Unduh berkas": switch "Sembunyikan dari daftar" di opsi
  lanjutan di samping "File tersembunyi", berlaku sejak mulai;
  toast konfirmasi generik tanpa nama file.
- Download dari tab penyamaran otomatis tersembunyi (semua jalur
  browser + link clipboard), bisa dimatikan di Atur → Privasi
  (default nyala).
- Notifikasi berjalan item tersembunyi generik "Mengunduh file" +
  persen/kecepatan/ETA saja; notifikasi selesai baru juga generik
  ("Download selesai" / "File tersimpan."), item biasa menampilkan nama.
- Item selesai: pilihan "Sembunyikan daftar saja" vs "Sembunyikan
  daftar + file" (rename DISPLAY_NAME jadi diawali titik via
  MediaStore, savedName disegarkan dari query; gagal rename dilaporkan
  jujur dan item tetap tersembunyi dari daftar). "Tampilkan lagi"
  mengembalikan nama asli. Item masih mengunduh hanya sembunyi daftar.
- Atur → Privasi: kunci daftar tersembunyi (default nyala),
  sembunyikan otomatis dari penyamaran (default nyala), dan
  "Hapus semua bekas tersembunyi" dengan konfirmasi (daftar saja,
  file fisik tetap; item aktif tersembunyi dibatalkan).

## Verifikasi lokal

- `./build.sh` bersih sukses; `apksigner verify` Verifies (v3,
  1 signer, digest sama dengan v1.0.2); `zipalign -c -p 4` OK;
  badging versionCode 4 / versionName 1.1.0; izin persis sama
  (INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS).
- Harness JVM logika murni **21 pass 0 fail**: matriks filter
  tersembunyi (Semua/Mengunduh/Selesai/tab Selesai/Tersembunyi),
  badge mengecualikan aktif tersembunyi, rename titik bolak-balik
  termasuk nama ber-spasi, plus regresi segmen/persen/mesin pencari.
- Belum teruji di HP asli: BiometricPrompt, rename MediaStore file
  2,1 GB, dan notifikasi generik perlu tes Nata di Galaxy A56.

---

# BUILD-RESULT — ApexDM v1.2.0

- **Selesai:** 20 Des 2026 **14:10 WIB** (build bersih terakhir).
- **APK:** `ApexDM-v1.2.0.apk` — **2.039.936 byte (±1,95 MB)**.
  Naik sah dari 735 KB: daftar filter EasyList+EasyPrivacy gzip
  1.198.757 byte di assets + kode pemutar/arsip/adblock/animasi.
  Bukan 5 MB dan tidak diisi file sampah.
- **SHA-256:** `73bfc32c99a8c83b786377a45d0e8a9b9d4dc4e928f4bc169f7732ebbd4f1dfe`
- **Package/versi:** `com.apexdm.app`, versionName 1.2.0,
  versionCode 5, minSdk 29, targetSdk 34, universal (tanpa native lib).
- **Izin tidak berubah:** INTERNET, ACCESS_NETWORK_STATE,
  FOREGROUND_SERVICE, FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS.
- **Keystore sama persis** dengan v1.1.0 (digest signer identik
  `4ef706ce…`), install menimpa, data v1.1.0 terbaca utuh
  (format downloads.json tidak diubah).
- **Belum diupload GitHub** (rilis menyusul setelah tes Nata).

## Fitur baru

1. **Pemutar media bawaan** (Player.kt + Subtitle.kt): video fullscreen
   landscape, kontrol lengkap, gesture kecerahan/volume/seek,
   double-tap ±10 dtk, kecepatan 0,5–2x, loop, kunci layar, playlist
   sejenis + auto-next, posisi terakhir per file + tawaran lanjut,
   subtitle .srt/.vtt nama sama di folder sama (parse sendiri, CC
   nyala/mati), audio background + notifikasi MediaStyle/MediaSession
   (bukan foreground service; proses bisa dibunuh OS), error codec
   jujur + buka aplikasi lain.
2. **Pengelola arsip** (Archive.kt + ArchiveCore.kt): ZIP + TAR/TAR.GZ
   pohon folder/cari/pratinjau gambar-teks, ekstrak semua/terpilih ke
   Download/ApexDM/<nama-arsip>/ via MediaStore, progres+batal,
   zip-slip ditolak+dilaporkan, buat ZIP dari item selesai terpilih.
   RAR/7z dan ZIP berpassword: pesan jujur belum didukung.
3. **Adblock full** (Adblock.kt + AdblockCore.kt): EasyList +
   EasyPrivacy dibundel gzip di assets (diunduh 20 Des 2026 dari
   mirror resmi easylist-downloads.adblockplus.org, lisensi dual
   GPLv3/CC BY-SA 3.0 — detail FILTERS.md), 107.649 aturan aktif,
   ||domain^, @@, $domain=, $third-party, kosmetik ## + #@#
   (generik dibatasi 2.000 selector), scriptlet YouTube skip/mute
   sederhana, update mingguan senyap, statistik + saklar per daftar
   di Atur → Browser, whitelist per situs tetap.
4. **Animasi Material 3** (Ui.kt + MainActivity/ConfirmSheet):
   transisi tab fade+scale, kartu stagger (maks 12 pertama), chip
   bergeser masuk, bottom sheet naik + item stagger, tombol membal,
   shimmer memeriksa link, centang menggambar saat selesai, ring &
   progress beranimasi. Menghormati animator duration scale sistem
   (0 = animasi mati).

## Verifikasi

- `./build.sh` bersih sukses (KOTLIN_OPTS dinaikkan ke -Xmx1536m);
  `apksigner verify` Verifies v3, 1 signer, digest sama v1.1.0;
  `zipalign -c -p 4` OK; badging 1.2.0/5, izin sama; assets filter
  terkemas (easylist.txt.gz 769.081 + easyprivacy.txt.gz 429.676).
- Harness JVM: subtitle SRT/VTT 17 cek PASS; arsip 29/29 PASS
  (daftar ZIP/TAR.GZ, zip-slip ditolak, ekstrak terpilih);
  adblock 40 tes PASS (domain, @@, $domain=, kosmetik+#@#, daftar
  asli), parse penuh EasyList ±0,9–2,2 dtk + EasyPrivacy ±0,6–0,9 dtk
  di background VM, cocok ±0,19 ms/request.
- **Belum teruji di HP asli**: pemutar (codec/gesture/background
  audio), ekstrak MediaStore file besar, parse+injeksi adblock di
  A56, dan rasa animasinya perlu tes Nata.

# BUILD-RESULT — ApexDM v1.2.1

- **Selesai:** 20 Des 2026 **14:57 WIB** (build ulang bersih setelah semua perbaikan masuk).
- **APK:** `ApexDM-v1.2.1.apk` — **2.039.936 byte (±1,95 MB)**
- **SHA-256:** `2cdd8324ac6aa262ea3198ee295e4c0d38a8abee65ecaa38aec578c70748150f`
- **Package/versi:** `com.apexdm.app`, versionName 1.2.1, versionCode 6, izin tidak berubah, keystore sama persis v1.2.0 (digest signer identik `4ef706ce…`), install menimpa, data utuh.
- **Verifikasi:** build bersih `./build.sh` sukses, `apksigner verify` Verifies v3 1 signer digest sama v1.2.0, `zipalign -c -p 4` OK, badging 1.2.1/6 izin sama. Belum teruji di A56 — checklist tes ulang di laporan.

## Akar bug ghosting (video tes v1.2.0 di A56)

Bukan tumpukan halaman: `render()` memang hanya memasang satu halaman. Akarnya animasi posisi/skala pada view berlatar transparan: `Ui.screenIn` mem-fade+scale SELURUH layar (0,985→1) dan `Ui.enter` menggeser kartu/chip (translationY) di atas latar transparan, meninggalkan jejak teks dobel/bergeser di A56 (judul "Pengaturan" menimpa "Download", label switch dobel). Animator lama juga tidak dibatalkan sebelum render ulang dan pill nav dianimasikan ulang tiap `buildNav()`.

## Perbaikan v1.2.1

- Transisi halaman dimatikan total (`screenIn` kini hanya reset transformasi); halaman baru tampil seketika.
- `Ui.enter` hanya fade, tanpa translation/scale; cancel + reset sebelum mulai, alpha dipastikan 1 di akhir.
- `render()`: batalkan animator seluruh pohon halaman lama + reset transformasi sebelum dilepas, halaman baru berlatar buram (`p.background`), `content` berlatar buram, invarian `check(content.childCount == 1)`.
- Pill nav tidak lagi dianimasikan; switch `jumpDrawablesToCurrentState()` agar keadaan konsisten.
- Splash: tema `values-v31` splash background selaras tema + ikon launcher; `Adblock.init` dipindah setelah UI tampil (parse filter memang sudah di background thread).
- Kunci daftar tersembunyi dua tahap: sidik jari/wajah dulu (BIOMETRIC_WEAK saja + tombol "Pakai PIN"), PIN/password hanya fallback eksplisit, lockout, atau biometrik belum terdaftar/tidak tersedia — dengan dialog penjelasan jujur kenapa PIN yang diminta. Callback sukses dijaga di UI thread + activity tidak finishing/destroyed.
- Penangkap log crash: uncaught handler menulis `filesDir/crash.txt`; Pengaturan > Tentang > "Log crash terakhir" (muncul bila ada) untuk lihat/salin/hapus log.
- Adblock tidak diubah (terbukti jalan di HP: 114.187 aturan, 62 diblokir).

---

# BUILD-RESULT — ApexDM v1.2.2

- **Selesai:** 20 Des 2026 **15:08 WIB** (build bersih `./build.sh`).
- **APK:** `ApexDM-v1.2.2.apk` — **2.039.936 byte (±1,95 MB)**
- **SHA-256:** `ea70c201f20d957991b1b2afc1f90fb94e7aa79eabd6464678e4a42b3d67e816`
- **Package/versi:** `com.apexdm.app`, versionName 1.2.2, versionCode 7,
  minSdk 29, targetSdk 34, keystore sama persis v1.2.1 (digest signer
  identik `4ef706ce…`), install menimpa, data utuh.
- **Belum diupload ke GitHub** (parent push+release).

## Crash yang diperbaiki (log asli Galaxy A56, 20 Des 2026 15:03 WIB)

`SecurityException: Must have USE_BIOMETRIC permission` di
`BiometricManager.canAuthenticate()` dari `openHiddenList()` saat chip
Tersembunyi diketuk. Klaim lama "BiometricPrompt framework tidak butuh
USE_BIOMETRIC" SALAH untuk `canAuthenticate()`; catatan v1.1.0 di atas
sudah dikoreksi.

## Perbaikan v1.2.2

- Manifest: tambah `USE_BIOMETRIC` (izin normal, tanpa prompt runtime).
  `USE_FINGERPRINT` TIDAK ditambah: minSdk 29, izin itu hanya relevan
  API <= 28.
- Semua panggilan biometrik dibungkus try/catch SecurityException +
  Exception: `canAuthenticate()` gagal -> dianggap biometrik tidak
  tersedia -> dialog penjelasan -> PIN; `promptBiometricFirst()` gagal
  -> dialog penjelasan -> PIN; `promptDeviceCredential()` gagal ->
  toast jujur, daftar tetap terkunci. Tidak ada jalur crash.
  `explainThenPin()` juga dijaga activity finishing/destroyed.

## Audit izin vs API (seluruh aplikasi)

- INTERNET: download + WebView. ACCESS_NETWORK_STATE:
  ConnectivityManager (cek WiFi/jaringan). FOREGROUND_SERVICE +
  FOREGROUND_SERVICE_DATA_SYNC: DownloadService dataSync.
  POST_NOTIFICATIONS: notifikasi (diminta runtime). USE_BIOMETRIC:
  kunci daftar tersembunyi (baru v1.2.2).
- Tanpa izin khusus (benar di API 29+): MediaStore file milik sendiri
  (Download/ApexDM), clipboard saat aplikasi di depan, AudioManager +
  MediaSession pemutar, KeyguardManager.isDeviceSecure, StatFs.
- Tidak dipakai sama sekali: kamera, mikrofon, lokasi, kontak, SMS,
  alarm eksak, wake lock, overlay, install packages, all-files access.

## Verifikasi

- Build bersih sukses; `apksigner verify` Verifies v3, 1 signer, digest
  sama persis v1.2.1; `zipalign -c -p 4` OK; badging 1.2.2/7 dengan
  izin final: INTERNET, ACCESS_NETWORK_STATE, FOREGROUND_SERVICE,
  FOREGROUND_SERVICE_DATA_SYNC, POST_NOTIFICATIONS, USE_BIOMETRIC.
- Belum teruji di A56: prompt sidik jari setelah izin ditambah dan
  fallback PIN perlu tes Nata (checklist di laporan).
