package dev.keepongo

import android.app.Application
import dev.keepongo.core.CrashLog

/** Só instala a captura de falhas o mais cedo possível (antes de qualquer Activity/Service). */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
    }
}
