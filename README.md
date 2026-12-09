# Kamera Subtitr

Video yozayotganda gapirilgan so'zlarni ekranga jonli yozadi va videoga subtitr qilib qo'shadi.
Videoni, `.srt` subtitrni va `.txt` matnni telefonga saqlaydi (Movies/Kamera Subtitr va Download/Kamera Subtitr).

## APK olish (GitHub orqali, kompyutersiz)
1. GitHub'da yangi repository oching.
2. Shu papkadagi barcha fayllarni yuklang (`.github` papkasi ham bo'lsin).
3. **Actions** bo'limida "APK yig'ish" ishi o'zi boshlanadi (~5 daqiqa).
4. Tugagach, ishni oching, pastdagi **Artifacts** dan `KameraSubtitr-apk` ni yuklab oling, ichidagi `KameraSubtitr.apk` ni telefonga o'rnating.

## Android Studio orqali
Papkani Android Studio'da oching → Build → Build APK(s).

## Tuzilishi
- `app/src/main/assets/index.html` — kamera, subtitr chizish, video yozish (WebView).
- `app/src/main/java/.../MainActivity.java` — ruxsatlar, Android ovozni tanish (SpeechRecognizer), fayllarni saqlash.
