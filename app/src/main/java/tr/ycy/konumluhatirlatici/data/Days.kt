package tr.ycy.konumluhatirlatici.data

import java.util.Calendar

/** Türkçe gün adları ile Calendar arasında dönüşüm. */
object Days {
    val names = listOf("pazartesi", "salı", "çarşamba", "perşembe", "cuma", "cumartesi", "pazar")

    /** "Salı", "sali", "SALI" -> "salı". Tanınmazsa null. */
    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim().lowercase(java.util.Locale.forLanguageTag("tr"))
            .replace('ı', 'i').replace('ş', 's').replace('ç', 'c')
            .replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o')
        if (s in setOf("her gun", "hergun", "her", "null", "yok", "")) return null
        names.firstOrNull { ascii(it) == s }?.let { return it }
        // "cumaya", "cumartesiye" gibi ekli halleri: en uzun ad önce denenir (cumartesi > cuma)
        return names.sortedByDescending { it.length }.firstOrNull { s.startsWith(ascii(it)) }
    }

    private fun ascii(s: String) = s.replace('ı', 'i').replace('ş', 's').replace('ç', 'c')
        .replace('ğ', 'g').replace('ü', 'u').replace('ö', 'o')

    /** 1 = Pazartesi ... 7 = Pazar */
    fun todayIndex(cal: Calendar = Calendar.getInstance()): Int {
        val d = cal.get(Calendar.DAY_OF_WEEK) // Pazar = 1
        return if (d == Calendar.SUNDAY) 7 else d - 1
    }

    fun todayName(): String = names[todayIndex() - 1]

    fun matchesToday(day: String?): Boolean = day == null || day == todayName()

    fun display(day: String?): String = day?.replaceFirstChar { it.titlecase(java.util.Locale.forLanguageTag("tr")) } ?: "Her gün"
}
