package me.teble.xposed.autodaily.utils

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** 仅处理配置目录中的平铺数据文件及配对的 .crc。备份和恢复在进程内串行。 */
internal object ConfigBackup {
    private val fileName = Regex("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*")

    private fun validatePairs(names: List<String>) {
        val all = names.toSet()
        if (all.isEmpty() || all.size != names.size) throw IOException("配置备份为空或包含重名项")
        for (name in all) {
            val base = name.removeSuffix(".crc")
            if (!fileName.matches(base) || base == "tmp.zip" || base.endsWith(".crc") ||
                base !in all || "$base.crc" !in all) {
                throw IOException("配置文件名无效或缺少配对文件：$name")
            }
        }
    }

    @Synchronized
    fun write(dir: File, output: OutputStream, comment: String) {
        ZipOutputStream(output).use { zip ->
            // 旧版恢复可能遗留 tmp.zip，不属于配置；不能只从现存 .crc 反查数据文件。
            val files = dir.listFiles()?.filter { !it.isDirectory && it.name != "tmp.zip" }
                ?: throw IOException("无法读取配置目录")
            validatePairs(files.map { it.name })
            zip.setComment(comment)
            zip.setLevel(Deflater.BEST_COMPRESSION)
            for (file in files) {
                val size = file.length()
                if (!file.isFile || size == 0L) throw IOException("配置文件不可用：${file.name}")
                zip.putNextEntry(ZipEntry(file.name))
                val count = file.inputStream().use { it.copyTo(zip) }
                if (count != size || file.length() != size) throw IOException("配置文件大小变化：${file.name}")
                zip.closeEntry()
            }
        }
    }

    private fun extract(archive: File, staged: File): List<String> = ZipFile(archive).use { zip ->
        val entries = zip.entries().asSequence().toList()
        val names = entries.map { it.name }
        validatePairs(names)
        for (entry in entries) {
            val crc = CRC32()
            val count = CheckedInputStream(zip.getInputStream(entry), crc).use { input ->
                File(staged, entry.name).outputStream().use { output -> input.copyTo(output) }
            }
            if (count == 0L || count != entry.size || crc.value != entry.crc) {
                throw IOException("配置备份内容不完整：${entry.name}")
            }
        }
        names
    }

    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("无法移动配置文件：${from.name}")
    }

    /** 暂存区和旧文件与目标同盘。只有整包验证通过才替换，未包含在备份中的账号保持不变。 */
    @Synchronized
    fun restore(archive: File, dir: File, install: (File, File) -> Unit = ::move) {
        val work = File(dir, ".restore-${UUID.randomUUID()}")
        val staged = File(work, "new")
        val saved = File(work, "old")
        if (!work.mkdirs()) throw IOException("无法创建配置暂存区")
        var retain = false
        try {
            if (!staged.mkdir() || !saved.mkdir()) throw IOException("无法创建配置回滚目录")
            val names = extract(archive, staged)
            val changed = mutableListOf<File>()
            try {
                for (name in names) {
                    val target = File(dir, name)
                    if (target.exists()) {
                        if (!target.isFile) throw IOException("配置文件名与目录冲突：$name")
                        move(target, File(saved, name))
                    }
                    changed.add(target)
                    install(File(staged, name), target)
                }
            } catch (failure: Throwable) {
                for (target in changed.asReversed()) {
                    try {
                        val old = File(saved, target.name)
                        if (old.exists()) {
                            move(old, target)
                        } else if (target.exists() && !target.delete()) {
                            throw IOException("无法撤回新增文件：${target.name}")
                        }
                    } catch (rollback: Exception) {
                        retain = true
                        failure.addSuppressed(rollback)
                    }
                }
                if (retain) throw IOException("配置回滚未完成，保留暂存区：$work", failure)
                throw failure
            }
        } finally {
            if (!retain) work.deleteRecursively()
        }
    }
}
