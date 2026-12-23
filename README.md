# Fotoğraflı Arama

Gözleri iyi seçmeyen büyükler için ana ekrana büyük fotoğraflı hızlı arama sayfaları koyan Android uygulaması. Fotoğrafa dokununca arar.

**[APK'yı indir](https://github.com/kord0n/foto-arama/releases/latest/download/fotografli-arama.apk)** (Android 12 ve üzeri)

- Her ana ekran sayfasında 6 ya da 4 büyük kare fotoğraf, istediğiniz kadar sayfa
- Sayfalar rehber gruplarından (Google Kişiler etiketleri dahil) ya da elle seçilen kişilerden oluşur
- Rehberde ad, numara, fotoğraf veya grup değişince ana ekran kendiliğinden yenilenir
- Adlar telefonun yazı boyutundan etkilenmeden kutuya sığan en iri boyda yazılır
- Yeni sürüm uygulamadaki Güncelle düğmesiyle ya da telefon şarjdayken kendiliğinden kurulur
- Panelde değiştirilen ad ve fotoğraf isterseniz telefon rehberine de yazılır
- İsterseniz sayfalar web panelinden yönetilir; açılmadıkça bilgiler telefonda kalır

## Web paneli

Panel: https://kord0n.github.io/foto-arama/

Telefon ile panel, sizin açtığınız ücretsiz bir Firebase projesi üzerinden haberleşir. Rehber ve fotoğraflar telefonda AES-256 ile şifrelenir, Firebase yalnızca şifreli veriyi görür. Anahtar, telefonda görünen 16 karakterlik koddan üretilir.

1. https://console.firebase.google.com adresinde bir proje açın.
2. Firestore Database bölümünde `(default)` adlı bir veritabanı oluşturun (Standard, production mode).
3. Rules sekmesine [firestore.rules](firestore.rules) dosyasının içeriğini yapıştırıp yayınlayın.
4. Telefondaki uygulamada Web'den yönetim bölümüne proje kimliğini yazıp Bağla'ya dokunun.
5. Panele proje kimliğini ve telefonda çıkan kodu yazın.

Telefon değişiklikleri yaklaşık 15 dakikada bir alır. Yerel deneme: `python3 araclar/deneme-sunucu.py`
