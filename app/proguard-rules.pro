# Protobuf
-shrinkunusedprotofields

# Commons-compress
-dontwarn com.github.luben.zstd.**

# Shizuku activation: keep the client API and the private newProcess bridge
# called reflectively (Shizuku 13.1.5 marks newProcess private).
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Embedded Stellar service (started via app_process / libstellar.so)
-keep class roro.stellar.server.** { *; }
-keep class roro.stellar.StellarApiConstants { *; }
-keep class com.stellar.api.** { *; }
-keep class com.stellar.server.** { *; }
-keep class rikka.rish.** { *; }
-keep class rikka.hidden.** { *; }
-keep class dev.rikka.hidden.** { *; }
-keep class roro.stellar.shizuku.** { *; }
-keep interface moe.shizuku.server.** { *; }
-keep class moe.shizuku.server.** { *; }
-keepclassmembers class * implements android.os.Parcelable { public static final ** CREATOR; }
-keep class roro.stellar.server.StellarService { public static void main(java.lang.String[]); }
-keep class roro.stellar.server.bootstrap.ServerBootstrap { public static void main(java.lang.String[]); }
-keep class roro.stellar.server.userservice.UserServiceStarter { public static void main(java.lang.String[]); }
-keep class roro.stellar.server.daemon.StellarDaemon { public static void main(java.lang.String[]); }
-dontwarn dev.rikka.hidden.**
-dontwarn rikka.hidden.**
-dontwarn roro.stellar.**
