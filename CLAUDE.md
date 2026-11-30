# TradF: catatan kerja

- `plan.json`: plan harian (setups, levels, alerts). APK dan TradF Web membacanya dari branch `main`. Field `updated` harus berubah setiap kali isinya berubah, karena APK hanya memuat plan baru kalau nilai ini berbeda. Push ke file ini tidak memicu build APK.
- APK: `app/` (Kotlin + `app/src/main/assets/index.html`). Setiap push ke `main` (kecuali plan.json, README, CLAUDE.md, web/) akan build APK dan merilisnya sebagai `build-N`.
- TradF Web: `web/shim.js` + `web/build.py`. Jalankan `python3 web/build.py` lalu publish `web/index.html` ke artifact `66b80a51-8ae1-4a51-8c2f-a75eb7e864ca` (claude.ai/artifact/DggYWHwm5GJFy5prxznAHo).
  - Database artifact: `trades/*` berisi jurnal trade (setup, side, entry, sl, size, status, exit, pnl, day, at). `snapshot/latest` berisi hasil cek kriteria terakhir.
- Data pasar: connector Bitget (`read`: getTickers, getKlineCandlestick). Timestamp candle dalam ms UTC; WITA = UTC+8.
- Aturan user: modal sekitar $24, risk $2,5 per trade, maksimal 2 trade per hari, berhenti di +$5 / −$5. Bias ditentukan dulu, baru cari setup. Selalu sertakan "bukan saran keuangan".
- `news.json`: agenda makro (events: ts dalam ms UTC, name, impact high/medium, info) dan berita (title, src, impact bear/bull/neutral). Tampil di APK dan web. Event berdampak tinggi memblokir setup selama ±15 menit dan memicu peringatan 30 menit sebelumnya.
- Analisa terjadwal berjalan pukul 07:11, 14:11, dan 20:11 WITA. Setiap sesi memperbarui plan.json dan news.json lewat connector GitHub.
