// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import dev.keepongo.core.*
import kotlin.math.abs

/**
 * Lista unificada (0.7.4): pastas e conversas intercaladas, pastas expansíveis com suas conversas,
 * reorganização livre por arrastar (pressionar e segurar), deslizar para mover e menu ⋯ em cada cartão.
 * Tudo muda só a organização (FolderStore): nenhum agente é interrompido e nada do projeto é tocado.
 */
class OrgList(private val a: MainActivity, private val onConvMenu: (View, String) -> Unit) {
    sealed class Row {
        abstract val token: String
        data class Fold(val f: Folder, val count: Int, val running: Int, val waiting: Int, val expanded: Boolean) : Row() {
            override val token get() = "f:" + f.id
        }
        data class Conv(val key: String, val chain: List<Session>, val folderId: String?, val flat: Boolean) : Row() {
            override val token get() = "s:$key"
        }
    }

    var rows: List<Row> = emptyList(); private set
    /** Lista lateral (telas largas): cartões mais compactos. */
    var dense = false
    /** Conversa aberta na área central (telas largas): destaque discreto. */
    var selectedKey: String? = null
    var query = ""
    private val list = DragList()
    val view = FrameLayout(a).apply { addView(list, FrameLayout.LayoutParams(MATCH, MATCH)) }
    private val adapter = Adapter()
    private val touchSlop = ViewConfiguration.get(a).scaledTouchSlop
    private val animateIn = HashSet<String>()

    init {
        list.apply {
            divider = null; dividerHeight = 0; selector = android.graphics.drawable.ColorDrawable(0)
            clipToPadding = false; isVerticalScrollBarEnabled = false
            adapter = this@OrgList.adapter
        }
    }

    fun addHeader(v: View) = list.addHeaderView(v, null, false)
    fun setPadding(h: Int, bottom: Int) = list.setPadding(h, 0, h, bottom)
    val isEmpty get() = rows.isEmpty()

    fun update() {
        if (list.dragging != null) return // não reorganiza a lista no meio de um arraste
        rows = build()
        adapter.notifyDataSetChanged()
    }

