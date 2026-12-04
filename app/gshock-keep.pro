# GShockAPI 1.8.5 models and members used by reflection.
# Gson supplies consumer rules for its own internals.
-keep class org.avmedia.gshockapi.model.** { *; }
-keep class org.avmedia.gshockapi.io.TimeAdjustmentInfo { *; }
-keep @androidx.annotation.Keep class * { *; }
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <methods>;
}
-keepclasseswithmembers class * {
    @androidx.annotation.Keep <fields>;
}
