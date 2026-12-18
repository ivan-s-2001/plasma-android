package app.plasmatv.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** A59-P2 4: Right from the section list goes to the first control of the page (ДС 8.5), in every section, not to the nearest row. */
class SettingsEntryFocusTest {
    @Test fun `every section sends Right to the first control of its page`() {
        for (section in Section.entries) {
            assertNotEquals("${section.name} leaves Right to geometry", EntryTarget.NEAREST,
                entryTarget(section, enginePage = false, serverParams = false))
        }
    }

    @Test fun `the engine parameters page takes the entry itself`() {
        assertEquals(EntryTarget.ENGINE_PARAMS, entryTarget(Section.TORRSERVER, enginePage = true, serverParams = false))
        assertEquals(EntryTarget.DETAILS, entryTarget(Section.TORRSERVER, enginePage = false, serverParams = false))
    }

    @Test fun `the TorrServer parameters page keeps its own first row`() {
        assertEquals(EntryTarget.NEAREST, entryTarget(Section.TORRSERVER, enginePage = false, serverParams = true))
    }

    // ---- «Синхронизация»: the first control depends on what the page shows

    @Test fun `sync starts with the button of the card when it works`() {
        assertEquals(SyncFirst.SYNC_NOW, syncFirstControl(syncShown = true, syncEnabled = true, cloudRows = true, plasmaRow = true))
    }

    @Test fun `a button that is busy or absent hands the entry to the first provider`() {
        assertEquals(SyncFirst.CLOUD, syncFirstControl(syncShown = true, syncEnabled = false, cloudRows = true, plasmaRow = true))
        assertEquals(SyncFirst.PLASMA, syncFirstControl(syncShown = false, syncEnabled = false, cloudRows = false, plasmaRow = true))
    }

    @Test fun `with nothing linked the entry is the add button`() {
        assertEquals(SyncFirst.ADD, syncFirstControl(syncShown = false, syncEnabled = false, cloudRows = false, plasmaRow = false))
    }
}