    private fun build(): List<Row> {
        val convs = SessionStore.conversations().associate { it.first to it.second }
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) return convs.filter { (k, chain) ->
            (SessionStore.title(k) ?: chain.first().prompt).lowercase().contains(q) || Agents.name(chain.last().agent).lowercase().contains(q) ||
                (FoldersUI.name(SessionStore.folderOf(k))?.lowercase()?.contains(q) ?: false)
        }.map { (k, chain) -> Row.Conv(k, chain, SessionStore.folderOf(k), flat = true) }
        val l = SessionStore.layout()
        val out = ArrayList<Row>()
        for (e in l.root) when (e) {
            is Entry.S -> convs[e.key]?.let { out += Row.Conv(e.key, it, null, false) }
            is Entry.F -> {
                val kids = l.children[e.folder.id].orEmpty().mapNotNull { k -> convs[k]?.let { k to it } }
                val open = SessionStore.isExpanded(e.folder.id)
                out += Row.Fold(e.folder, kids.size, kids.count { it.second.last().status == Status.RUNNING },
                    kids.count { it.second.last().status == Status.WAITING_YOU }, open)
                if (open) kids.forEach { (k, c) -> out += Row.Conv(k, c, e.folder.id, false) }
            }
        }
        return out
    }

    // ───────────── pastas: abrir e fechar com animação ─────────────

    fun toggle(f: Folder) {
        val open = !SessionStore.isExpanded(f.id)
        if (open) {
            SessionStore.setExpanded(f.id, true)
            animateIn.addAll(SessionStore.layout().children[f.id].orEmpty())
            update()
        } else {
            // Contrai: as conversas da pasta saem com fade/deslize e só então a lista é refeita
            val views = visibleRows().filter { (r, _) -> r is Row.Conv && r.folderId == f.id }.map { it.second }
            if (views.isEmpty()) { SessionStore.setExpanded(f.id, false); update(); return }
            views.forEachIndexed { i, v -> v.animate().alpha(0f).translationY(-a.dpf(8f)).setStartDelay((views.size - 1 - i) * 12L).setDuration(130).start() }
            list.postDelayed({ SessionStore.setExpanded(f.id, false); update() }, 150L + views.size * 12L)
        }
    }

    private fun visibleRows(): List<Pair<Row, View>> = (0 until list.childCount).mapNotNull { i ->
        val pos = list.firstVisiblePosition + i - list.headerViewsCount
        if (pos in rows.indices) rows[pos] to list.getChildAt(i) else null
    }

    // ───────────── adaptador ─────────────

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = rows[i].token.hashCode().toLong()
        override fun hasStableIds() = true
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (rows[i] is Row.Fold) 0 else 1
        override fun isEnabled(position: Int) = false
        override fun getView(i: Int, convert: View?, parent: ViewGroup?): View {
            val r = rows[i]
            val v = when (r) {
                is Row.Fold -> ((convert?.tag as? FoldHolder) ?: FoldHolder()).also { it.bind(r) }.root
                is Row.Conv -> ((convert?.tag as? ConvHolder) ?: ConvHolder()).also { it.bind(r) }.root
            }
            v.animate().cancel()
            v.translationX = 0f; v.translationY = 0f
            v.alpha = if (list.dragging?.token == r.token) 0.25f else 1f
            if (r is Row.Conv && animateIn.remove(r.key)) {
                val order = rows.subList(0, i).count { it is Row.Conv && it.folderId == r.folderId }
                v.alpha = 0f; v.translationY = -a.dpf(10f)
                v.animate().alpha(1f).translationY(0f).setStartDelay(order * 28L).setDuration(200)
                    .setInterpolator(DecelerateInterpolator(1.5f)).start()
            }
            return v
        }
    }

    /** Ícone de pasta desenhado (sem imagens no APK). */
    private class FolderIcon(ctx: android.content.Context, val sizeDp: Int) : View(ctx) {
        private val s = ctx.dp(sizeDp)
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.tint(Ui.p.accent, 0x26) }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.accent; style = Paint.Style.STROKE; strokeWidth = ctx.dpf(1.6f); strokeJoin = Paint.Join.ROUND }
        private val path = Path()
        var open = false; set(v) { field = v; invalidate() }
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(s, s)
        override fun onDraw(c: Canvas) {
            val r = s * 0.28f
            c.drawRoundRect(0f, 0f, s.toFloat(), s.toFloat(), r, r, bg)
            val l = s * 0.24f; val t = s * 0.30f; val rr = s * 0.76f; val b = s * 0.72f
            path.reset()
            path.moveTo(l, b); path.lineTo(l, t); path.lineTo(l + s * 0.18f, t); path.lineTo(l + s * 0.24f, t + s * 0.07f)
            path.lineTo(rr, t + s * 0.07f); path.lineTo(rr, b); path.close()
            c.drawPath(path, ink)
            if (open) c.drawLine(l, t + s * 0.18f, rr, t + s * 0.18f, ink)
        }
    }

    /** Botão ⋯ no canto direito (o pressionar e segurar agora é reservado ao arraste). */
    private fun dots(f: (View) -> Unit) = IconView(a, Icon.MORE, Ui.p.muted, 18).apply {
        background = a.touchable(null, 999f)
        contentDescription = tr("Mais opções")
        setOnClickListener { v -> f(v) }
    }

    private inner class FoldHolder {
        val chevron = IconView(a, Icon.CHEVRON, Ui.p.muted, 16)
        val icon = FolderIcon(a, 34)
        val name = a.text("", T.Body, lines = 1).apply { typeface = Ui.medium }
        val meta = a.text("", T.Caption, Ui.p.muted, lines = 1)
        var row: Row.Fold? = null
        var lastOpen: Boolean? = null
        val more = dots { v -> row?.let { r -> FoldersUI.menu(a, v, r.f, open = { if (!SessionStore.isExpanded(r.f.id)) toggle(r.f) }) { update() } } }
        val card = a.hbox(12, 12).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = a.touchable(a.shape(Ui.p.surface, 20f, if (Ui.p.dark) null else Ui.p.outline))
            addView(chevron, LinearLayout.LayoutParams(a.dp(18), a.dp(18)))
            addView(icon, lp(WRAP).margins(l = a.dp(4)))
            addView(a.vbox().apply { addView(name); addView(meta, lp().margins(t = a.dp(3))) }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(4)))
            addView(more, LinearLayout.LayoutParams(a.dp(36), a.dp(36)))
        }
        val root: View = FrameLayout(a).apply { setPadding(0, 0, 0, a.dp(8)); addView(card); tag = this@FoldHolder }

        init { attachGestures(card, { row }, onTap = { row?.let { toggle(it.f) } }, swipe = false) }

        fun bind(r: Row.Fold) {
            row = r
            name.text = r.f.name
            val parts = mutableListOf(trn(r.count, "{0} conversa", "{0} conversas"))
            if (r.running > 0) parts += tr("{0} trabalhando", I18n.num(r.running))
            if (r.waiting > 0) parts += tr("{0} aguardando você", I18n.num(r.waiting))
            meta.text = parts.joinToString(" · ")
            meta.setTextColor(if (r.waiting > 0) Ui.p.warn else if (r.running > 0) Ui.p.accent else Ui.p.muted)
            icon.open = r.expanded
            val target = if (r.expanded) (if (I18n.rtl) -90f else 90f) else 0f // RTL: o chevron espelhado gira ao contrário
            if (lastOpen != null && lastOpen != r.expanded) chevron.animate().rotation(target).setDuration(180).start()
            else chevron.rotation = target
            lastOpen = r.expanded
            val pad = if (dense) 9 else 12
            card.setPadding(a.dp(10), a.dp(pad), a.dp(6), a.dp(pad))
        }
    }

    private inner class ConvHolder {
        val avatarBox = FrameLayout(a)
        val title = a.text("", T.Body, lines = 2).apply { typeface = Ui.medium }
        val meta = a.text("", T.Caption, Ui.p.muted, lines = 1)
        val pillBox = FrameLayout(a)
        val bar = ActivityBar(a)
        val guide = View(a).apply { background = a.shape(Ui.p.tint(Ui.p.accent, 0x40), 999f) }
        var row: Row.Conv? = null
        val more = dots { v -> row?.let { onConvMenu(v, it.key) } }
        val card = a.vbox(14, 12).apply {
            addView(a.hbox().apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(avatarBox)
                addView(a.vbox().apply { addView(title); addView(meta, lp().margins(t = a.dp(4))) }, lp(0, WRAP, 1f).margins(l = a.dp(12), r = a.dp(6)))
                addView(pillBox)
                addView(more, LinearLayout.LayoutParams(a.dp(34), a.dp(34)).margins(l = a.dp(2)))
            })
            addView(bar, lp().margins(t = a.dp(10)))
        }
        val root: View = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, a.dp(8))
            addView(guide, LinearLayout.LayoutParams(a.dp(2), MATCH).margins(l = a.dp(17), r = a.dp(11)))
            addView(card, lp(0, WRAP, 1f))
            tag = this@ConvHolder
        }

        init { attachGestures(card, { row }, onTap = { row?.let { a.openConversation(it.key) } }, swipe = true) }

        fun bind(r: Row.Conv) {
            row = r
            val last = r.chain.last(); val first = r.chain.first()
            val spec = Agents.get(last.agent)
            guide.visibility = if (r.folderId != null && !r.flat) View.VISIBLE else View.GONE
            avatarBox.removeAllViews()
            avatarBox.addView(Avatar(a, spec?.color ?: Ui.p.accent, spec?.glyph ?: "?", if (dense) 30 else 38).apply { live = last.status == Status.RUNNING })
            title.text = SessionStore.title(r.key) ?: first.prompt
            title.maxLines = if (dense) 1 else 2
            val (label, color) = statusOf(last)
            val parts = mutableListOf<String>()
            if (r.flat) FoldersUI.name(r.folderId)?.let { parts += it }
            if (dense) parts += label
            parts += Agents.name(last.agent) + ((last.modelUsed ?: last.model)?.let { " · " + Catalog.displayName(a, last.agent, it) } ?: "")
            parts += ago(last.lastEventMs)
            if (!dense) {
                val tools = r.chain.sumOf { s -> s.cards.count { it.kind == "tool" } }
                val files = r.chain.flatMap { s -> s.cards.filter { it.kind == "file" }.map { it.body } }.toSet().size
                if (tools > 0) parts += trn(tools, "{0} ação", "{0} ações")
                if (files > 0) parts += trn(files, "{0} arquivo", "{0} arquivos")
                val cost = r.chain.sumOf { it.costUsd }
                if (cost > 0.0005) parts += java.text.NumberFormat.getCurrencyInstance(I18n.locale()).apply { currency = java.util.Currency.getInstance("USD") }.format(cost)
            }
            meta.text = parts.joinToString(" · ")
            meta.setTextColor(if (dense && last.status != Status.DONE) color else Ui.p.muted)
            pillBox.removeAllViews()
            if (!dense) pillBox.addView(a.pill(label, color))
            bar.visibility = if (last.status == Status.RUNNING && !dense) View.VISIBLE else View.GONE
            val sel = r.key == selectedKey
            card.background = a.touchable(a.shape(if (sel) Ui.p.tint(Ui.p.accent, 0x22) else Ui.p.surface, if (dense) 16f else 20f,
                if (sel) Ui.p.tint(Ui.p.accent, 0x99) else if (Ui.p.dark) null else Ui.p.outline), if (dense) 16f else 20f)
            val p = if (dense) 9 else 12
            card.setPadding(a.dp(if (dense) 10 else 14), a.dp(p), a.dp(4), a.dp(p))
            (guide.layoutParams as LinearLayout.LayoutParams).apply { leftMargin = a.dp(if (dense) 12 else 17); rightMargin = a.dp(if (dense) 8 else 11) }
        }
    }

    // ───────────── gestos do cartão ─────────────

    /**
     * Toque abre; pressionar e segurar inicia o ARRASTE; deslizar na horizontal (conversas) abre "Mover para pasta"
     * (gesto da 0.7.3 mantido como alternativa); rolar na vertical continua com a lista.
     */
    private fun attachGestures(card: View, row: () -> Row?, onTap: () -> Unit, swipe: Boolean) {
        var downX = 0f; var downY = 0f; var lastRawY = 0f
        var longFired = false; var swiping = false; var moved = false
        val swipeAt = a.dpf(84f)
        val long = Runnable {
            val r = row() ?: return@Runnable
            if (query.isNotBlank()) return@Runnable // na busca a lista é plana: sem reordenar
            longFired = true
            card.isPressed = false
            card.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            list.begin(r, card.parent as View, lastRawY)
        }
        card.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; lastRawY = e.rawY
                    longFired = false; swiping = false; moved = false
                    v.isPressed = true
                    v.postDelayed(long, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    lastRawY = e.rawY
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!longFired && !swiping && !moved) {
                        if (swipe && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.5f) {
                            swiping = true; v.removeCallbacks(long); v.isPressed = false
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (abs(dy) > touchSlop || abs(dx) > touchSlop) {
                            moved = true; v.removeCallbacks(long); v.isPressed = false
                        }
                    }
                    if (swiping) {
                        v.translationX = dx.coerceIn(-swipeAt * 1.3f, swipeAt * 1.3f) * 0.7f
                        v.alpha = 1f - (abs(dx) / (swipeAt * 4)).coerceAtMost(0.3f)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    v.removeCallbacks(long); v.isPressed = false
                    val dx = e.rawX - downX
                    when {
                        swiping -> {
                            v.animate().translationX(0f).alpha(1f).setDuration(160).start()
                            val r = row()
                            if (abs(dx) >= swipeAt && r is Row.Conv) {
                                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                FoldersUI.pick(a, v, r.key) { update() }
                            }
                        }
                        longFired -> list.drop()
                        !moved -> v.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(long); v.isPressed = false
                    if (swiping) v.animate().translationX(0f).alpha(1f).setDuration(160).start()
                    // Se o arraste começou, a lista assumiu o gesto (o cartão recebe CANCEL): nada a desfazer aqui
                }
            }
            true
        }
        card.setOnClickListener { onTap() }
    }

    // ───────────── arrastar e soltar ─────────────

    /** ListView que, durante o arraste, assume o gesto: sombra flutuante, alvo, indicador e rolagem nas bordas. */
    private inner class DragList : ListView(a) {
        var dragging: Row? = null
        private var ghost: ImageView? = null
        private var grabDy = 0f
        private var y = 0f
        /** Destino calculado: pasta (null = lista principal) e item antes do qual inserir (null = fim). */
        private var tParent: String? = null
        private var tBefore: String? = null
        private var tValid = false
        private var lineY = -1f
        private var lineIndent = 0f
        private var into: RectF? = null
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.accent; strokeWidth = a.dpf(3f); strokeCap = Paint.Cap.ROUND }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.accent }
        private val intoFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.tint(Ui.p.accent, 0x2C) }
        private val intoStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.p.accent; style = Paint.Style.STROKE; strokeWidth = a.dpf(2f) }
        private val loc = IntArray(2)
        private var scrollSpeed = 0f
        private val scroller = object : Runnable {
            override fun run() {
                if (dragging == null || scrollSpeed == 0f) return
                scrollListBy(scrollSpeed.toInt())
                target(); invalidate()
                postOnAnimation(this)
            }
        }

        fun begin(r: Row, rowView: View, rawY: Float) {
            if (r is Row.Fold && r.expanded) { SessionStore.setExpanded(r.f.id, false); dragging = null; this@OrgList.update() }
            dragging = r
            getLocationOnScreen(loc)
            y = rawY - loc[1]
            val bmp = runCatching {
                Bitmap.createBitmap(rowView.width.coerceAtLeast(1), rowView.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { rowView.draw(Canvas(it)) }
            }.getOrNull()
            grabDy = y - rowView.top
            ghost = ImageView(a).apply {
                setImageBitmap(bmp); elevation = a.dpf(16f); alpha = 0.96f
                pivotX = rowView.width / 2f; pivotY = grabDy
                translationX = rowView.left.toFloat(); translationY = rowView.top.toFloat()
                animate().scaleX(1.03f).scaleY(1.03f).setDuration(120).start()
            }
            view.addView(ghost, FrameLayout.LayoutParams(rowView.width, rowView.height))
            this@OrgList.adapter.notifyDataSetChanged() // o item de origem fica translúcido
            parent?.requestDisallowInterceptTouchEvent(true)
            target(); invalidate()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = if (dragging != null) true else super.onInterceptTouchEvent(ev)

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (dragging == null) return super.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> move(ev.rawY)
                MotionEvent.ACTION_UP -> drop()
                MotionEvent.ACTION_CANCEL -> drop(cancel = true)
            }
            return true
        }

        private fun move(rawY: Float) {
            getLocationOnScreen(loc)
            y = rawY - loc[1]
            ghost?.translationY = y - grabDy
            // Rolagem automática perto das bordas, proporcional à proximidade
            val edge = a.dpf(64f); val max = a.dpf(18f)
            scrollSpeed = when {
                y < edge -> -max * ((edge - y) / edge).coerceIn(0f, 1f)
                y > height - edge -> max * ((y - (height - edge)) / edge).coerceIn(0f, 1f)
                else -> 0f
            }
            if (scrollSpeed != 0f) { removeCallbacks(scroller); postOnAnimation(scroller) }
            target(); invalidate()
        }

        private fun nextRootToken(p: Int): String? {
            for (j in p + 1 until rows.size) { val r = rows[j]; if (r is Row.Fold || (r is Row.Conv && r.folderId == null)) return r.token }
            return null
        }
        private fun nextSiblingIn(p: Int, folder: String): String? {
            val r = rows.getOrNull(p + 1)
            return if (r is Row.Conv && r.folderId == folder) r.token else null
        }
        private fun firstChildOf(p: Int, folder: String) = nextSiblingIn(p, folder)

        /** Calcula o destino sob o dedo e a forma do feedback (linha de inserção ou pasta realçada). */
        private fun target() {
            val d = dragging ?: return
            into = null; lineY = -1f; tValid = false
            val isFolder = d is Row.Fold
            var hit = -1; var top = 0; var bottom = 0
            for (i in 0 until childCount) {
                val pos = firstVisiblePosition + i - headerViewsCount
                if (pos !in rows.indices) continue
                val c = getChildAt(i)
                if (y >= c.top && y < c.bottom) { hit = pos; top = c.top; bottom = c.bottom; break }
                if (y >= c.bottom) { hit = pos; top = c.top; bottom = c.bottom } // abaixo do último: fim
            }
            if (hit < 0) { tParent = null; tBefore = rows.firstOrNull()?.token; lineY = 0f; lineIndent = 0f; tValid = true; return }
            val r = rows[hit]
            val rel = ((y - top) / (bottom - top).coerceAtLeast(1)).coerceIn(0f, 1.2f)
            val indent = a.dpf(30f)
            when {
                r is Row.Fold && !isFolder && rel in 0.25f..0.75f -> {
                    tParent = r.f.id; tBefore = if (r.expanded) firstChildOf(hit, r.f.id) else null
                    into = RectF(paddingLeft.toFloat(), top.toFloat(), (width - paddingRight).toFloat(), (bottom - a.dp(8)).toFloat())
                }
                r is Row.Fold && rel < 0.5f -> { tParent = null; tBefore = r.token; lineY = top.toFloat(); lineIndent = 0f }
                r is Row.Fold && r.expanded && !isFolder -> { tParent = r.f.id; tBefore = firstChildOf(hit, r.f.id); lineY = bottom - a.dpf(4f); lineIndent = indent }
                r is Row.Fold -> { tParent = null; tBefore = nextRootToken(hit); lineY = bottom - a.dpf(4f); lineIndent = 0f }
                r is Row.Conv && r.folderId != null && isFolder -> { tParent = null; tBefore = nextRootToken(hit); lineY = bottom - a.dpf(4f); lineIndent = 0f }
                r is Row.Conv && r.folderId != null -> {
                    tParent = r.folderId
                    if (rel < 0.5f) { tBefore = r.token; lineY = top.toFloat() } else {
                        val sib = nextSiblingIn(hit, r.folderId)
                        // Abaixo da última conversa da pasta (metade inferior): sai da pasta para a lista principal
                        if (sib == null && rel > 0.8f) { tParent = null; tBefore = nextRootToken(hit); lineY = bottom - a.dpf(4f); lineIndent = 0f; tValid = true; return }
                        tBefore = sib; lineY = bottom - a.dpf(4f)
                    }
                    lineIndent = indent
                }
                r is Row.Conv -> { tParent = null; lineIndent = 0f
                    if (rel < 0.5f) { tBefore = r.token; lineY = top.toFloat() } else { tBefore = nextRootToken(hit); lineY = bottom - a.dpf(4f) } }
            }
            tValid = true
        }

        fun drop(cancel: Boolean = false) {
            val d = dragging ?: return
            removeCallbacks(scroller); scrollSpeed = 0f
            val parentId = tParent; val before = tBefore
            dragging = null
            val g = ghost; ghost = null
            g?.animate()?.alpha(0f)?.scaleX(1f)?.scaleY(1f)?.setDuration(140)?.withEndAction { view.removeView(g) }?.start()
            into = null; lineY = -1f
            var changed = false
            if (!cancel && tValid && before != d.token) {
                val sameSpot = d is Row.Conv && d.folderId == parentId && before == rows.getOrNull(rows.indexOfFirst { it.token == d.token } + 1)?.token
                if (!sameSpot) changed = SessionStore.place(d.token, parentId, before)
                if (changed) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (d is Row.Conv && d.folderId != parentId) {
                        if (parentId != null) { SessionStore.setExpanded(parentId, true); animateIn.add(d.key) }
                        Toast.makeText(a, if (parentId == null) tr("Conversa na lista principal") else tr("Conversa movida para \"{0}\"", FoldersUI.name(parentId)), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            this@OrgList.update()
            invalidate()
        }

        override fun dispatchDraw(c: Canvas) {
            super.dispatchDraw(c)
            if (dragging == null) return
            into?.let { r -> val rad = a.dpf(20f); c.drawRoundRect(r, rad, rad, intoFill); c.drawRoundRect(r, rad, rad, intoStroke) }
            if (lineY >= 0f) {
                val x0 = paddingLeft + lineIndent; val yy = lineY.coerceAtLeast(a.dpf(3f))
                c.drawLine(x0 + a.dpf(6f), yy, (width - paddingRight).toFloat(), yy, linePaint)
                c.drawCircle(x0 + a.dpf(4f), yy, a.dpf(4.5f), dotPaint)
            }
        }
    }
}
