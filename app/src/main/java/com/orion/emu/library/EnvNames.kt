package com.orion.emu.library

/**
 * The environment variables a setting really sets for the game, so that the settings pages can show them beside the plain
 * name: someone who knows `DXVK_FRAME_RATE` finds it, and someone who does not can look it up. Every entry here is read
 * from where the variable is put in the launch code; a setting that sets no variable (Orion's own drawing, the cores a game
 * may run on) has none.
 */
object EnvNames {

    /** (stored value, entry in it) to the variables that entry sets. An entry of `envVars` is a variable itself. */
    private val BY_PART: Map<Pair<String, String>, List<String>> = mapOf(
        // the display
        ("eglConfig" to "surfaceFormat") to listOf("WRAPPER_SURFACE_FORMAT"),
        ("eglConfig" to "softwareDisplay") to listOf("MESA_VK_WSI_DEBUG", "WRAPPER_DISABLE_PRESENT_WAIT"),

        // Direct3D: DXVK, VKD3D-Proton, DXML and Wine's own
        ("dxwrapperConfig" to "framerate") to listOf("DXVK_FRAME_RATE"),
        ("dxwrapperConfig" to "async") to listOf("DXVK_ASYNC"),
        ("dxwrapperConfig" to "asyncCache") to listOf("DXVK_GPLASYNCCACHE"),
        ("dxwrapperConfig" to "dxvkHud") to listOf("DXVK_HUD"),
        ("dxwrapperConfig" to "vkd3dLevel") to listOf("VKD3D_FEATURE_LEVEL"),
        ("dxwrapperConfig" to "dxmlHud") to listOf("DXMALI_HUD"),
        ("dxwrapperConfig" to "dxmlHudTheme") to listOf("DXMALI_HUD_THEME"),
        ("dxwrapperConfig" to "dxmlFrameLimit") to listOf("DXMALI_FRAME_LIMIT"),
        ("dxwrapperConfig" to "renderer") to listOf("WINE_D3D_CONFIG"),
        ("dxwrapperConfig" to "csmt") to listOf("WINE_D3D_CONFIG"),
        ("dxwrapperConfig" to "strict_shader_math") to listOf("WINE_D3D_CONFIG"),
        ("dxwrapperConfig" to "OffscreenRenderingMode") to listOf("WINE_D3D_CONFIG"),
        ("dxwrapperConfig" to "gpuName") to listOf("WINE_D3D_CONFIG"),
        ("dxwrapperConfig" to "videoMemorySize") to listOf("WINE_D3D_CONFIG"),

        // the Vulkan wrapper
        ("graphicsDriverConfig" to "vulkanVersion") to listOf("WRAPPER_VK_VERSION"),
        ("graphicsDriverConfig" to "blacklistedExtensions") to listOf("WRAPPER_EXTENSION_BLACKLIST"),
        ("graphicsDriverConfig" to "gpuName") to listOf("WRAPPER_DEVICE_NAME", "WRAPPER_DEVICE_ID", "WRAPPER_VENDOR_ID"),
        ("graphicsDriverConfig" to "maxDeviceMemory") to listOf("WRAPPER_VMEM_MAX_SIZE"),
        ("graphicsDriverConfig" to "presentMode") to listOf("MESA_VK_WSI_PRESENT_MODE", "WRAPPER_MAX_IMAGE_COUNT"),
        ("graphicsDriverConfig" to "syncFrame") to listOf("MESA_VK_WSI_DEBUG"),
        ("graphicsDriverConfig" to "disablePresentWait") to listOf("WRAPPER_DISABLE_PRESENT_WAIT", "NO_PRESENT_WAIT"),
        ("graphicsDriverConfig" to "resourceType") to listOf("WRAPPER_RESOURCE_TYPE"),

        // the texture formats the phone lacks
        ("bcnConfig" to "bcnEmulation") to listOf("ENABLE_BCN_COMPUTE", "BCN_COMPUTE_AUTO", "WRAPPER_EMULATE_BCN"),
        ("bcnConfig" to "bcnEmulationCache") to listOf("WRAPPER_USE_BCN_CACHE"),
        ("bcnConfig" to "directTranscode") to listOf("BCN_NATIVE_DIRECT"),
        ("bcnConfig" to "keepRawBlocks") to listOf("BCN_KEEP_RAW"),
        ("bcnConfig" to "lowMem") to listOf("BCN_LOWMEM"),
        ("bcnConfig" to "lowMemAstc12") to listOf("BCN_LOWMEM_ASTC12"),

        // Wine's components and language
        ("wincomponents" to "builtinDecoder") to listOf("WINE_USE_DMO"),
        ("wincomponents" to "softwareDecoding") to listOf("WINE_DO_NOT_CREATE_DXGI_DEVICE_MANAGER"),

        // what is logged
        ("logConfig" to "wine") to listOf("WINEDEBUG"),
        ("logConfig" to "dxvk") to listOf("DXVK_LOG_LEVEL"),
        ("logConfig" to "vkd3d") to listOf("VKD3D_DEBUG"),
        ("logConfig" to "vkd3dShader") to listOf("VKD3D_SHADER_DEBUG"),
        ("logConfig" to "dxml") to listOf("DXMALI_LOG", "DXMALI_LOG_SYNC", "DXMALI_FRAMESTATS"),
        ("logConfig" to "wrapper") to listOf("WRAPPER_LOG_LEVEL"),
        ("logConfig" to "fex") to listOf("FEX_SILENTLOG"),
        ("logConfig" to "box64") to listOf("BOX64_LOG"),
        ("logConfig" to "box64Dynarec") to listOf("BOX64_DYNAREC_LOG"),
        ("logConfig" to "box64Crash") to listOf("BOX64_SHOWSEGV", "BOX64_SHOWBT"),
        ("logConfig" to "files") to listOf("DXVK_LOG_PATH", "VKD3D_LOG_FILE", "DXMALI_LOGFILE", "WRAPPER_LOG_FILE"),
        ("logConfig" to "off") to listOf("WINEDEBUG", "DXVK_LOG_LEVEL", "VKD3D_DEBUG", "BOX64_LOG", "FEX_SILENTLOG"),
    )

    /** A whole stored value that is one variable's setting. */
    private val BY_FIELD: Map<String, List<String>> = mapOf(
        "syncMode" to listOf("WINEESYNC", "WINENTSYNC", "WINE_USE_NTSYNC", "PROTON_USE_NTSYNC", "WINEFSYNC"),
        "lc_all" to listOf("LC_ALL"),
        "fexcorePreset" to listOf("FEX_*"),
        "box64Preset" to listOf("BOX64_*"),
    )

    /** The variables [option] sets, none for a setting that sets no variable. */
    fun of(option: Option): List<String> {
        val part = option.part
        if (part == null) return BY_FIELD[option.field].orEmpty()
        if (option.field == "envVars") return listOf(part)
        return BY_PART[option.field to part].orEmpty()
    }

    /** The variables a wrapper's own extra setting puts in the game's environment, whichever way it is switched. */
    fun of(extra: VulkanWrappers.Extra): List<String> = extra.values.flatMap { it.env.keys }.distinct()

    /** How the names read under a setting: a few of them, then how many more. */
    fun line(names: List<String>): String? {
        if (names.isEmpty()) return null
        val shown = names.take(3).joinToString("  ")
        return if (names.size > 3) "$shown  +${names.size - 3}" else shown
    }
}
