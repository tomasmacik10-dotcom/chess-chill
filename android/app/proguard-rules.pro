# Vlastny kod nechat bez zmeny - je maly a hlasenia v zazname (logcat) maju pravdive mena
-keep class app.chesschill.** { *; }
# rozhrania, cez ktore s balickom hovori Chrome (Kanal)
-keep class android.support.customtabs.** { *; }
