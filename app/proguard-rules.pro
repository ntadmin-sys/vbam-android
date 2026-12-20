# JNI：Java_com_vbam_player_NativeCore_* 由 VM 按名字查找，必须保留
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.vbam.player.NativeCore { *; }
-keep class com.vbam.player.GameKeys { *; }

# Compose / Kotlin 由 AGP 与 kotlinx 的 consumer rules 处理，无需额外规则
