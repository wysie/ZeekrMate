# :core contributes its reflection and JNI rules to both release apps.
-dontwarn com.google.android.gms.**

# ============================================================================
# Defensive dontwarns for native SDKs that may exist in other flavours (no-ops
# when the classes are absent, as they are in openzeekr).
# ============================================================================
-dontwarn com.here.**
-dontwarn com.unity3d.**
-dontwarn org.maplibre.**
-dontwarn javax.naming.**
