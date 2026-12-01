# AutoLedger R8 / ProGuard 混淆与裁剪规则
# 目标：极致裁剪未使用的 Compose / Material / Kotlin / OkHttp / MLKit 代码与资源，
# 同时严格保护 Android 组件、WorkManager、离线中文 OCR、网络与系统反射调用。

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# 1. Android 四大组件与 Manifest 注册类（AAPT2 已自动生成规则，此处显式兜底）
-keep class com.autoledger.AutoLedgerApp { *; }
-keep class com.autoledger.MainActivity { *; }
-keep class com.autoledger.QuickPurposeActivity { *; }
-keep class com.autoledger.OtpQuickPullActivity { *; }
-keep class com.autoledger.service.PickupLiveService { *; }
-keep class com.autoledger.service.PaymentAccessibilityService { *; }
-keep class com.autoledger.service.PaymentNotificationListenerService { *; }
-keep class com.autoledger.service.BankSmsReceiver { *; }
-keep class com.autoledger.service.BootReceiver { *; }
-keep class com.autoledger.notification.NotificationActionReceiver { *; }

# 2. WorkManager 通过反射实例化 Worker 构造函数
-keep class com.autoledger.service.SyncWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# 3. 平台隐藏 API 反射与焦点通知 / 超级岛工具类
-keep class com.autoledger.notification.HyperFocusHelper { *; }
-keep class com.autoledger.notification.LedgerNotificationHelper { *; }

# 4. MLKit 离线中文 OCR 与 Play Services 底层 JNI / 反射桥接
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# 5. OkHttp 4 / Okio（Android 上不依赖 Conscrypt/BouncyCastle/OpenJSSE）
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.lang.invoke.StringConcatFactory

# 6. Kotlin Coroutines 内部并发字段（部分使用 VarHandle / AtomicFieldUpdater 反射）
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**
