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

# Native methods
# https://www.guardsquare.com/en/products/proguard/manual/examples#native
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# App
-keep class me.zhanghai.android.files.** implements androidx.appcompat.view.CollapsibleActionView { *; }
-keep class me.zhanghai.android.files.provider.common.ByteString { *; }
-keep class me.zhanghai.android.files.provider.linux.syscall.** { *; }
-keepnames class * extends java.lang.Exception
# For Class.getEnumConstants()
-keepclassmembers enum * {
    public static **[] values();
}
-keepnames class me.zhanghai.android.files.** implements android.os.Parcelable
-keep class me.zhanghai.android.files.provider.nfs.client.NfsNative { *; }

# Media3
# AudioMetadataPlayer finds these two events of Player.Listener by their names. R8 renames them
# otherwise (the release had onMediaMetadataChanged as "C"), and the player would pass the events
# on unmerged: no file name and no folder cover. .github/scripts/check-r8-listener-names.sh checks
# the mapping of the release smoke test for it.
-keepclassmembernames interface androidx.media3.common.Player$Listener {
    void onMediaMetadataChanged(androidx.media3.common.MediaMetadata);
    void onMediaItemTransition(androidx.media3.common.MediaItem, int);
}

# Apache FtpServer
-keepclassmembers class * implements org.apache.mina.core.service.IoProcessor {
    public <init>(java.util.concurrent.ExecutorService);
    public <init>(java.util.concurrent.Executor);
    public <init>();
}

# Bouncy Castle
# BouncyCastleProvider registers JCA services via reflection (<pkg><Alg>$Mappings and SPI classes).
# Keep only the algorithms used by SSHJ (SFTP) and MD4 for jcifs-ng (NTLM in SMB1 LAN discovery,
# which requests MD4 explicitly from BouncyCastleProvider); SMBJ uses direct lightweight
# org.bouncycastle.crypto references that R8 traces without keep rules.
-keep class org.bouncycastle.jcajce.provider.asymmetric.DH** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.dh.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.DSA** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.dsa.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.EC** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.ec.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.EdEC** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.edec.** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.RSA** { *; }
-keep class org.bouncycastle.jcajce.provider.asymmetric.rsa.** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.MD4** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.MD5** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA1** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA256** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA384** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA512** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.ChaCha** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.Poly1305** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.DESede** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.DES** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.Blowfish** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.PBEPBKDF2** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.OpenSSLPBKDF** { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.SCRYPT** { *; }
# BouncyCastleProvider replaces the "BC" provider of Android, so it must also offer the default
# keystore type of Android (BKS). Without it no TLS context can be created.
-keep class org.bouncycastle.jcajce.provider.keystore.BC { *; }
-keep class org.bouncycastle.jcajce.provider.keystore.BC$* { *; }
-keep class org.bouncycastle.jcajce.provider.keystore.bc.** { *; }

# SMBJ
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn sun.security.x509.X509Key

# SMBJ-RPC
-dontwarn java.rmi.UnmarshalException
