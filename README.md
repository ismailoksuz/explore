# Explorer İSO (Android)

GPS Logger benzeri kayıt uygulaması: Başlat / Duraklat / Bitir, ekran kapalıyken de kayıt (ön plan servisi),
GPX dosyalarını telefonda saklar ve tüm kayıtları tek haritada sarı çizgilerle gösterir.

## APK üretme (GitHub Actions)
1. Bu klasörü yeni bir GitHub reposuna yükle (ana branch: `main`).
2. Repoda **Actions → Build APK** çalışır (ya da "Run workflow").
3. Bitince çalıştırmanın altındaki **Artifacts → ExplorerISO-apk** dosyasını indir, içindeki `app-debug.apk`'yı telefona kur.
   (Telefonda "bilinmeyen kaynaklardan yüklemeye" izin vermen gerekir.)

## İlk kullanım
- Konum iznini **"Uygulamayı kullanırken"** olarak ver, bildirim iznine de izin ver.
- İlk kayıtta çıkan pil optimizasyonu penceresinde **Ayarla** de, kayıt kesintisiz sürsün.

## Dosyalar
Kayıtlar `Android/data/com.iso.explorer/files/gpx/` altında saklanır. Sağ üstteki **GPX** düğmesi hepsini paylaşır
(Drive, WhatsApp, e-posta, Dosyalar...).
