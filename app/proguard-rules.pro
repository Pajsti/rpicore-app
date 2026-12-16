# kotlinx.serialization: knihovna dodává vlastní R8 pravidla; navíc držíme serializery
# našich @Serializable tříd (EventStore), ať je R8 neodstraní při reflexním hledání.
-keepclassmembers @kotlinx.serialization.Serializable class cz.rpicore.app.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class cz.rpicore.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# OkHttp / Okio – volitelné platformy
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
