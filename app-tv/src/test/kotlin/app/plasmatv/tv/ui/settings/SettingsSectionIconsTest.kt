package app.plasmatv.tv.ui.settings

import app.plasmatv.design.PlasmaIcon
import org.junit.Assert.assertEquals
import org.junit.Test

/** A59-P2 1: the section list of Settings tells its rows apart by icon (`settings.html`: Профили — человек, Интерфейс — экран). */
class SettingsSectionIconsTest {
    @Test fun `no two sections share an icon`() {
        val shared = Section.entries.groupBy { it.icon }.filterValues { it.size > 1 }.mapValues { (_, list) -> list.map { it.name } }
        assertEquals("sections with one icon: $shared", emptyMap<PlasmaIcon, List<String>>(), shared)
    }

    @Test fun `profiles are a person and the interface is the display`() {
        assertEquals(PlasmaIcon.Person, Section.PROFILES.icon)
        assertEquals(PlasmaIcon.Display, Section.INTERFACE.icon)
    }
}
