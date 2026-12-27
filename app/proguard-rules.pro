# Preserve readable stack traces, generics metadata, and @JavascriptInterface annotations
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,JavascriptInterface

# 1. WebView JavaScript Bridge (invoked reflectively by Chromium WebView)
-keep class com.offlinebrouter.bridge.WebAppBridge { *; }
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# 2. Garmin FIT SDK (exact course-encoding classes, message definitions, and enums)
-keep class com.garmin.fit.BufferEncoder { *; }
-keep class com.garmin.fit.Encoder { *; }
-keep class com.garmin.fit.Factory { *; }
-keep class com.garmin.fit.Fit { *; }
-keep class com.garmin.fit.FitBaseType { *; }
-keep class com.garmin.fit.Mesg { *; }
-keep class com.garmin.fit.MesgDefinition { *; }
-keep class com.garmin.fit.Field { *; }
-keep class com.garmin.fit.FieldBase { *; }
-keep class com.garmin.fit.SubField { *; }
-keep class com.garmin.fit.Profile$** { *; }
-keep class com.garmin.fit.DateTime { *; }
-keep class com.garmin.fit.FileIdMesg { *; }
-keep class com.garmin.fit.CourseMesg { *; }
-keep class com.garmin.fit.LapMesg { *; }
-keep class com.garmin.fit.EventMesg { *; }
-keep class com.garmin.fit.RecordMesg { *; }
-keep class com.garmin.fit.CoursePointMesg { *; }
-keepclassmembers enum com.garmin.fit.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# 3. Embedded BRouter engine (uses reflection to bind .brf profile fields onto RoutingContext)
-keep class btools.router.** { *; }
-keep class btools.expressions.** { *; }
-keep class btools.mapaccess.** { *; }

# 4. Android entry points (explicit safeguard alongside merged aapt_rules.txt)
-keep class com.offlinebrouter.ui.MainActivity { *; }
-keep class com.offlinebrouter.data.RegionDownloadService { *; }
-keep class androidx.core.content.FileProvider { *; }
