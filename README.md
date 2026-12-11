# Catatan Melayang (Floating Notes)

Aplikasi Android berisi satu catatan yang melayang di atas aplikasi lain (mis. Brave)
tanpa mengambil fokus aplikasi di bawahnya.

## Cara kerja fokus
- Jendela catatan dibuat dengan `FLAG_NOT_FOCUSABLE` + `FLAG_NOT_TOUCH_MODAL`, jadi
  keyboard & fokus tetap milik aplikasi di bawah, dan sentuhan di luar catatan diteruskan ke sana.
- Saat kolom catatan diketuk, catatan sementara jadi fokus agar keyboard muncul.
- Ketuk di luar catatan atau tekan Back → fokus kembali ke aplikasi di bawah.
- Catatan tersimpan otomatis (SharedPreferences).

## Build APK lewat GitHub (bisa dari HP)
1. Buat repo baru di GitHub, upload semua isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions** → workflow **Build APK** berjalan otomatis.
3. Setelah selesai, unduh artifact **FloatingNotes-apk** (zip berisi `app-debug.apk`).

## Build dengan Android Studio
Buka folder ini → tunggu Gradle sync → Build > Build APK(s).

## Pemakaian
1. Buka aplikasi → "Izinkan tampil di atas aplikasi lain" → aktifkan.
2. "Tampilkan catatan melayang" → muncul gelembung 📝.
3. Ketuk gelembung untuk membuka catatan; geser lewat header; ubah ukuran dari pojok ◢;
   tombol — untuk mengecilkan, ✕ untuk menutup.

## Tab Web: lihat website & ekspor teks
1. Di panel, ketuk tab **🌐 Web**, ketik alamat (atau kata kunci untuk dicari di Google), ketuk **Buka**.
2. Ekspor semua teks halaman lewat tombol di bawah:
   - **➕ Catatan** — ditambahkan ke catatan
   - **📋 Salin** — ke clipboard
   - **💾 .txt** — disimpan di `Download/CatatanMelayang/`
   - **📤 Bagikan** — kirim ke aplikasi lain
