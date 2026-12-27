package me.teble.xposed.autodaily.hook.base

import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.field
import me.teble.xposed.autodaily.utils.fieldValue
import java.net.URL

class XAClassLoader(
    @Volatile private var qClassLoader: ClassLoader,
    private val mParentClassLoader: ClassLoader
) : ClassLoader() {

    fun updateHostClassLoader(hostClassLoader: ClassLoader) {
        qClassLoader = hostClassLoader
    }

    @Throws(ClassNotFoundException::class)
    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        return if (switchHostClass(name)) {
            qClassLoader.loadClass(name)
        } else {
            mParentClassLoader.loadClass(name)
        }
    }

    override fun getResource(name: String): URL? {
        return mParentClassLoader.getResource(name) ?: qClassLoader.getResource(name)
    }

    companion object {
        val qClassCache: MutableMap<String, Boolean> = HashMap()

        // 代码中使用的qq类包名前缀写进此处
        private val hostPackages = listOf(
            "com.qq.",
            "com.tencent.common.app.",
            "com.tencent.mobileqq.",
            "com.tencent.qphone.base.",
            "com.tencent.widget.",
            "com.tencent.qqnt.",
            "mqq.",
            "oicq.",
            "tencent.im",
        )

        fun switchHostClass(name: String): Boolean {
            // TODO 缓存实现，策略还没想好
            // TODO 使用前缀树进行加速匹配
            for (pack in hostPackages) {
                if (name.startsWith(pack)) {
                    return true
                }
            }
            return false
        }
    }
}

fun injectClassLoader(hostClassLoader: ClassLoader) {
    val mClassloader = moduleClassLoader
    val parentClassloader = mClassloader.fieldValue("parent", true) as ClassLoader
    // 已经注入过：只更新宿主 classloader，不要重复包裹（Tinker/onCreate 会多次更新 hostClassLoader）
    if (parentClassloader is XAClassLoader) {
        parentClassloader.updateHostClassLoader(hostClassLoader)
        isInjectClassLoader = true
        return
    }
    runCatching {
        val fParent = ClassLoader::class.java.field("parent")!!
        // 先替换 parent 再打日志：LogUtil 的 <clinit> 可能触发 R8 合并 lambda 类校验，
        // 间接解析 ServletPool -> mqq.app.MSFServlet，此时 parent 必须已经能加载宿主类。
        fParent.set(mClassloader, XAClassLoader(hostClassLoader, parentClassloader))
        isInjectClassLoader = true
        LogUtil.d("replace parent classloader")
    }.onFailure { LogUtil.e(it) }
}

var isInjectClassLoader = false
