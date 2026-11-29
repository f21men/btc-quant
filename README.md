# TradF (Android)

Aplikasi pribadi untuk memantau BTCUSDT.P (Bitget) sesuai plan trading harian.

- Harga, candle 15m, dan tabel multi-timeframe (EMA50, RSI14, MACD) diambil langsung dari API publik Bitget. Tidak memakai API key dan tidak bisa membuka order.
- Sekitar 40 detik setelah setiap candle 15m close, aplikasi mengecek semua kriteria setiap setup, walaupun aplikasi sedang ditutup.
- Notifikasi dikirim sekali per candle hanya kalau **semua** kriteria terpenuhi. Notifikasi juga dikirim kalau setup batal (candle 1H close melewati batas batal).
- Plan harian berupa JSON yang ditempel di bagian **Plan (JSON)**, tidak perlu build ulang.

## Install
1. Buka tab **Releases** di repo ini lewat HP, lalu unduh `TradF-N.apk` yang terbaru.
2. Buka file tersebut dan izinkan "Install dari sumber ini" jika diminta.
3. Buka aplikasi, lalu izinkan **notifikasi**. Tekan **Jalan di latar (baterai)** dan pilih *Izinkan*/*Tidak dibatasi*.
4. Tekan **Tes notifikasi** untuk memastikan notifikasi muncul.

Versi baru bisa dipasang menimpa versi lama. Plan yang tersimpan tetap ada.

## Kriteria (per setup)
| Kriteria | Short | Long |
|---|---|---|
| Harga di zona | high candle masuk zona, belum kena SL | low candle masuk zona, belum kena SL |
| Candle 15m reject close | merah, close < `confirm`, ekor atas ≥30% range | hijau, close > `confirm`, ekor bawah ≥30% range |
| RSI 1H | > `rsiMin` (30) | < `rsiMax` (70) |
| Volume | ≥ `volMult` × rata-rata 20 (wajib hanya jika `needVol: true`) | sama |
| Belum lari | harga sekarang ≤ `maxRun` dari entry | sama |
| Klaster likuidasi tersapu (opsional `sweep`) | high 6 candle terakhir ≥ `sweep` | low ≤ `sweep` |
| Konfirmasi 1H (opsional) | `pre1hCloseBelow` | `pre1hCloseAbove` |
| Batal | `cancel1hCloseAbove` | `cancel1hCloseBelow` |

Bukan saran keuangan.

## Plan otomatis
Aplikasi mengambil `plan.json` dari repo ini saat dibuka dan setiap kali pengecekan latar berjalan (sekitar 15 menit sekali). Kalau nilai `updated` berubah, plan baru langsung aktif dan muncul notifikasi "Plan baru". Mengubah `plan.json` tidak memicu build APK ulang.
Repo harus **public** supaya file ini bisa dibaca tanpa kunci.
