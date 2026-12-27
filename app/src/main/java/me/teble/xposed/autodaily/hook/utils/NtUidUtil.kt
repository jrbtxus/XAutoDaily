package me.teble.xposed.autodaily.hook.utils

import com.tencent.mobileqq.qroute.QRoute
import me.teble.xposed.autodaily.hook.base.loadAs
import me.teble.xposed.autodaily.utils.invokeAs

object NtUidUtil {
    private val relationNTUinAndUidApi by lazy {
        QRoute.api(loadAs("com.tencent.relation.common.api.IRelationNTUinAndUidApi"))
    }

    private fun callApi(name: String, value: String): String {
        val api = relationNTUinAndUidApi
        // QRoute 返回的是接口实现；hutool 的 invoke 封装不遍历接口，先走原生 Class.getMethods()
        val method = api.javaClass.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == 1
                    && it.parameterTypes[0] == String::class.java
        }
        if (method != null) return method.invoke(api, value) as String
        return api.invokeAs(name, value)!!
    }

    @JvmStatic
    fun getUidFromUin(uin: String): String {
        return callApi("getUidFromUin", uin)
    }

    @JvmStatic
    fun getUinFromUid(uid: String): String {
        return callApi("getUinFromUid", uid)
    }
}
