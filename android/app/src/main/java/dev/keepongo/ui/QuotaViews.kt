// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import dev.keepongo.core.*
import kotlin.math.roundToInt

/**
 * Indicador circular compacto de cota consumida (0% = intacta, 100% = esgotada).
 * Fica à esquerda do botão de três pontinhos nos cartões de agentes conectados.
 */
class QuotaRingView(private val a: MainActivity) : View(a) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Ui.bold
    }
    private val oval = RectF()
    private var targetPercent: Float? = null
    private var shownPercent: Float = 0f
    private var loading = false
    private var anim: ValueAnimator? = null

    init {
        val sz = a.dp(34)
        minimumWidth = sz; minimumHeight = sz
    }

    fun bind(percent: Double?, isLoading: Boolean) {
        loading = isLoading
        val next = percent?.toFloat()?.coerceIn(0f, 100f)
        if (next == null) {
            anim?.cancel()
            targetPercent = null
            shownPercent = 0f
            contentDescription = if (isLoading) tr("Consultando cota") else tr("Cota indisponível")
            invalidate()
            return
        }
        val prev = if (targetPercent != null) shownPercent else 0f
        targetPercent = next
        contentDescription = tr("Cota consumida: {0}%", I18n.num(next.roundToInt()))
        if (kotlin.math.abs(next - prev) < 0.5f) {
            shownPercent = next
            invalidate()
        } else {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(prev, next).apply {
                duration = 380
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    shownPercent = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val sw = a.dp(3).toFloat()
        val pad = sw / 2f + a.dp(2)
        oval.set(pad, pad, w - pad, h - pad)
        track.strokeWidth = sw
        track.color = Ui.p.tint(Ui.p.muted, 0x2E)
        c.drawOval(oval, track)

        val tp = targetPercent
        if (tp != null) {
            arc.strokeWidth = sw
            arc.color = when {
                shownPercent >= 90f -> Ui.p.danger
                shownPercent >= 70f -> Ui.p.warn
                else -> Ui.p.accent
            }
            val sweep = (shownPercent / 100f) * 360f
            if (sweep > 0.5f) c.drawArc(oval, -90f, sweep, false, arc)
            label.color = Ui.p.text
            label.textSize = a.dp(9).toFloat()
            val txt = "${shownPercent.roundToInt()}%"
            val y = h / 2f - (label.descent() + label.ascent()) / 2f
            c.drawText(txt, w / 2f, y, label)
        } else {
            label.color = Ui.p.muted
            label.textSize = a.dp(10).toFloat()
            val txt = if (loading) "…" else "—"
            val y = h / 2f - (label.descent() + label.ascent()) / 2f
            c.drawText(txt, w / 2f, y, label)
        }
    }
}

/** Área expansível com detalhes das cotas (grupos independentes, janelas e renovação). */
class QuotaDetailPanel(private val a: MainActivity) {
    val root: LinearLayout = a.vbox().apply {
        visibility = View.GONE
        setPadding(0, a.dp(10), 0, a.dp(2))
    }

    fun bind(spec: AgentSpec, snap: QuotaSnapshot?, loading: Boolean, expanded: Boolean) {
        root.visibility = if (expanded) View.VISIBLE else View.GONE
        if (!expanded) return
        root.removeAllViews()

        // Divisor sutil
        root.addView(View(a).apply { setBackgroundColor(Ui.p.outline) },
            LinearLayout.LayoutParams(MATCH, a.dp(1)).apply { bottomMargin = a.dp(10) })

        val now = System.currentTimeMillis()
        // Cabeçalho: plano (só quando confiável) + estado da leitura + botão atualizar
        root.addView(a.hbox().apply {
            gravity = Gravity.CENTER_VERTICAL
            val title = if (snap?.plan != null) tr("{0} · Cota", snap.plan) else tr("Cota · {0}", spec.name)
            val ageText = when {
                loading -> tr("atualizando…")
                snap == null || !snap.available -> tr("indisponível")
                snap.isStale(now, QuotaStore.TTL_MS) -> tr("desatualizado · {0}", QuotaLogic.formatAge(snap.fetchedMs, now))
                else -> tr("atualizado {0}", QuotaLogic.formatAge(snap.fetchedMs, now))
            }
            addView(a.vbox().apply {
                addView(a.text(title, T.Label))
                addView(a.text(ageText, T.Caption,
                    if (snap != null && snap.available && snap.isStale(now, QuotaStore.TTL_MS)) Ui.p.warn else Ui.p.muted))
            }, lp(0, WRAP, 1f))
            addView(IconView(a, Icon.REFRESH, Ui.p.accent, 18).apply {
                background = a.touchable(null, 999f)
                contentDescription = tr("Atualizar cota")
                onTap {
                    if (spec.id == "claude") {
                        Toast.makeText(a, tr("A cota do Claude atualiza automaticamente durante as tarefas"), Toast.LENGTH_SHORT).show()
                    } else {
                        QuotaStore.refresh(a, spec.id, force = true)
                    }
                }
            }, LinearLayout.LayoutParams(a.dp(36), a.dp(36)))
        })

        if (snap == null || !snap.available || snap.groups.isEmpty()) {
            val msg = snap?.error?.let { QuotaLogic.displayError(it) } ?: if (spec.id == "claude") tr("Será exibida após executar uma tarefa") else tr("Sem dados de cota disponíveis")
            root.addView(a.text(msg, T.Caption, Ui.p.muted), lp().margins(t = a.dp(8)))
            return
        }

        for (g in snap.groups) {
            if (g.name != null) {
                root.addView(a.text(g.name, T.Caption, Ui.p.text).apply { typeface = Ui.bold }, lp().margins(t = a.dp(10)))
            }
            for (w in g.windows) {
                val pct = w.usedPercent.roundToInt().coerceIn(0, 100)
                val col = when {
                    pct >= 90 -> Ui.p.danger
                    pct >= 70 -> Ui.p.warn
                    else -> Ui.p.accent
                }
                val reset = QuotaLogic.formatReset(w.resetsAtMs, now)
                root.addView(a.vbox().apply {
                    addView(a.hbox().apply {
                        addView(a.text(QuotaLogic.displayLabel(w), T.Caption, Ui.p.text), lp(0, WRAP, 1f))
                        val right = buildString {
                            append(tr("{0}% usado", I18n.num(pct)))
                            if (reset != null) append(" · ").append(reset)
                        }
                        addView(a.text(right, T.Caption, Ui.p.muted))
                    })
                    addView(ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = pct
                        progressDrawable.setTint(col)
                    }, LinearLayout.LayoutParams(MATCH, a.dp(6)).apply { topMargin = a.dp(3) })
                }, lp().margins(t = a.dp(8)))
            }
        }
    }
}
