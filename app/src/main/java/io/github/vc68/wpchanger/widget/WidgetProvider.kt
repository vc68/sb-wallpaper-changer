package io.github.vc68.wpchanger.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import io.github.vc68.wpchanger.R
import io.github.vc68.wpchanger.wallpaper.WallpaperController

/** Home screen widget: one tap switches to the next wallpaper. */
open class WidgetProvider : AppWidgetProvider() {

    protected open val layoutId: Int
        get() = R.layout.widget_wallpaper

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, layoutId)
            val intent = Intent(context, WidgetCommandReceiver::class.java).setAction(WallpaperController.ACTION_CHANGE_WALLPAPER)
            val pending = PendingIntent.getBroadcast(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widgetRoot, pending)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}

class TransparentWidgetProvider : WidgetProvider() {
    override val layoutId: Int
        get() = R.layout.widget_wallpaper_transparent
}
