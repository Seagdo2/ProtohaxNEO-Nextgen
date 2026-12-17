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
-renamesourcefileattribute null

# keep netty related classes
-keep class io.netty.** { *; }
-keep class org.cloudburstmc.netty.** { *; }
-keep @io.netty.channel.ChannelHandler$Sharable class *

-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class coelho.msftauth.api.** { *; }
#-keep class dev.sora.** { *; }
#-keep class org.cloudburstmc.** { *; }

# disable R8 warning for missing classes
-dontwarn **


# v1.4.0 release 体积压缩后保持运行时反射/序列化兼容
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, Exceptions
-keep class dev.sora.relay.** { *; }
-keep class org.cloudburstmc.protocol.bedrock.codec.** { *; }
-keep class org.cloudburstmc.protocol.bedrock.data.** { *; }
-keep class org.cloudburstmc.protocol.common.** { *; }
-keep class org.cloudburstmc.math.** { *; }
-keep class org.cloudburstmc.netty.** { *; }
-keep class io.netty.** { *; }
-keep class coelho.msftauth.** { *; }
-keep class com.google.gson.** { *; }
-keep class dev.sora.protohax.nethernet.** { *; }
