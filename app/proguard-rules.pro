# Aturan R8 aplikasi. Diperketat bersama P1/P2 saat serializer/Retrofit
# benar-benar dipakai; sejak P0 aturan berikut wajib dipertahankan.

# kotlinx.serialization: generated serializers tidak boleh di-strip/di-obfuscate
# sampai modelnya jelas tidak dipakai di runtime.
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations, AnnotationDefault

-keep @kotlinx.serialization.Serializable class * { *; }
-keep class *$$serializer { *; }
-keepclassmembers class * { @kotlinx.serialization.Serializable <fields>; }

# Retrofit interfaces (ditambahkan P1): jaga anotasi parameter/refleksi.
# Jaga nama package saja tidak cukup; perketat saat API interface dibuat.
