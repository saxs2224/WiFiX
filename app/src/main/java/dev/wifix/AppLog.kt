package dev.wifix

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro diagnostico locale per la fase di test: eventi dell'app ed eventuali crash.
 * Mai password o credenziali. Resta nella memoria privata dell'app finché non lo condividi tu.
 */
object AppLog {
    private const val MAX_BYTES = 256 * 1024
    private var file: File? = null
    private var appVersion = "?"
    private val fmt = SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.ITALY)

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "diagnostica.log")
        appVersion = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            i("CRASH", "thread=${t.name}\n${Log.getStackTraceString(e)}")
            previous?.uncaughtException(t, e)
        }
        i("APP", "avvio v$appVersion · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MODEL}")
    }

    val version: String get() = appVersion

    @Synchronized
    fun i(tag: String, msg: String) {
        val line = "${fmt.format(Date())} [$tag] $msg"
        Log.i("WiFix", line)
        val f = file ?: return
        runCatching {
            f.appendText(line + "\n")
            if (f.length() > MAX_BYTES) {
                // Tieni solo la seconda metà
                val text = f.readText()
                f.writeText(text.substring(text.length / 2).substringAfter('\n'))
            }
        }
    }

    @Synchronized
    fun text(): String {
        val header = "WiFix v$appVersion · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
            "${Build.MANUFACTURER} ${Build.MODEL} · build ${Build.DISPLAY}\n\n"
        return header + (runCatching { file?.readText() }.getOrNull() ?: "")
    }

    @Synchronized
    fun clear() {
        runCatching { file?.writeText("") }
    }
}

class WifixApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
    }
}
