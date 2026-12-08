# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# IDUCar Android Auto PROJECTION (T1): the unpublished aauto.aar SDK and the
# legacy android.support.car/gms.car classes are reached by the Android Auto
# host through reflection, Binder callbacks and manifest-declared component
# names, so R8 must neither rename nor strip them. The projection package is
# the app-side entry point declared in the merged manifest; its class names
# must survive as written there. The -dontwarn lines cover the optional
# platform classes the 2019 SDK references but our app never links against.
-keep class com.google.android.apps.auto.sdk.** { *; }
-keep class com.google.android.gms.car.** { *; }
-keep class android.support.car.** { *; }
-keep class com.idupi.app.iducar.projection.** { *; }
-dontwarn com.google.android.apps.auto.sdk.**
-dontwarn com.google.android.gms.car.**
-dontwarn android.support.car.**
-dontwarn com.idupi.app.iducar.projection.**
