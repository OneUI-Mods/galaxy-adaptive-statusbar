# ==============================================================================
# galaxy-adaptive-statusbar R8 Full Mode 最適化ルール
# ==============================================================================

# 積極的なインライン化・アクセス最適化を有効化
# 連携モジュールのスタックトレース判定（net.ryuya_dev.galaxybar.）を保つため自パッケージ配下へ集約する
-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'net.ryuya_dev.galaxybar.o'

# Vector (libxposed API 102) のエントリーポイントとライフサイクルメソッドを保持
-keep class net.ryuya_dev.galaxybar.HookEntry {
    public <init>();
    public void onModuleLoaded(io.github.libxposed.api.XposedModuleInterface$ModuleLoadedParam);
    public void onPackageReady(io.github.libxposed.api.XposedModuleInterface$PackageReadyParam);
    public boolean onHotReloading(io.github.libxposed.api.XposedModuleInterface$HotReloadingParam);
    public void onHotReloaded(io.github.libxposed.api.XposedModuleInterface$HotReloadedParam);
}

# ホット更新互換境界（ContrastDecisionV1 / live パッケージ）を保持
-keep class net.ryuya_dev.galaxybar.ContrastDecisionV1 { *; }
-keep class net.ryuya_dev.galaxybar.live.** { *; }

# AndroidManifest 登録コンポーネント
-keep class net.ryuya_dev.galaxybar.GalaxyBarApplication { *; }
-keep class net.ryuya_dev.galaxybar.ConfigProvider { *; }
-keep class net.ryuya_dev.galaxybar.BootReceiver { *; }
-keep class net.ryuya_dev.galaxybar.compat.DexKitProvider { *; }

# libxposed service の Binder / AIDL / Parcelable 境界のみ保持
-keep class io.github.libxposed.service.XposedProvider { *; }
-keep class io.github.libxposed.service.XposedServiceHelper {
    static void onBinderReceived(android.os.IBinder);
}
-keep interface io.github.libxposed.service.I* { *; }
-keep class io.github.libxposed.service.I*$Stub { *; }
-keep class io.github.libxposed.service.I*$Stub$Proxy { *; }
-keep class io.github.libxposed.service.* implements android.os.Parcelable {
    public static final ** CREATOR;
}

# DexKit JNI (libdexkit.so) から直接参照される native メソッドのみ保持
-keepclasseswithmembers,includedescriptorclasses class org.luckypray.dexkit.** {
    native <methods>;
}

# ホストアプリ側 ClassLoader / DexKit へ文字列で渡すライブラリクラス名の R8 書き換えを防止
-keep class kotlin.jvm.functions.Function1
-keep class kotlin.Unit
-keep class kotlin.coroutines.Continuation
-keep class kotlin.coroutines.jvm.internal.SuspendLambda
-keep class kotlinx.coroutines.DelayKt
-keep class kotlinx.coroutines.flow.FlowCollector
-keep class androidx.core.animation.Animator
-keep class androidx.core.animation.ValueAnimator
-keep class androidx.compose.runtime.State
-keep class androidx.compose.runtime.SnapshotStateKt
-keep class androidx.compose.runtime.snapshots.Snapshot$Companion
-keep class androidx.compose.ui.layout.MeasureScope
-keep class androidx.compose.ui.layout.IntrinsicsMeasureScope
-keep class androidx.compose.ui.layout.MeasureResult
-keep class androidx.compose.ui.platform.AndroidComposeView
-keep class androidx.compose.ui.platform.ComposeView
-keep class androidx.compose.ui.graphics.drawscope.DrawScope

# compileOnly 依存に対する警告抑止
-dontwarn io.github.libxposed.**
-dontwarn org.luckypray.dexkit.**
