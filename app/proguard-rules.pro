# :core contributes its reflection and JNI rules to both release apps.
# MapLibre GL (native renderer via JNI + reflection) - parked-car map.
# ============================================================================
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# ============================================================================
# Play Services Wear Data Layer (key clone to the watch) - has consumer rules,
# dontwarn as a safety net.
# ============================================================================
-dontwarn com.google.android.gms.**

# ============================================================================
# Third-party native SDKs that MAY appear on the classpath in other build
# flavours (the stock app used these; openzeekr does not bundle them, so these
# are pure defensive dontwarns and are no-ops when the classes are absent).
# ============================================================================
-dontwarn com.here.**
-dontwarn com.unity3d.**
-dontwarn javax.naming.**
