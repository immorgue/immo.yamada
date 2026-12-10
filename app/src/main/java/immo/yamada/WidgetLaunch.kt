package immo.yamada

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File
import java.text.Collator

internal data class LaunchableApp(val packageName: String, val label: String)

internal object WidgetLaunch {
    private const val LOCKERY = "immo.yamada"
    private val PACKAGE_NAME = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")
    private val NO_FLUX = Any()
    // decoded theme icons, so rebinding doesn't decode the png again
    private val fluxCache = android.util.LruCache<String, Any>(32)

    private fun fluxIcon(target: String): Bitmap? {
        fluxCache.get(target)?.let { return it as? Bitmap }
        val decoded = runCatching {
            sequenceOf("/my_product", "/my_stock", "/my_region", "/my_carrier", "/product", "/system_ext")
                .map { File("$it/media/theme/uxicons/hdpi/$target/monochrome.png") }
                .firstOrNull { it.canRead() }
                ?.let { BitmapFactory.decodeFile(it.path) }
        }.getOrNull()
        fluxCache.put(target, decoded ?: NO_FLUX)
        return decoded
    }

    fun apps(context: Context): List<LaunchableApp> {
        val manager = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val options = manager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .filter { it.activityInfo.exported && it.activityInfo.enabled && it.activityInfo.packageName != LOCKERY }
            .distinctBy { it.activityInfo.packageName }
            .map { LaunchableApp(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(manager).toString()) }
        val ordering = Collator.getInstance(context.resources.configuration.locales[0])
        return listOf(LaunchableApp("", context.getString(R.string.customizer_name))) +
            options.sortedWith { a, b -> ordering.compare(a.label, b.label) }
    }

    fun appearance(context: Context, packageName: String): Pair<String, Drawable?> {
        val manager = context.packageManager
        return runCatching {
            val info = manager.getApplicationInfo(packageName.ifEmpty { LOCKERY }, PackageManager.ApplicationInfoFlags.of(0))
            manager.getApplicationLabel(info).toString() to manager.getApplicationIcon(info)
        }.getOrElse {
            "Yamada" to runCatching { manager.getApplicationIcon(LOCKERY) }.getOrNull()
        }
    }

    fun shortcutLogo(context: Context, packageName: String, icon: Drawable?, tinted: Boolean): Drawable? {
        val target = packageName.ifEmpty { LOCKERY }
        val flux = if (tinted && target.matches(PACKAGE_NAME)) fluxIcon(target) else null
        val bitmap = flux ?: (icon as? AdaptiveIconDrawable)?.let { adaptive ->
            val logo = (if (tinted) adaptive.monochrome ?: adaptive.foreground else adaptive.foreground)
                ?.mutate() ?: return@let null
            Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also {
                logo.setBounds(0, 0, it.width, it.height)
                logo.draw(Canvas(it))
            }
        } ?: return icon
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        if (flux == null && listOf(0, bitmap.width - 1, pixels.size - bitmap.width, pixels.lastIndex)
                .all { pixels[it] ushr 24 >= 240 }) return icon
        var left = bitmap.width
        var top = bitmap.height
        var right = 0
        var bottom = 0
        pixels.forEachIndexed { index, pixel ->
            if (pixel ushr 24 < 12) return@forEachIndexed
            val x = index % bitmap.width
            val y = index / bitmap.width
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x + 1)
            bottom = maxOf(bottom, y + 1)
        }
        if (right <= left || bottom <= top) return icon
        return BitmapDrawable(context.resources, Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top))
    }

    fun intent(context: Context, kind: WidgetKind, state: WidgetSettings.State): Intent? {
        val manager = context.packageManager
        val target = when (kind) {
            WidgetKind.PHOTO, WidgetKind.COLLAGE, WidgetKind.APP_SHORTCUT -> launchApp(manager, state.app)
            WidgetKind.CALENDAR -> {
                val calendar = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
                val resolved = manager.resolveActivity(calendar, PackageManager.ResolveInfoFlags.of(0))?.activityInfo
                    ?: return null
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(resolved.packageName, resolved.name))
            }
            WidgetKind.TEXT -> return null
        }
        return target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun launchApp(manager: PackageManager, packageName: String) =
        packageName.takeIf { it.isNotEmpty() }?.let(manager::getLaunchIntentForPackage) ?: lockery()

    private fun lockery() = Intent("immo.yamada.action.EDIT_WIDGETS")
        .setComponent(ComponentName(LOCKERY, "$LOCKERY.MainActivity"))
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
}
