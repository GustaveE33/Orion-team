package com.orion.emu.core;

/**
 * Native bridge to the LSFG shader extractor and DXBC->SPIR-V cache builder.
 * Runs off the render thread before launching a game.
 */
public final class LsfgNative {
    static {
        System.loadLibrary("orion");
    }

    private LsfgNative() {}

    public static final int STATUS_OK = 0;
    public static final int STATUS_NOT_INSTALLED = 1;
    public static final int STATUS_UNREADABLE_FILE = 2;
    public static final int STATUS_NOT_PE = 3;
    public static final int STATUS_MISSING_SHADERS = 4;
    public static final int STATUS_TRANSLATION_FAILED = 5;
    public static final int STATUS_CACHE_UNUSABLE = 6;

    public static final int VARIANT_NONE = 0;
    public static final int VARIANT_SPIRV_FP16 = 1;
    public static final int VARIANT_SPIRV_FP32 = 2;
    public static final int VARIANT_DXBC_TRANSLATED = 3;

    public static native int nativeValidateDll(String dllPath);

    public static native int nativeDllVariant(String dllPath, boolean preferFp16);

    public static native long nativeChainFingerprint(String dllPath);

    public static native int nativeBuildCache(String dllPath, String cachePath, boolean preferFp16);

    public static native boolean nativeCacheMatchesSource(String cachePath, String dllPath);

    public static native int nativeCacheVariant(String cachePath);

    public static native String nativeStatusName(int status);

    public static native String nativeVariantName(int variant);
}
