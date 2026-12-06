package nl.mikem.aod

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.TemporalAdjusters

/**
 * Запасной список праздников без интернета: Россия, Нидерланды, Греция и международные.
 * Когда есть интернет, праздники берутся с calend.ru (см. Feeds).
 */
object Holidays {
    private val FIXED: Map<MonthDay, String> = mapOf(
        MonthDay.of(1, 1) to "Новый год",
        MonthDay.of(1, 25) to "Татьянин день, День студентов",
        MonthDay.of(2, 14) to "День святого Валентина",
        MonthDay.of(2, 23) to "День защитника Отечества",
        MonthDay.of(3, 8) to "Международный женский день",
        MonthDay.of(3, 25) to "День независимости Греции",
        MonthDay.of(4, 1) to "День смеха",
        MonthDay.of(4, 12) to "День космонавтики",
        MonthDay.of(4, 27) to "Koningsdag — День короля в Нидерландах",
        MonthDay.of(5, 1) to "Праздник Весны и Труда",
        MonthDay.of(5, 4) to "Dodenherdenking — День памяти в Нидерландах",
        MonthDay.of(5, 5) to "Bevrijdingsdag — День освобождения Нидерландов",
        MonthDay.of(5, 9) to "День Победы",
        MonthDay.of(6, 1) to "Международный день защиты детей",
        MonthDay.of(6, 6) to "Пушкинский день, День русского языка",
        MonthDay.of(6, 12) to "День России",
        MonthDay.of(6, 22) to "День памяти и скорби",
        MonthDay.of(7, 8) to "День семьи, любви и верности",
        MonthDay.of(9, 1) to "День знаний",
        MonthDay.of(10, 1) to "Международный день пожилых людей",
        MonthDay.of(10, 5) to "День учителя",
        MonthDay.of(10, 28) to "День «Охи» в Греции",
        MonthDay.of(11, 4) to "День народного единства",
        MonthDay.of(11, 11) to "Sint-Maarten — День святого Мартина",
        MonthDay.of(12, 5) to "Pakjesavond — вечер Синтерклааса",
        MonthDay.of(12, 12) to "День Конституции России",
        MonthDay.of(12, 25) to "Католическое Рождество, Kerstmis",
        MonthDay.of(12, 31) to "Канун Нового года",
    )

    fun today(date: LocalDate = LocalDate.now()): List<String> {
        val out = ArrayList<String>()
        FIXED[MonthDay.from(date)]?.let { out.add(it) }
        val secondSunMay = LocalDate.of(date.year, 5, 1)
            .with(TemporalAdjusters.dayOfWeekInMonth(2, DayOfWeek.SUNDAY))
        if (date == secondSunMay) out.add("Moederdag — День матери в Нидерландах")
        val thirdSunJune = LocalDate.of(date.year, 6, 1)
            .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.SUNDAY))
        if (date == thirdSunJune) out.add("Vaderdag — День отца")
        val lastSunNov = LocalDate.of(date.year, 11, 30)
            .with(TemporalAdjusters.lastInMonth(DayOfWeek.SUNDAY))
        if (date == lastSunNov) out.add("День матери в России")
        if (date == Church.pascha(date.year)) out.add("Пасха")
        return out
    }
}
