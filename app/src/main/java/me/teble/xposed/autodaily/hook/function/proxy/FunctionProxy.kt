package me.teble.xposed.autodaily.hook.function.proxy

import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import net.bytebuddy.implementation.bind.annotation.*
import java.lang.reflect.Method
import java.util.concurrent.Callable

class FunctionProxy {

    @RuntimeType
    fun intercept(@This mFunction: BaseFunction,
                  @Origin method: Method,
                  @AllArguments args: Array<out Any>?,
                  @SuperCall zuper: Callable<*>
    ): Any? {
        if (!mFunction.isInit) {
            // 基本类型返回 null 会在代理拆箱时抛出空指针，掩盖真正的初始化故障。
            throw FunctionUnavailableException("功能 ${mFunction.TAG} 初始化失败")
        }
        return zuper.call()
    }
}
