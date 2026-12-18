package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ONB-ENGINE-3 (п. 2). ENGINE_MODE локален для ТВ, TORRSERVER_URL общий, поэтому сочетание
 * «встроенный + непустой адрес» обычное. На восстановленном шаге при встроенном движке показывается
 * встроенный движок как рабочий вариант (без адреса и без «Адрес не задан»); при внешнем — строка сервера
 * и статус как прежде.
 */
class RestoredServerRowTest {

    @Test fun `встроенный движок показывается рабочим вариантом даже с непустым адресом`() {
        assertEquals(RestoredServer.Builtin, restoredServer(external = false, url = "http://host:8090", state = ServerState.Missing))
    }

    @Test fun `внешний движок с адресом показывает строку сервера и статус`() {
        assertEquals(
            RestoredServer.External(showAddress = true, statusRes = R.string.profile_onb_server_ok, ok = true, pending = false),
            restoredServer(external = true, url = "http://host:8090", state = ServerState.Connected),
        )
    }

    @Test fun `внешний движок без адреса не показывает адрес`() {
        assertEquals(
            RestoredServer.External(showAddress = false, statusRes = R.string.profile_onb_server_missing, ok = false, pending = false),
            restoredServer(external = true, url = "", state = ServerState.Missing),
        )
    }

    @Test fun `внешний движок во время проверки находится в ожидании`() {
        assertEquals(
            RestoredServer.External(showAddress = true, statusRes = R.string.profile_onb_connecting, ok = false, pending = true),
            restoredServer(external = true, url = "http://host:8090", state = ServerState.Checking),
        )
    }
}
