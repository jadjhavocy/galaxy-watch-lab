package dev.galaxywatchlab.phone

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Last received commands, shown on the phone screen for debugging. */
object CommandLog {
    private const val KEY = "log"
    private const val MAX = 30

    fun prefs(ctx: Context) = ctx.getSharedPreferences("gwl_phone", Context.MODE_PRIVATE)

    fun add(ctx: Context, line: String) {
        val p = prefs(ctx)
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        val lines = (listOf("$time  $line") + read(ctx)).take(MAX)
        p.edit().putString(KEY, lines.joinToString("\n")).apply()
    }

    fun read(ctx: Context): List<String> =
        prefs(ctx).getString(KEY, "")!!.split('\n').filter { it.isNotBlank() }
}
