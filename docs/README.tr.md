# Galaxy Adaptive Bar

[日本語](../README.md) · [English](../README.en.md) · [한국어](README.ko.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · **Türkçe** · [Español](README.es.md)

Galaxy Adaptive Bar, değişen arka planlara karşı okunabilirliği korumak için Galaxy durum çubuğu metin ve simgelerini siyah ile beyaz arasında otomatik değiştiren bir Vector modülüdür.

Yenilenen ayar ekranları tüm mevcut özellikleri korur ve tutarlı Material 3 tasarımını kullanır. Android 16 ve sonrasında ayarlar **Renkler**, **Görünüm ve hareket**, **Durum** ve **Hakkında** sekmelerinde yer alır.

**Standart durum çubuğuna dönmek için herhangi bir sekmenin üstündeki “Galaxy Adaptive Bar’ı etkinleştir” anahtarını kapatın.** Tercihleriniz korunur; tekrar açtığınızda düzenlemeye devam edebilirsiniz.

## Gereksinimler

Android 15 (`minSdk 35`) veya üzerini gerektirir ve Android 17 (`targetSdk 37`) sürümünü hedefler. Root yetkili 64 bit Galaxy cihaz (`arm64-v8a`) ve libxposed API 102 destekli Vector gerekir.

| Sistem | Kullanılabilir özellikler |
| --- | --- |
| Android 15 / One UI 7 | Bildirim simgesi düzeltme. Renkler, Durum ve Hakkında olmak üzere 3 sekme bulunur. |
| Android 16 / One UI 8 | Uyarlanabilir renkler, bildirim simgesi düzeltme, pil yüzdesi denetimleri ve One UI Ana Ekran animasyon takibi |
| Android 17 / One UI 9 | Tüm Android 16 özelliklerine ek olarak şarj animasyonunda görünürlük, kamera/mikrofon göstergesi hareketi ve ağ hızı satır aralığı ayarı |

## Kurulum ve güncelleme

1. [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) veya [GitHub Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases) üzerinden imzalı sürüm APK’sını kurun. Güncellemeleri üzerine kurduğunuzda ayarlar korunur.
2. Modülü Vector’da etkinleştirin ve SystemUI ile One UI Ana Ekran’ı seçin (One UI 7’de yalnızca SystemUI).
3. İlk kurulum veya güncelleme sonrasında uygulamayı bir kez açın ve seçili hedefleri yeniden yükleyin. SystemUI için [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) kullanabilirsiniz. Ardından kilit açmanız gerekebilir.
4. Sekmelerin üstündeki ana anahtarı açın. Normal ayar değişiklikleri yeniden yükleme gerektirmez.

Sistem veya hedef uygulama güncellemesinden sonra bir özellik çalışmazsa Galaxy Adaptive Bar’ı açın, hazırlık bitince ilgili uygulamayı yeniden açın. Başka bir OneUI Mods uygulaması gerekmez.

## Renkler

One UI 7’de bildirim simgesi düzeltme yöntemini (**Uygulama adı harfleri** veya **Tek renk simge**) buradan seçebilirsiniz. Android 16 ve sonrasında bu ayar **Görünüm ve hareket** altındadır.

Android 16 ve sonrasında önizlemeye dokunarak beyaz, siyah, bölünmüş veya çizgili test arka planlarını açıp gerçek saat ve simgeleri kontrol edebilirsiniz.

- **Karakter bazlı** (varsayılan): tarih ve saatteki her karakter arkasındaki arka plana göre renklenir.
- **Bölüm bazlı**: tarih ve saate birer tek renk verir; ayrım algılanamayan biçimlerde tüm gösterim tek renk olur.
- **Otomatik**: yalnızca okunabilirliği artırdığı yerlerde karakter bazlı moda geçer, arka plan sabitlenince bölüm bazlı moda döner.

**Renklendirilecek öğeler** altında tarih ve saat, bildirim simgeleri, ağ/durum simgeleri ile pil ve yüzdeyi ayrı ayrı seçebilirsiniz. Taşma noktası bildirim simgelerini izler. Pil yüzdesi ve şarj simgesi, daha iyi kontrast için hem arka plana hem de pil dolgusuna uyum sağlar.

**Gelişmiş ayarlar** bölümünde geçiş süresi, maksimum yenileme hızı, arka plan analizi ve titreme azaltma ayarlanabilir; kapalıyken de geçerli değerler görünür. Deneysel 30 Hz seçeneği sistem yükünü ve pil tüketimini artırır. Ekran kapalı veya kilitliyken arka plan örneklemesi durur, boşta gereksiz IPC ve değişmeyen karelerin yeniden işlenmesi atlanır. Sabit arka planlarda, güç tasarrufunda veya korumalı ekranlarda yakalama aralığı kademeli olarak uzatılır (en fazla 2 saniye).

## Görünüm ve hareket

### Pil

Yalnızca simge modu durum çubuğu ve hızlı panel için ayrı ayrı ayarlanabilir. **Durum çubuğunda yalnızca simge görüp paneli indirince yüzdeyi görmek için sadece “Durum çubuğu”nu seçin.**

- **Durum çubuğu**: ana ekran, uygulamalar ve kilit ekranı.
- **Hızlı panel**: hızlı panel ve bildirim gölgesi üst kısmı.

Yalnızca simge seçilen yerlerde şarj ve güç tasarrufu simgeleri pil göstergesinin ortasında görünür; şarj başlangıç animasyonu sırasında da yüzde gizli kalır.

Android 17’de **Şarj animasyonu sırasında durum çubuğunu göster** varsayılan olarak açıktır. Saat ve bildirimler görünür kalırken çevredeki simgeler büyüyüp küçülen pille birlikte hareket eder.

### Animasyonlar ve takip

Durum çubuğu, uygulama açma/kapatma, Son Kullanılanlar, yarım kalan hareketler ve Home Up ayarlarında One UI Ana Ekran’ı takip eder.

Android 17 dikey ekranda sağdaki simgeleri kamera ve mikrofon göstergeleri için kaydırabilir, yeşil noktayı biraz büyütebilirsiniz. Alan daraldığında standart düzene dönme seçeneğini kapatırsanız simgeler çakışabilir.

### Simgeler ve ağ hızı

Bildirim simgesi düzeltme yöntemini seçin. Android 17’de **Renkler** altında **Ağ ve durum simgeleri** seçiliyse ağ hızı değeri ile birimi arasındaki satır aralığını ayarlayıp standart aralığa sıfırlayabilirsiniz.

## Durum ve sorun giderme

**Durum** sekmesinde modül durumunu ve root erişimini denetleyebilir, **Ayrıntılı durum** üzerinden raporu kopyalayabilirsiniz. Android 16+ **Geliştirici ve test araçları** test arka planları ve siyah-beyaz saat testi sunar. Arka plan görüntüleri yalnızca **Tanılama günlüklerini ve arka plan görüntüsünü kaydet** açıkken kaydedilir.

### Çökme koruması

CrashGuard, arka plan ANR olaylarını çökme sayısına dahil etmez ve modül ya da hedef uygulama güncellendiğinde korumayı otomatik sıfırlar.

Ana anahtar çökme koruması uyarısıyla kilitlenirse nedeni giderdikten sonra **Durum → Çökme koruması** bölümünden sıfırlayın (yeniden yükleme root gerektirir). Sıfırlama beklemedeyse cihazı yeniden başlatıp ana anahtarı yeniden açın. Tamamen kapatmak için Vector’da devre dışı bırakıp hedefleri yeniden yükleyin.

### Uyumluluk ve hafiflik

SystemUI ve One UI Ana Ekran sürüm farklılıklarına uyum sağlamak için gerekli sınıf ve yöntemler DexKit ile dinamik olarak bulunur; çökme koruması ve deoptimizasyon ortak `xposed-runtime-kit` ile yürütülür. Hedef dışı yardımcı işlemlerden modül anında ayrılır.

Sürüm APK’sı yalnızca `arm64-v8a` destekler; R8 kod/kaynak küçültme, yalnızca desteklenen 10 dil kaynağını koruma ve gereksiz meta verileri dışlama sayesinde APK boyutu ve DEX bellek kullanımı düşük tutulur.

## Hakkında

### Uygulama ayarları

- **Uygulama dili**: sistem varsayılanını izleyebilir veya desteklenen 10 dilden biri seçilebilir.
- **Tema**: Otomatik, Açık ve Koyu seçeneklerini sunar.
- **Material You**: desteklenen cihazlarda varsayılan olarak açıktır ve duvar kağıdından dinamik renk uygular; kapalıyken standart mavi tema kullanılır.
- **Cihaz açılışında otomatik başlat**: varsayılan olarak açıktır ve yeniden başlatma sonrası ilk kilit açmada ayarları hazırlar; kapalı olsa bile hedef uygulama açıldığında ayarlar uygulanır.

### Lisanslar

**Hakkında → Lisanslar** ekranı uygulamanın [MIT lisansını](../LICENSE) ve açık kaynak kitaplıklarını tam ekran listede sunar; ad, kimlik, lisans veya sürüme göre arayıp metni kopyalayabilirsiniz.

## Desteklenen diller

Uygulama arayüzü ve ayar ekranları şu 10 dili destekler:

- 日本語 / English / 한국어 / 简体中文 / 繁體中文 / Русский / Português (Brasil) / Bahasa Indonesia / Türkçe / Español

Dili doğrudan uygulama içindeki **Hakkında → Uygulama dili** seçicisinden değiştirebilir veya Android 13+ uygulama bazlı dil ayarlarını (**Ayarlar → Uygulamalar → Galaxy Adaptive Bar → Dil**) kullanabilirsiniz.

## Sınırlamalar ve destek

Tek ekran ve dikey yönelim için tasarlanmıştır. Yatay mod, bölünmüş ekran, DeX ve bazı Home Up efektlerinde farklı davranabilir. Korumalı ekranlarda veya analiz edilemeyen arka planlarda standart renkler kullanılır.

Sorunları cihaz modeli, OS/uygulama sürümleri ve yeniden oluşturma adımlarıyla [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues) üzerinden bildirin.

Galaxy Adaptive Bar resmi bir Samsung uygulaması değildir.

[OneUI Mods uygulama kataloğu](https://github.com/OneUI-Mods)

## Geliştirmeye destek olun

Bu projeyi yararlı bulduysanız çalışmalarıma [GitHub Sponsors](https://github.com/sponsors/ryuya0124) üzerinden destek olabilirsiniz.

[![Geliştirmeye destek olun](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
