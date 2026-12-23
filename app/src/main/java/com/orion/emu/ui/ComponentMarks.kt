package com.orion.emu.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.orion.emu.R
import com.orion.emu.contents.ContentProfile.ContentType

/**
 * What a component is known by: its project's logo, shown in its own colours, or where the project has none a drawing,
 * in the colour of the other icons.
 */
enum class Mark(@DrawableRes val picture: Int, val logo: Boolean) {
    WINE(R.drawable.component_wine, true),
    PROTON(R.drawable.component_proton, false),
    DXVK(R.drawable.component_dxvk, false),
    VKD3D(R.drawable.component_vkd3d, false),
    BOX64(R.drawable.component_box64, true),
    WOWBOX64(R.drawable.component_wowbox64, false),
    FEX(R.drawable.component_fex, true),
    SHIZUKU(R.drawable.ic_shizuku, false),
}

/** The mark of a Wine choice, by its name. */
fun wineMark(name: String): Mark = if (name.startsWith("proton", ignoreCase = true)) Mark.PROTON else Mark.WINE

/** Null for a kind that has neither: Orion's own icon stands for it. */
fun markOf(type: ContentType): Mark? = when (type) {
    ContentType.CONTENT_TYPE_WINE -> Mark.WINE
    ContentType.CONTENT_TYPE_PROTON -> Mark.PROTON
    ContentType.CONTENT_TYPE_DXVK, ContentType.CONTENT_TYPE_D7VK -> Mark.DXVK
    ContentType.CONTENT_TYPE_VKD3D -> Mark.VKD3D
    ContentType.CONTENT_TYPE_BOX64, ContentType.CONTENT_TYPE_BOX64EC -> Mark.BOX64
    ContentType.CONTENT_TYPE_WOWBOX64 -> Mark.WOWBOX64
    ContentType.CONTENT_TYPE_FEXCORE -> Mark.FEX
    ContentType.CONTENT_TYPE_DXML -> null
}

/** The mark in the small square an icon sits in. */
@Composable
fun MarkTile(mark: Mark, modifier: Modifier = Modifier, size: Dp = 32.dp, lit: Boolean = false) {
    Box(modifier.size(size).clip(RoundedCornerShape(size * 0.31f)).background(if (lit) Amber.copy(alpha = 0.22f) else Color(0x14FFFFFF)), contentAlignment = Alignment.Center) {
        val picture = painterResource(mark.picture)
        if (mark.logo) Image(picture, null, Modifier.fillMaxSize().padding(size * 0.07f))
        else Icon(picture, null, Modifier.size(size * 0.62f), tint = if (lit) Amber else InkSoft)
    }
}
