-dontobfuscate
-keepattributes SourceFile,LineNumberTable
-dontwarn org.jetbrains.annotations.**
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
