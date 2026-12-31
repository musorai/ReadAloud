// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.resources

import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

class Phase0StringsContractTest {
    private val resDir = listOf("src/main/res", "app/src/main/res")
        .map(::File)
        .first(File::exists)
    private val englishFile = resDir.resolve("values/strings.xml")
    private val russianFile = resDir.resolve("values-ru/strings.xml")

    private val expected = mapOf(
        "jump_undo_label" to ("Undo" to "Отменить"),
        "sleep_rewind_snackbar" to ("Rewound %1\$s from sleep timer" to "Отмотано на %1\$s после таймера сна"),
        "ui_licenses" to ("Open-source licenses" to "Лицензии ПО"),
        "ui_safe_mode" to ("Database recovery mode" to "Режим восстановления базы"),
        "uix_non_affil" to (
            "ReadAloud is an independent app, not affiliated with BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre, or Kobo." to
                "ReadAloud — независимое приложение, не связанное с BookOrbit, Lirelle, Absorb, Audiobookshelf, Calibre и Kobo."
        ),
        "uix_safety_copy_ok" to ("Safety copy verified — export enabled" to "Резервная копия проверена — экспорт доступен"),
        "uix7_restore_safety_copy" to ("Restore from safety copy" to "Восстановить из защитной копии"),
        "uix_srv_source_code" to ("Source code" to "Исходный код"),
        "ux_retry_safety_copy" to ("Retry safety copy" to "Повторить резервное копирование"),
        "ux_licenses_copyright_notices_open_source_software_bundled" to (
            "Licenses and copyright notices for the open-source software bundled in ReadAloud." to
                "Лицензии и уведомления об авторских правах открытого ПО, встроенного в ReadAloud."
        ),
        "ui_export" to ("Export" to "Экспорт"),
        "ui_close" to ("Close" to "Закрыть"),
        "uix_reset_blocked" to (
            "Reset blocked until safety copy succeeds" to
                "Сброс заблокирован до успешного создания резервной копии"
        ),
        "ux_not_enough_free_space_recovery_copy" to (
            "Not enough free space for a recovery copy" to
                "Недостаточно свободного места для резервной копии"
        ),
        "ux_sleep_end_chapter" to ("End of chapter" to "До конца главы"),
        "ux_min_short_fmt" to ("%1\$s min" to "%1\$s мин"),
        "ux_shake_extend_timer" to ("Shake to extend" to "Встряхнуть для продления таймера"),
        "ux_shake_add_short_fmt" to ("+%1\$s" to "+%1\$s"),
        "ux_shake_reset_opt" to ("Restart timer" to "Начать таймер заново"),
        "ux_shake_active_note" to (
            "Shake works only while playing with the timer running" to
                "Встряхивание работает только во время прослушивания с включённым таймером"
        ),
        "ui_off_btn" to ("Off" to "Выкл."),
    )

    @Test
    fun addedKeysHaveUniqueExactEnglishAndRussianValues() {
        mapOf("EN" to englishFile, "RU" to russianFile).forEach { (locale, file) ->
            val elements = stringElements(file)
            val names = elements.map { it.getAttribute("name") }
            assertEquals(
                "$locale has duplicate string names: ${names.groupBy { it }.filterValues { it.size > 1 }.keys}",
                names.distinct().size,
                names.size,
            )
            val actual = elements.associate { it.getAttribute("name") to it.textContent }
            expected.forEach { (key, values) ->
                assertEquals("$locale value for $key", if (locale == "EN") values.first else values.second, actual[key])
            }
        }
    }

    @Test
    fun xmlSourcedValuesRemainByteEquivalent() {
        assertEquals(
            "05c37345542b7e8c215e9d9a062c4222b6d21e6f474fccf8cfd4cfc24514ddef",
            existingValuesFingerprint(englishFile),
        )
        assertEquals(
            "84480720f7b688305af816349267d060f994165deee20005c2820c8f3918dd08",
            existingValuesFingerprint(russianFile),
        )
    }

    private fun stringElements(file: File): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(file).getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun existingValuesFingerprint(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        stringElements(file)
            .filter { it.getAttribute("name") !in expected }
            .sortedBy { it.getAttribute("name") }
            .forEach {
                digest.update(it.getAttribute("name").toByteArray(StandardCharsets.UTF_8))
                digest.update(0)
                digest.update(it.textContent.toByteArray(StandardCharsets.UTF_8))
                digest.update(0)
            }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
