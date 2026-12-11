# Retrofit API rozhraní — anotace a názvy metod musí přežít minifikaci.
-keep interface cz.bazar.android.api.BazarApi { *; }

# Gson (JsonObject) — reflektivní přístup k typům v knihovnách řeší jejich vlastní rules;
# tady jen jistota pro modely, které aplikace předává.
-keep class com.google.gson.JsonObject { *; }

# OkHttp platformní pravidla (TLS, connection pool) — ponechat výchozí chování.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
