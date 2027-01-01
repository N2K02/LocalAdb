# Keep updater DTOs and serializers handled by the library's consumer ProGuard rules.
-keepattributes Signature,*Annotation*

# app_process starts this exact class from the manager APK, outside app code references.
-keep class moe.shizuku.starter.ServiceStarter {
    public static void main(java.lang.String[]);
}

# Shizuku instantiates the diagnostic helper with its public no-argument constructor.
-keep class dev.n2k02.localadb.LocalHelperService { public <init>(); }
# The dedicated direct APK Shizuku service is instantiated reflectively.
-keep class dev.n2k02.localadb.DirectApkInstallService { *; }

# WorkManager uses Room's reflective generated database factory during AndroidX
# Startup ContentProvider initialization, before our Activity is created.
# Without these rules a minified release may remove the no-arg constructor:
# java.lang.NoSuchMethodException: androidx.work.impl.WorkDatabase_Impl.<init> []
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
}

# Preserve the same constructor contract for any other generated Room databases.
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
}

# Original Rust scalar lifecycle JNI; keep exact native entrypoint in release.
-keepclasseswithmembers,includedescriptorclasses class dev.n2k02.localadb.NativeShizukuLifecycle {
    native <methods>;
}


# Original captured approval identity retained across configuration changes;
# the model is not persisted and cannot restore a stale external request.
-keep class dev.n2k02.localadb.ShizukuApprovalSessionModel { public <init>(); }

# Numeric Rust command-ranking kernel, independent of privileged execution.
-keepclasseswithmembers,includedescriptorclasses class dev.n2k02.localadb.NativeCommandRank {
    native <methods>;
}
