# Daftar filter adblock ApexDM

ApexDM menyertakan dua daftar filter publik di
`app/src/main/assets/filters/` (terkompresi gzip) dan memperbaruinya
secara senyap paling sering seminggu sekali dari sumber yang sama.
Hasil update disimpan di penyimpanan internal aplikasi
(`filesDir/filters/`) dan mengalahkan daftar bawaan bila lebih baru
dan lolos pemeriksaan kewajaran (judul cocok, >10.000 aturan,
panjang unduhan sesuai `Content-Length`).

## Sumber

| Daftar | URL utama | Mirror update | File bawaan |
|---|---|---|---|
| EasyList | https://easylist.to/easylist/easylist.txt | https://easylist-downloads.adblockplus.org/easylist.txt | `easylist.txt.gz` |
| EasyPrivacy | https://easylist.to/easylist/easyprivacy.txt | https://easylist-downloads.adblockplus.org/easyprivacy.txt | `easyprivacy.txt.gz` |

Halaman proyek: https://easylist.to/ — laporan iklan yang belum
terblokir lewat forum https://forums.lanik.us/ atau
easylist@protonmail.com (sesuai header daftar).

## Lisensi

EasyList dan EasyPrivacy berlisensi ganda (dual licence), sebagaimana
dinyatakan di halaman lisensi resmi
https://easylist.to/pages/licence.html (diakses 20 Desember 2026)
dan dirujuk dari header setiap daftar (`! Licence: ...`):

> Unless otherwise noted, the contents of the EasyList repository
> (https://github.com/easylist) is dual licensed under the GNU
> General Public License version 3 of the License, or (at your
> option) any later version, and Creative Commons
> Attribution-ShareAlike 3.0 Unported, or (at your option) any later
> version. You may use and/or modify the files as permitted by
> either licence; if required, "The EasyList authors
> (https://easylist.to/)" should be attributed as the source of the
> material.

Artinya daftar ini dipakai dengan atribusi kepada **The EasyList
authors (https://easylist.to/)** di bawah salah satu dari:

- GNU General Public License v3 atau versi sesudahnya, atau
- Creative Commons Attribution-ShareAlike 3.0 Unported
  (CC BY-SA 3.0) atau versi sesudahnya.

File daftar disertakan apa adanya (hanya dikompresi gzip); header
judul, versi, dan lisensi di dalam file tidak diubah.

## Daftar bawaan saat ini

Diunduh 20 Desember 2026. Catatan: unduhan langsung dari
easylist.to terpotong berulang kali di jaringan saat pengambilan
(curl error 18, transfer closed), jadi salinan bawaan diambil dari
mirror resmi Adblock Plus di atas dan diverifikasi utuh terhadap
`Content-Length` server. Aplikasi sendiri mencoba URL utama dulu,
baru mirror, setiap update.

| Daftar | Versi header | Terakhir diubah (header) | Ukuran mentah | Ukuran gzip | Baris |
|---|---|---|---|---|---|
| EasyList | 202612200632 | 20 Dec 2026 06:32 UTC | 2.186.723 byte | 769.081 byte | 83.552 |
| EasyPrivacy | 202612200632 | 20 Dec 2026 06:32 UTC | 1.457.994 byte | 429.676 byte | 54.768 |

SHA-256 file mentah (sebelum gzip):

- EasyList: `097ea28f2a8f1dce09719751c69246a122a652ee52e101dddddc7054b66b49b3`
- EasyPrivacy: `4c91daa85a087e06da81e9e5cbb594661468fc7885bfc758bc4cc34bb9ed02d4`

SHA-256 file gzip di assets:

- `easylist.txt.gz`: `90177ce360ef161aab63f10198b0e3d2a749dbbb826e0158ef9718dc5656533a`
- `easyprivacy.txt.gz`: `99dc1fc608409a049f9fb0e8406ace80837c34245c05ddfe811421145de9926d`

## Jumlah aturan yang dipakai mesin ApexDM

Dihitung oleh parser `AdblockCore` (aturan yang dilewati aman tidak
dihitung sebagai aturan aktif):

| Daftar | Jaringan (blokir) | Pengecualian `@@` | Kosmetik `##` | Dilewati aman |
|---|---|---|---|---|
| EasyList | 54.315 | 543 | 23.364 | 4.583 |
| EasyPrivacy | 53.211 | 862 | 2 | 10 |

Yang dilewati aman antara lain: aturan regex `/.../`, kosmetik
prosedural `#?#` dan selector `:has(`/pseudo prosedural, aturan
yang hanya berlaku `$popup`/`$document`, serta aturan non-blokir
(`$redirect=`, `$csp=`, `$removeparam=`, `$generichide`, dll).
Selector kosmetik generik yang diinjeksi per halaman dibatasi
2.000 terpendek (paling umum) ditambah semua selector per-domain
situs tersebut; pengecualian `#@#` dihormati.

Selain kedua daftar di atas, ApexDM punya daftar host bawaan kecil
di dalam kode (`Adblock.kt`) yang aktif seketika sebelum daftar
selesai dimuat, dan tetap menghormati file hosts hasil update versi
lama (`adblock_hosts.txt`, dahulu dari https://adaway.org/hosts.txt)
bila masih ada di perangkat.
