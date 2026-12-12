package com.dropidea.rootlite

import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** يعزل نصًا لاتينيًا أو رقمًا داخل جملة عربية كي لا يختلط ترتيب الأقواس والرموز. */
fun iso(s: String): String = "⁨" + s + "⁩"

private object IconCache {
    val cache = LruCache<String, ImageBitmap>(300)
}

/** أيقونة تطبيق تُحمَّل في الخلفية وتُخزَّن مؤقتًا. */
@Composable
fun AppIcon(pkg: String, size: Dp = 40.dp) {
    val ctx = LocalContext.current
    var bmp by remember(pkg) { mutableStateOf<ImageBitmap?>(IconCache.cache.get(pkg)) }
    LaunchedEffect(pkg) {
        if (bmp == null) {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    ctx.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
                } catch (e: Throwable) {
                    null
                }
            }
            if (loaded != null) {
                IconCache.cache.put(pkg, loaded)
                bmp = loaded
            }
        }
    }
    val b = bmp
    if (b != null) {
        Image(bitmap = b, contentDescription = null, modifier = Modifier.padding(end = 10.dp).size(size))
    } else {
        Spacer(Modifier.padding(end = 10.dp).size(size))
    }
}
