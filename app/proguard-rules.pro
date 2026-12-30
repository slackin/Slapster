# What R8 has to leave alone in release and daily builds. Most libraries bring rules of
# their own; smbj, what it uses, and JSch don't. After changing this or a library, test an
# optimized build against real servers, as mistakes only show up while the app runs.

# smbj tells itself about closed sessions and shares with MBassador, which finds the
# methods for it by their annotation.
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault,Signature
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class com.hierynomus.** {
    @net.engio.mbassy.listener.Handler <methods>;
}

# Parts of these libraries that only work on computers: filters for MBassador, logging in
# with Kerberos, and an exception for broken answers.
-dontwarn javax.el.**
-dontwarn org.ietf.jgss.**
-dontwarn java.rmi.UnmarshalException

# JSch has a list of names for every kind of encryption, key exchange and login, and looks up
# what it needs from it when it connects. It may only create most of them from its own
# package, so everything has to stay in there. Logging in with Kerberos is left out.
-keepnames class com.jcraft.jsch.**
-keep class com.jcraft.jsch.jce.** { <init>(); }
-keep class com.jcraft.jsch.bc.** { <init>(); }
-keep class com.jcraft.jsch.DH* { <init>(); }
-keep class com.jcraft.jsch.UserAuth* { <init>(); }
-keep class com.jcraft.jsch.CipherNone { <init>(); }
-keep class com.jcraft.jsch.jbcrypt.JBCrypt { <init>(); }
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**

# Slapster's code is public, so crash reports may say where they come from.
-keepattributes SourceFile,LineNumberTable
