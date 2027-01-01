package me.rerere.rikkahub.phoneuse

import android.content.Context

fun createShizukuPhoneBridge(context: Context): ShizukuPhoneBridge = ShizukuPhoneBridgeImpl(context.applicationContext)
