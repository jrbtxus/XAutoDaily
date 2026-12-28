package me.teble.xposed.autodaily.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ConfigBackupTest {
    private fun sample(block: (File, File, File) -> Unit) {
        val root = Files.createTempDirectory("xa-config-").toFile()
        try {
            val source = File(root, "source").apply { mkdir() }
            val target = File(root, "target").apply { mkdir() }
            for (name in listOf("XAConfig", "XAConfig.crc")) {
                File(source, name).writeText("新$name")
                File(target, name).writeText("旧$name")
            }
            File(target, "XAHooks").writeText("保留")
            File(target, "XAHooks.crc").writeText("保留校验")
            block(source, File(root, "config.zip"), target)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun files(dir: File) = dir.listFiles()!!.associate { it.name to it.readText() }

    private fun expectIoFailure(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("预期读写异常，实际为 $error", error is IOException)
    }

    @Test
    fun restoreOnlyReplacesBackedUpPairs() = sample { source, archive, target ->
        val expected = files(target) + files(source)
        File(source, "tmp.zip").writeText("旧版恢复遗留")
        ConfigBackup.write(source, archive.outputStream(), "测试")
        ConfigBackup.restore(archive, target)
        assertEquals(expected, files(target))
    }

    @Test
    fun backupRejectsMissingHalfAndWriteFailure() = sample { source, _, _ ->
        val broken = object : OutputStream() {
            override fun write(value: Int) { throw IOException("模拟写入失败") }
        }
        expectIoFailure { ConfigBackup.write(source, broken, "测试") }
        for (missing in source.listFiles()!!) {
            missing.delete()
            expectIoFailure { ConfigBackup.write(source, ByteArrayOutputStream(), "测试") }
            missing.writeText("恢复样本")
        }
    }

    @Test
    fun incompleteOrInvalidArchiveDoesNotInstallAnyFile() = sample { _, archive, target ->
        val original = files(target)
        for (names in listOf(listOf("XAConfig"), listOf("XAConfig", "XAConfig.crc", "dir/x", "dir/x.crc"))) {
            ZipOutputStream(archive.outputStream()).use { zip ->
                names.forEach { name ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(1)
                    zip.closeEntry()
                }
            }
            expectIoFailure { ConfigBackup.restore(archive, target) }
            assertEquals(original, files(target))
        }
    }

    @Test
    fun emptySecondEntryNeverReachesInstall() = sample { _, archive, target ->
        val original = files(target)
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("XAConfig"))
            zip.write(1)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("XAConfig.crc"))
            zip.closeEntry()
        }
        expectIoFailure {
            ConfigBackup.restore(archive, target) { _, _ -> error("暂存校验未完成，禁止替换") }
        }
        assertEquals(original, files(target))
    }

    @Test
    fun secondInstallFailureRestoresReplacedFilesAndRemovesNewFiles() = sample { source, archive, target ->
        ConfigBackup.write(source, archive.outputStream(), "测试")
        for (replacing in listOf(true, false)) {
            if (!replacing) source.listFiles()!!.forEach { File(target, it.name).delete() }
            val original = files(target)
            var installs = 0
            expectIoFailure {
                ConfigBackup.restore(archive, target) { staged, destination ->
                    if (++installs == 2) throw IOException("模拟第二个文件替换失败")
                    check(staged.renameTo(destination))
                }
            }
            assertEquals(2, installs)
            assertEquals(original, files(target))
        }
    }
}
