# ÇiftBalon — iki dilli çizgi roman okuyucu (Android)

CDisplay tarzı, sade bir CBZ/CBR okuyucu. Tek farkı şu: İngilizce sayfayı okurken
**ekrana basılı tutarsan parmağının altındaki balonun Türkçesi görünür.** Parmağını kaldırınca
İngilizceye döner. İstersen tüm sayfayı Türkçeye de çevirebilirsin.

## Nasıl çalışıyor?

İngilizce ve Türkçe sürümlerde çizim aynıdır, değişen tek şey balonların içindeki yazıdır. Bu yüzden:

1. Basılı tuttuğun noktada İngilizce sayfadaki **beyaz/açık renkli alan** dolduruluyor (flood fill).
   Böylece balonun şekli çıkıyor. İçindeki harfler "delik" olarak kalıyor, bu delikler de dolduruluyor.
2. Türkçe sayfa İngilizce sayfanın üstüne **birebir oturtuluyor** (çözünürlükleri farklı olsa bile ölçekleniyor).
3. Türkçe sayfanın **sadece o balon şeklindeki kısmı** gösteriliyor.
4. Balon bulunamazsa (renkli/şeffaf balon, sayfa arka planına taşma gibi durumlarda) parmağının etrafında
   **yuvarlak bir mercek** açılıyor ve oradaki Türkçe görünüyor.

OCR, çeviri ya da internet gerekmiyor. Her şey telefonda, anında yapılıyor.

## Dosyaları nasıl koymalısın?

Bir klasöre (alt klasörler de olur) iki sürümü **aynı adla** koy, Türkçe olanın adına `TR` ekle:

```
Batman 001.cbz
Batman 001 [TR].cbz        ← "[TR]", "(TR)", "- Türkçe", "_tr", "TR_" … hepsi tanınır
```

Adlar uymuyorsa kütüphanede çizgi romana **uzun bas → "Türkçe eşini seç"** ile elle eşleştirebilirsin.

## Kullanım

| Hareket | Ne yapar |
|---|---|
| Ekranın sol %30'una dokun / sesi aç | Önceki sayfa |
| Ekranın sağ %30'una dokun / sesi kıs | Sonraki sayfa (genişliğe sığdırma açıksa önce aşağı kaydırır) |
| Ortaya dokun | Menü: sayfa çubuğu, **Sayfa: İngilizce/Türkçe**, sığdırma, sayfa kayması |
| **Basılı tut** | Varsayılan olarak **tüm sayfanın Türkçesi** (Türkçe moddaysan İngilizcesi); parmağını kaldırınca geri döner. Menüden "Basılı tut: Sadece balon" seçilirse yalnızca parmağın altındaki balon değişir |
| Çift dokun / iki parmak | Yakınlaştır |
| Yana kaydır | Sayfa çevir |

**Türkçe sayfa kayması:** Türkçe sürümde fazladan bir kapak ya da çevirmen sayfası varsa sayfalar
birbirini tutmaz. Menüdeki `−` / `+` ile bunu düzeltebilirsin. Ayar her çizgi roman için ayrı saklanır.

Kaldığın sayfa da her çizgi roman için ayrı hatırlanır.

## APK'yı nasıl alırsın?

**En kolay yol (bilgisayara bir şey kurmadan):**
1. GitHub'da yeni bir repo aç ve bu klasörün içeriğini yükle (`.github` klasörü de gitsin).
2. **Actions** sekmesinde "APK oluştur" otomatik olarak çalışır (birkaç dakika sürer).
3. Bitince alttaki **Artifacts** bölümünden `CiftBalon-apk` dosyasını indir, zip'i aç ve APK'yı telefona kur
   ("bilinmeyen kaynaklar" izni isteyecektir).

**Android Studio ile:** Klasörü *Open* ile aç. Gradle eşitlemesi bitince telefonunu bağla ve ▶ tuşuna bas.

## Bilinen sınırlar / sonraki adımlar
- CBR'de yalnızca RAR4 destekleniyor (RAR5 arşivlerini CBZ'ye çevirmek gerekiyor).
- Renkli, gradyanlı ya da çizgisi açık balonlarda mercek moduna düşebilir.
- Sağdan sola (manga) okuma, klasör olarak resim okuma, kapak küçük resimleri ve PDF henüz yok.
- İleride sadece İngilizce olan çizgi romanlar için telefonda OCR ve çeviri eklenebilir.
