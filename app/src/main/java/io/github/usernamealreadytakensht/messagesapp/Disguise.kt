package io.github.usernamealreadytakensht.messagesapp

import android.content.ComponentName
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes

/**
 * What the app passes for on the phone: the icon and the name it has among the other apps, in
 * the list of recent ones and in its notifications. Each is an entry of the manifest that
 * opens the same app; one of them is there at a time.
 *
 * Android gives no way to change the name the phone's own settings have for the app, nor the
 * one over its notifications: there it stays what it is.
 */
enum class Disguise(private val entry: String, @StringRes val label: Int, @DrawableRes val icon: Int) {
    /** Itself. Named as the app's screen was before there was anything else to pass for. */
    NONE("MainActivity", R.string.app_name, R.mipmap.ic_launcher),
    CALCULATOR("Calculator", R.string.disguise_calculator, R.mipmap.ic_disguise_calculator),
    NOTES("Notes", R.string.disguise_notes, R.mipmap.ic_disguise_notes),
    WEATHER("Weather", R.string.disguise_weather, R.mipmap.ic_disguise_weather);

    fun component(context: Context) = ComponentName(context.packageName, "${Disguise::class.java.name.substringBeforeLast('.')}.$entry")

    companion object {
        fun named(name: String?): Disguise = entries.firstOrNull { it.name == name } ?: NONE
    }
}
