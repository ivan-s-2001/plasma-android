package app.plasmatv.tv.ui.settings

import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.settingRowLabelMinHeight
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A59-P2 8: the label of a row that has no value is centred in the row, not pressed to its top: the text column is at least as
 * tall as the room inside the row's own padding (`Центр по вертикали`, audit A59 «Параметры», «Сбросить рекомендации»).
 */
class SettingRowCenteringTest {
    @Test fun `a page row of 52 dp leaves 44 dp inside its 4 dp padding`() {
        assertEquals(PlasmaSize.SettingsPageRow - PlasmaSpace.x2, settingRowLabelMinHeight(PlasmaSize.SettingsPageRow))
    }

    @Test fun `a row of 56 dp leaves 40 dp`() {
        assertEquals(PlasmaSize.SettingRow - PlasmaSpace.x4, settingRowLabelMinHeight(PlasmaSize.SettingRow))
    }

    @Test fun `a panel row of 40 dp keeps its 4 dp padding`() {
        assertEquals(PlasmaSize.PanelRow - PlasmaSpace.x2, settingRowLabelMinHeight(PlasmaSize.PanelRow))
    }
}
