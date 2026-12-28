# What R8 has to leave alone in release and daily builds. Most libraries bring rules of
# their own; smbj, and what it uses, don't. After changing this or a library, test an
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

# Slapster's code is public, so crash reports may say where they come from.
-keepattributes SourceFile,LineNumberTable
