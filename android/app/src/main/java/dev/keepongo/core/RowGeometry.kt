package dev.keepongo.core

/** Geometria pura da linha do compositor (testável na JVM). Unidades: px. */
object RowGeometry {
    data class Slots(val leadingLeft: Int, val fieldLeft: Int, val fieldWidth: Int, val trailingLeft: Int, val total: Int)

    /** Botões de tamanho fixo nas pontas; o campo ocupa só o espaço restante (nunca negativo). */
    fun compute(width: Int, leading: Int, trailing: Int, gap: Int): Slots {
        val w = maxOf(0, width)
        val field = maxOf(0, w - leading - trailing - 2 * gap)
        val fieldLeft = leading + gap
        return Slots(0, fieldLeft, field, fieldLeft + field + gap, w)
    }

    /** Verificação usada nos testes e na auditoria: sem sobreposição e dentro dos limites. */
    fun valid(s: Slots, leading: Int, trailing: Int): Boolean =
        s.leadingLeft >= 0 && s.leadingLeft + leading <= s.fieldLeft &&
            s.fieldLeft + s.fieldWidth <= s.trailingLeft &&
            (s.total < leading + trailing || s.trailingLeft + trailing <= s.total)
}
