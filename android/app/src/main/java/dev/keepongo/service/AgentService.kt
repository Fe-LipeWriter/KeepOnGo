// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import dev.keepongo.core.*
import dev.keepongo.ui.MainActivity

/**
 * Coração do requisito "nunca parar":
 *  - Foreground Service (specialUse) + WakeLock parcial enquanto houver trabalho;
 *  - START_STICKY: se o sistema matar o processo, o serviço volta e retoma as sessões interrompidas;
 *  - retomada automática também quando só o processo do agente morre (phantom process killer).
 */
class AgentService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null
    // Eventos chegam de várias threads: reavaliação sempre na main, no máximo 1x/s (economia de CPU)
    private var refreshPosted = false
    private var lastRefresh = 0L
    private val storeListener: () -> Unit = {
        main.post {
            if (!refreshPosted) {
                refreshPosted = true
                val wait = (1000 - (System.currentTimeMillis() - lastRefresh)).coerceAtLeast(0)
                main.postDelayed({ refreshPosted = false; lastRefresh = System.currentTimeMillis(); refresh() }, wait)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Notificação de pedido de permissão, com Permitir / Sempre / Negar direto na notificação. */
    private fun notifyPermission(s: Session, c: Card) {
        val req = c.reqId ?: return
        fun action(label: String, decision: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getService(this, permNotifId(s.id, req) * 4 + code,
                Intent(this, AgentService::class.java).setAction(ACTION_PERMISSION)
                    .putExtra("session", s.id).putExtra("req", req).putExtra("decision", decision),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val n = Notification.Builder(this, CH_PERMS)
            .setSmallIcon(statIcon()).setColor(0xFF7C6CFF.toInt())
            .setContentTitle(tr("{0} pede permissão: {1}", Agents.name(s.agent), c.title))
            .setContentText(c.body.take(140))
            .setStyle(Notification.BigTextStyle().bigText(c.body.take(600)))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(openIntent())
            .setAutoCancel(true)
            .addAction(action(tr("Permitir"), "allow", 1))
            .addAction(action(tr("Sempre"), "always", 2))
            .addAction(action(tr("Negar"), "deny", 3))
            .build()
        getSystemService(NotificationManager::class.java).notify(permNotifId(s.id, req), n)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannels()
        ensureCore(this)
        SessionStore.permissionListener = { s, c -> main.post { notifyPermission(s, c) } }
        SessionStore.permissionDone = { s, r -> main.post { getSystemService(NotificationManager::class.java).cancel(permNotifId(s, r)) } }
        userStopped.addAll(getSharedPreferences("prefs", MODE_PRIVATE).getStringSet("stopped", emptySet())!!)
        SessionStore.addListener(storeListener)
        Bootstrap.addListener(storeListener)
        Logins.addListener(storeListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Precisa ser chamado em poucos segundos após startForegroundService
        goForeground()
        when (intent?.action) {
            ACTION_START -> {
                // Garantia extra: links do APK válidos antes de cada tarefa (sem shell o agente só lê/edita)
                if (Runtime.isReady() && Runtime.linksBroken()) runCatching { Runtime.linkNative(this) }
                val agent = intent.getStringExtra("agent")!!
                val id = NativeCore.start(agent, intent.getStringExtra("prompt")!!,
                    intent.getStringExtra("cwd")!!, intent.getStringExtra("resume"),
                    intent.getStringExtra("mode") ?: modeFor(this), intent.getStringExtra("model"), intent.getStringExtra("effort"),
                    intent.getStringExtra("attachments"))
                if (id.startsWith("error:")) notifyAlert(ERR_ID, tr("Falha ao iniciar agente"), id.removePrefix("error:"))
            }
            ACTION_STOP -> intent.getStringExtra("session")?.let { markStopped(it); NativeCore.stop(it) }
            // Decisão de permissão vinda da notificação (funciona com a tela bloqueada) ou da UI
            ACTION_PERMISSION -> {
                val s = intent.getStringExtra("session"); val r = intent.getStringExtra("req"); val d = intent.getStringExtra("decision")
                if (s != null && r != null && d != null) {
                    NativeCore.permission(s, r, d)
                    getSystemService(NotificationManager::class.java).cancel(permNotifId(s, r))
                }
            }
            ACTION_STOP_ALL -> SessionStore.sessions.values.filter { it.status == Status.RUNNING }
                .forEach { markStopped(it.id); NativeCore.stop(it.id) }
            ACTION_BOOTSTRAP -> {
                val agents = intent.getStringArrayExtra("agents")?.toList() ?: emptyList()
                Thread({ Bootstrap.run(this, agents); main.post { refresh() } }, "bootstrap").start()
            }
            ACTION_RECOVER -> resumeInterrupted(intent.getStringExtra("reason") ?: "o processo do app foi reiniciado")
            // null = recriado pelo sistema (START_STICKY) após a morte do processo
            null -> resumeInterrupted("o processo do app foi reiniciado pelo sistema")
        }
        main.postDelayed({ refresh() }, 500)
        return START_STICKY
    }

    /**
     * Recuperação: sessões KILLED elegíveis são retomadas automaticamente,
     * respeitando permissões pendentes, id de sessão, limite de tentativas e preferência do usuário.
     */
    private fun resumeInterrupted(reason: String) {
        val autoPref = getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("auto_resume", true)
        if (!autoPref) return
        if (Runtime.isReady() && Runtime.linksBroken()) runCatching { Runtime.linkNative(this) }
        val now = System.currentTimeMillis()
        synchronized(autoResumed) {
            for (s in SessionStore.sessions.values) {
                val c = candidateFor(s)
                if (RecoveryPolicy.classify(c, autoPref, now) != RecoveryPolicy.Eligibility.AUTO_RESUME) continue
                autoResumed.add(s.id)
                SessionStore.markResuming(s.id)
                val id = NativeCore.start(
                    s.agent,
                    RecoveryPolicy.safeResumePrompt(reason),
                    s.cwd,
                    s.agentSessionId,
                    s.mode ?: modeFor(this),
                    s.model,
                    s.effort,
                    null
                )
                if (id.startsWith("error:")) {
                    val err = id.removePrefix("error:")
                    SessionStore.markResumeFailed(s.id, err)
                    notifyAlert(ERR_ID, tr("Falha ao retomar sessão"), err)
                } else {
                    notifyAlert(RESUME_ID, tr("Sessão retomada automaticamente"), s.prompt.take(80))
                    val sid = s.id
                    main.postDelayed({
                        if (SessionStore.isResuming(sid) && !SessionStore.wasResumed(s)) {
                            SessionStore.markResumeFailed(sid, tr("O agente não respondeu a tempo ao retomar."))
                        }
                    }, RecoveryPolicy.RESUME_TIMEOUT_MS)
                }
            }
        }
    }

    /** Paradas pedidas pelo usuário nunca são retomadas automaticamente (persistido). */
    private fun markStopped(id: String) {
        userStopped.add(id)
        val p = getSharedPreferences("prefs", MODE_PRIVATE)
        p.edit().putStringSet("stopped", (p.getStringSet("stopped", emptySet())!! + id).toSet()).apply()
    }

    /** Reavalia WakeLock, notificação, recuperação e se o serviço ainda deve existir. */
    fun refresh() {
        // Agente morto enquanto o app vivia (ex.: phantom process killer): retoma.
        if (SessionStore.sessions.values.any { it.status == Status.KILLED && it.id !in autoResumed && it.id !in userStopped })
            resumeInterrupted("o processo do agente foi encerrado pelo sistema")
        // Login em andamento também conta: o usuário está no navegador e o CLI espera o callback
        val running = NativeCore.runningCount() + (if (Bootstrap.running) 1 else 0) + (if (Logins.active) 1 else 0)
        if (running > 0) {
            if (wakeLock?.isHeld != true) {
                wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KeepOnGo::agents")
                    .apply { setReferenceCounted(false); acquire() }
                // Rede continua ativa com a tela bloqueada (Wi-Fi entra em economia sem isso)
                @Suppress("DEPRECATION")
                wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager)
                    .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "KeepOnGo::net")
                    .apply { setReferenceCounted(false); acquire() }
            }
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(running))
            idleSince = 0
        } else if (wakeLock?.isHeld == true || idleSince == 0L) {
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
            wakeLock = null; wifiLock = null
            idleSince = System.currentTimeMillis()
            val done = SessionStore.sessions.values.count { it.status == Status.DONE }
            if (done > 0) notifyAlert(DONE_ID, tr("Agentes concluíram"), tr("Toque para ver os resultados"))
            // Pequena carência: uma retomada pode estar a caminho
            main.postDelayed({
                if (NativeCore.runningCount() == 0 && !Bootstrap.running && !Logins.active) {
                    stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
                }
            }, 3000)
        }
    }

    /** Ícone monocromático do app para a barra de status (sem classe R: build sem Gradle). */
    private fun statIcon(): Int = resources.getIdentifier("ic_stat", "drawable", packageName).takeIf { it != 0 }
        ?: android.R.drawable.ic_popup_sync

    private fun goForeground() {
        val n = buildNotification(NativeCore.runningCount())
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    private fun openIntent() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE)

    private fun buildNotification(running: Int): Notification {
        val stopAll = PendingIntent.getService(this, 1,
            Intent(this, AgentService::class.java).setAction(ACTION_STOP_ALL), PendingIntent.FLAG_IMMUTABLE)
        val active = SessionStore.sessions.values.filter { it.status == Status.RUNNING }.maxByOrNull { it.lastEventMs }
        val last = active?.cards?.lastOrNull { it.kind != "stderr" }
        val title = when {
            Bootstrap.running -> Bootstrap.currentAgent?.let { tr("Preparando {0}", Agents.name(it)) } ?: tr("Preparando o ambiente")
            Logins.active && NativeCore.runningCount() == 0 -> tr("Aguardando seu login")
            else -> trn(running, "{0} agente trabalhando", "{0} agentes trabalhando")
        }
        val text = if (Bootstrap.running) Bootstrap.phase + (if (Bootstrap.progress >= 0) " · " + tr("{0}%", I18n.num((Bootstrap.progress * 100).toInt())) else "")
            else if (Logins.active && NativeCore.runningCount() == 0) tr("Conclua o login no navegador e volte ao app")
            else last?.let { "${if (it.kind in SessionStore.APP_TITLED) tr(it.title) else it.title} ${it.body}".trim().replace('\n', ' ').take(140) } ?: tr("Iniciando…")
        return Notification.Builder(this, CH_RUNNING)
            .setSmallIcon(statIcon())
            .setColor(0xFF7C6CFF.toInt())
            .apply { if (Bootstrap.running && Bootstrap.progress >= 0) setProgress(100, (Bootstrap.progress * 100).toInt(), false) }
            .setContentTitle(title).setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(openIntent())
            .addAction(Notification.Action.Builder(null, tr("Parar tudo"), stopAll).build())
            .build()
    }

    private fun notifyAlert(id: Int, title: String, text: String) =
        getSystemService(NotificationManager::class.java).notify(id,
            Notification.Builder(this, CH_ALERTS).setSmallIcon(statIcon()).setColor(0xFF7C6CFF.toInt())
                .setContentTitle(title).setContentText(text).setAutoCancel(true)
                .setContentIntent(openIntent()).build())

    private fun createChannels() = channels(this)


    override fun onDestroy() {
        SessionStore.removeListener(storeListener)
        Bootstrap.removeListener(storeListener)
        Logins.removeListener(storeListener)
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        instance = null
        super.onDestroy()
    }

    companion object {
        /** Cria (ou renomeia, ao trocar o idioma) os canais de notificação. */
        fun channels(c: android.content.Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_RUNNING, tr("Agentes em execução"), NotificationManager.IMPORTANCE_LOW))
            nm.createNotificationChannel(NotificationChannel(CH_ALERTS, tr("Conclusões e alertas"), NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CH_PERMS, tr("Pedidos de permissão"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = tr("O agente está esperando você permitir ou negar uma ação")
            })
        }

        const val ACTION_START = "dev.keepongo.START"
        const val ACTION_STOP = "dev.keepongo.STOP"
        const val ACTION_STOP_ALL = "dev.keepongo.STOP_ALL"
        const val ACTION_PERMISSION = "dev.keepongo.PERMISSION"
        private const val CH_PERMS = "permissions"
        fun permNotifId(session: String, req: String) = 1000 + ((session + "#" + req).hashCode() and 0x3FFFFF)

        /** Modo de permissão e modelo escolhidos pelo usuário (também usados na retomada automática). */
        fun modeFor(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("mode", null)
            ?: if (ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("auto_edits", true)) "edits" else "ask"
        fun modelFor(ctx: Context, agent: String): String? =
            ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("model_$agent", null)?.takeIf { it.isNotBlank() }
        /** Esforço escolhido (null = padrão do modelo). Só é guardado se o modelo o suporta. */
        fun effortFor(ctx: Context, agent: String): String? =
            ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("effort_$agent", null)?.takeIf { it.isNotBlank() }

        /** Decisão a partir da UI. */
        fun permit(ctx: Context, session: String, req: String, decision: String) {
            ctx.startService(Intent(ctx, AgentService::class.java).setAction(ACTION_PERMISSION)
                .putExtra("session", session).putExtra("req", req).putExtra("decision", decision))
        }
        const val ACTION_BOOTSTRAP = "dev.keepongo.BOOTSTRAP"
        const val ACTION_RECOVER = "dev.keepongo.RECOVER"
        private const val CH_RUNNING = "running"
        private const val CH_ALERTS = "alerts"
        private const val NOTIF_ID = 1; private const val DONE_ID = 2; private const val ERR_ID = 3; private const val RESUME_ID = 4

        private val main = Handler(Looper.getMainLooper())
        @Volatile private var instance: AgentService? = null
        @Volatile private var coreReady = false
        private var idleSince = 0L
        private val userStopped = HashSet<String>()
        private val autoResumed = HashSet<String>()

        private fun candidateFor(s: Session) = RecoveryPolicy.Candidate(
            id = s.id,
            agentSessionId = s.agentSessionId,
            isKilled = s.status == Status.KILLED,
            lastEventMs = s.lastEventMs,
            hasExpiredPermission = s.cards.any { it.kind == "permission" && it.resolved == "expired" },
            userStopped = s.id in userStopped,
            deleted = SessionStore.isDeleted(s.id),
            alreadyResumed = SessionStore.wasResumed(s),
            inFlight = SessionStore.isResuming(s.id),
            resumeFailed = SessionStore.resumeError(s.id) != null,
            chainLength = SessionStore.chainLength(s),
        )

        /** Inicializa o núcleo Rust e recarrega as sessões do disco (idempotente). */
        @Synchronized fun ensureCore(ctx: Context) {
            if (coreReady) return
            val app = ctx.applicationContext
            userStopped.addAll(app.getSharedPreferences("prefs", Context.MODE_PRIVATE).getStringSet("stopped", emptySet())!!)
            // Religa componentes do APK (o caminho do nativeLibraryDir muda a cada atualização do app)
            if (Runtime.isReady()) {
                Runtime.linkNative(app); runCatching { Runtime.ensureGitConfig() }
                if (Runtime.linksBroken()) android.util.Log.e("KeepOnGo", "links do runtime ainda quebrados após religar")
                // Base incompleta (ex.: curl/certificados acrescentados numa atualização): completa em segundo plano
                if (Bootstrap.missingBase().isNotEmpty()) Thread { runCatching { Bootstrap.healBase(app) } }.start()
            }
            val env = Runtime.env(app)
            NativeCore.init(Runtime.sessionsDir(app).path, env.getValue("PATH"), env.getValue("HOME"),
                env.entries.joinToString("\n") { "${it.key}=${it.value}" }) { json -> SessionStore.onEvent(json) }
            coreReady = true
            SessionStore.init(app, Runtime.sessionsDir(app))
            QuotaStore.init(app)
            SessionStore.loadFromDisk(Runtime.sessionsDir(app), emptySet())
            // Cópias de anexos enviados há mais de 7 dias (o agente já as leu; evita duplicação permanente)
            Thread { runCatching { dev.keepongo.core.Attachments.prune(java.io.File(Runtime.HOME, "attachments")) } }.start()
        }

        fun hasPendingRecovery(ctx: Context): Boolean {
            val autoPref = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("auto_resume", true)
            if (!autoPref) return false
            val now = System.currentTimeMillis()
            return SessionStore.sessions.values.any {
                RecoveryPolicy.classify(candidateFor(it), true, now) == RecoveryPolicy.Eligibility.AUTO_RESUME
            }
        }

        fun recoverIfNeeded(ctx: Context, reason: String) {
            if (!hasPendingRecovery(ctx)) return
            runCatching {
                ctx.startForegroundService(Intent(ctx, AgentService::class.java).setAction(ACTION_RECOVER).putExtra("reason", reason))
            }
        }

        fun onPackageReplaced(ctx: Context) {
            val app = ctx.applicationContext
            ensureCore(app)
            recoverIfNeeded(app, "o aplicativo foi atualizado")
        }

        /** Retomada manual acionada pelo usuário quando a automática não ocorreu ou falhou. */
        fun manualResume(ctx: Context, s: Session) {
            synchronized(autoResumed) {
                userStopped.remove(s.id)
                autoResumed.remove(s.id)
            }
            val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            p.edit().putStringSet("stopped", (p.getStringSet("stopped", emptySet())!! - s.id).toSet()).apply()
            if (s.agentSessionId != null) {
                SessionStore.markResuming(s.id)
                val sid = s.id
                main.postDelayed({
                    if (SessionStore.isResuming(sid) && !SessionStore.wasResumed(s)) {
                        SessionStore.markResumeFailed(sid, tr("O agente não respondeu a tempo ao retomar."))
                    }
                }, RecoveryPolicy.RESUME_TIMEOUT_MS)
            }
            val prompt = if (s.agentSessionId != null) RecoveryPolicy.safeResumePrompt("retomada manual após interrupção") else s.prompt
            start(ctx, s.agent, prompt, s.cwd, s.agentSessionId, s.model, s.effort, s.mode ?: modeFor(ctx), null)
        }

        /** Modelo/esforço explícitos (null = padrão do agente/modelo); por padrão, os escolhidos para novas tarefas. */
        fun start(ctx: Context, agent: String, prompt: String, cwd: String, resume: String? = null,
                  model: String? = modelFor(ctx, agent), effort: String? = effortFor(ctx, agent), mode: String = modeFor(ctx),
                  attachments: String? = null) {
            ctx.startForegroundService(Intent(ctx, AgentService::class.java).setAction(ACTION_START)
                .putExtra("agent", agent).putExtra("prompt", prompt).putExtra("cwd", cwd)
                .putExtra("mode", mode).putExtra("model", model)
                .putExtra("effort", effort).putExtra("resume", resume).putExtra("attachments", attachments))
        }

        /** Mantém o serviço em primeiro plano enquanto houver um login aberto. */
        fun keepAlive(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, AgentService::class.java).setAction(ACTION_KEEPALIVE))
        }
        const val ACTION_KEEPALIVE = "dev.keepongo.KEEPALIVE"

        fun bootstrap(ctx: Context, agents: List<String>) {
            ctx.startForegroundService(Intent(ctx, AgentService::class.java).setAction(ACTION_BOOTSTRAP)
                .putExtra("agents", agents.toTypedArray()))
        }

        /** Modo de permissões ao vivo: o núcleo reavalia pedidos pendentes e futuros sem reiniciar o agente. */
        fun setMode(session: String, mode: String) = runCatching { NativeCore.setMode(session, mode) }.getOrDefault(false)

        /** Exclui a conversa: encerra o que estiver rodando (sem retomada) e apaga o histórico local. */
        fun deleteConversation(ctx: Context, key: String) {
            for (s in SessionStore.conversation(key))
                if (s.status == Status.RUNNING || s.status == Status.WAITING_YOU) stop(ctx, s.id)
            SessionStore.delete(key)
        }

        fun stop(ctx: Context, session: String) {
            ctx.startService(Intent(ctx, AgentService::class.java).setAction(ACTION_STOP).putExtra("session", session))
        }
    }
}
