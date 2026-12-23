package app.plasmatv.tv.ui.settings

import app.plasmatv.design.StatusLevel
import app.plasmatv.tv.R
import app.plasmatv.tv.data.update.UpdateStatus
import app.plasmatv.tv.data.update.Version
import org.junit.Assert.assertEquals
import org.junit.Test

class AboutUpdateLineTest {
    @Test fun `every status has a dot and a text`() {
        assertEquals(UpdateLine(StatusLevel.Ok, R.string.about_update_current), updateLine(UpdateStatus.UpToDate))
        assertEquals(UpdateLine(StatusLevel.Neutral, R.string.about_update_unknown), updateLine(UpdateStatus.Unknown))
        assertEquals(UpdateLine(StatusLevel.Busy, R.string.about_update_checking), updateLine(UpdateStatus.Checking))
        assertEquals(UpdateLine(StatusLevel.Error, R.string.about_update_failed), updateLine(UpdateStatus.Failed))
    }

    @Test fun `a newer version names itself`() {
        assertEquals(UpdateLine(StatusLevel.Warning, R.string.about_update_available, "0.2.0"),
            updateLine(UpdateStatus.Available(Version(0, 2, 0))))
    }

    @Test fun `the version line carries the build number`() {
        assertEquals("0.1.0 (142)", versionWithBuild("0.1.0", 142))
    }
}
