package vade.ui.platform

import java.nio.file.Files
import java.nio.file.FileAlreadyExistsException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopSecretFileTest {
    @Test
    fun identityRoundTripIsScopedAndNeverOverwritesAnExistingFile() {
        val directory = Files.createTempDirectory("vade-desktop-test")
        val path = directory.resolve("test.sealed")
        try {
            val password = "for this test only".toCharArray()
            val secret = ByteArray(32) { it.toByte() }
            val file = DesktopSecretFile(path, "test-owner")
            assertFalse(file.exists)
            assertFails { file.create("too short".toCharArray(), secret) }
            file.create(password, secret)
            assertTrue(file.exists)
            val first = Files.readAllBytes(path)
            assertContentEquals(secret, file.read(password))
            assertFails { file.read("different password".toCharArray()) }
            assertFails { DesktopSecretFile(path, "other").read(password) }
            assertFailsWith<FileAlreadyExistsException> { file.create(password, ByteArray(32)) }
            assertContentEquals(first, Files.readAllBytes(path))
            val modified = first.copyOf().also { it[it.lastIndex]++ }
            Files.write(path, modified)
            assertFails { file.read(password) }
            assertContentEquals(modified, Files.readAllBytes(path))
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(directory)
        }
    }
}
