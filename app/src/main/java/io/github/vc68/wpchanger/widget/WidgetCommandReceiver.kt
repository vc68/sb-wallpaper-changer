package io.github.vc68.wpchanger.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.vc68.wpchanger.wallpaper.WallpaperController

/** Forwards widget clicks to the running wallpaper engine. */
class WidgetCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val forward = Intent(WallpaperController.ACTION_CHANGE_WALLPAPER).setPackage(context.packageName)
        context.sendBroadcast(forward)
    }
}
