// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Diagnóstico de estabilidade: qualquer exceção não tratada é gravada em
 * filesDir/crash.txt e copiada para Download/KeepOnGo-erro.txt (via MediaStore,
 * sem permissão), para que possa ser lida e corrigida. Não altera o comportamento do app.
 */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crash.txt")

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { record(app, e, "thread ${t.name}") }
            previous?.uncaughtException(t, e)
        }
    }

    fun record(ctx: Context, e: Throwable, where: String) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val pkg = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val text = Redact.text(buildString {
            appendLine("KeepOnGo ${pkg?.versionName} (${pkg?.longVersionCode}) · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Quando: ${java.util.Date()} · Onde: $where")
            appendLine()
            append(sw)
        })
        runCatching { file(ctx).writeText(text) }
        runCatching { exportToDownloads(ctx, text) }
    }

    private fun exportToDownloads(ctx: Context, text: String) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "KeepOnGo-erro.txt")
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
    }

    /** Erro registrado numa execução anterior (ainda não visto pelo usuário). */
    fun pending(ctx: Context): String? = file(ctx).takeIf { it.exists() }?.readText()
    fun clear(ctx: Context) { file(ctx).delete() }
}
