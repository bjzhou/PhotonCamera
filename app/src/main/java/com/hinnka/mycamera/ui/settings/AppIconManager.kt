package com.hinnka.mycamera.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.hinnka.mycamera.R
import com.hinnka.mycamera.utils.PLog

/**
 * Curated adaptive launcher icon variants backed by AndroidManifest <activity-alias> entries.
 * Component class names are resolved against the manifest namespace (`com.hinnka.mycamera`) while
 * the component package uses [Context.getPackageName] so all product flavors and debug suffixes
 * resolve accurately.
 */
enum class AppIconOption(
    val aliasClassName: String,
    @param:StringRes val labelRes: Int,
    @param:ColorRes val backgroundColorRes: Int,
    @param:DrawableRes val foregroundDrawableRes: Int,
) {
    DEFAULT(
        aliasClassName = "com.hinnka.mycamera.MainActivityLauncherDefault",
        labelRes = R.string.settings_app_icon_default,
        backgroundColorRes = R.color.ic_launcher_background,
        foregroundDrawableRes = R.drawable.ic_launcher_foreground,
    ),
    OBSIDIAN(
        aliasClassName = "com.hinnka.mycamera.MainActivityLauncherObsidian",
        labelRes = R.string.settings_app_icon_obsidian,
        backgroundColorRes = R.color.ic_launcher_bg_obsidian,
        foregroundDrawableRes = R.drawable.ic_launcher_foreground_obsidian,
    ),
    CLASSIC_SILVER(
        aliasClassName = "com.hinnka.mycamera.MainActivityLauncherClassicSilver",
        labelRes = R.string.settings_app_icon_classic_silver,
        backgroundColorRes = R.color.ic_launcher_bg_classic_silver,
        foregroundDrawableRes = R.drawable.ic_launcher_foreground_classic_silver,
    ),
    MONOCHROME(
        aliasClassName = "com.hinnka.mycamera.MainActivityLauncherMonochrome",
        labelRes = R.string.settings_app_icon_monochrome,
        backgroundColorRes = R.color.ic_launcher_bg_monochrome,
        foregroundDrawableRes = R.drawable.ic_launcher_foreground_monochrome,
    ),
    FILM_AMBER(
        aliasClassName = "com.hinnka.mycamera.MainActivityLauncherFilmAmber",
        labelRes = R.string.settings_app_icon_film_amber,
        backgroundColorRes = R.color.ic_launcher_bg_film_amber,
        foregroundDrawableRes = R.drawable.ic_launcher_foreground_film_amber,
    ),
}

object AppIconManager {
    private const val TAG = "AppIconManager"

    fun currentIcon(context: Context): AppIconOption {
        val pm = context.packageManager
        val pkg = context.packageName

        for (option in AppIconOption.entries) {
            val state = runCatching {
                pm.getComponentEnabledSetting(ComponentName(pkg, option.aliasClassName))
            }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
            if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                return option
            }
        }
        return AppIconOption.DEFAULT
    }

    /**
     * Switches the active launcher alias. Enables the target alias before disabling others so the
     * launcher always sees at least one active entry point.
     */
    fun applyIcon(context: Context, target: AppIconOption): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        return try {
            pm.setComponentEnabledSetting(
                ComponentName(pkg, target.aliasClassName),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
            AppIconOption.entries
                .filter { it != target }
                .forEach { other ->
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, other.aliasClassName),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP,
                    )
                }
            true
        } catch (e: Exception) {
            PLog.e(TAG, "Failed to switch launcher icon to ${target.name}", e)
            false
        }
    }
}
