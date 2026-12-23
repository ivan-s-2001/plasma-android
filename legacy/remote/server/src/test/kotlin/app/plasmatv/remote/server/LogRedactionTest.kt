package app.plasmatv.remote.server

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import org.junit.Assert.*
import org.junit.Test
import org.slf4j.LoggerFactory

class LogRedactionTest {
    @Test fun `Ktor logging backend is silent even for sensitive messages`() {
        val secret = randomToken()
        val output = ByteArrayOutputStream()
        val previousOut = System.out; val previousErr = System.err
        try {
            System.setOut(PrintStream(output)); System.setErr(PrintStream(output))
            val logger = LoggerFactory.getLogger("io.ktor.server")
            assertFalse(logger.isErrorEnabled)
            logger.error(secret, IllegalStateException(secret))
            assertFalse(output.toString().contains(secret))
            assertFalse(Pairing(secret, "", 0).toString().contains(secret))
        } finally { System.setOut(previousOut); System.setErr(previousErr) }
    }
}
