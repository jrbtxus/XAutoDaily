package me.teble.xposed.autodaily.hook.function.proxy

import android.content.Context
import me.teble.xposed.autodaily.hook.base.hostContext
import me.teble.xposed.autodaily.hook.function.BaseSendMessage
import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.function.impl.FavoriteManager
import me.teble.xposed.autodaily.hook.function.impl.FriendsManager
import me.teble.xposed.autodaily.hook.function.impl.GroupSignInManager
import me.teble.xposed.autodaily.hook.function.impl.GuildManager
import me.teble.xposed.autodaily.hook.function.impl.MiniLoginManager
import me.teble.xposed.autodaily.hook.function.impl.MiniProfileManager
import me.teble.xposed.autodaily.hook.function.impl.NtSendMessageManager
import me.teble.xposed.autodaily.hook.function.impl.PublicAccountManager
import me.teble.xposed.autodaily.hook.function.impl.QZIntimateSpaceManager
import me.teble.xposed.autodaily.hook.function.impl.SendMessageManager
import me.teble.xposed.autodaily.hook.function.impl.TicketManager
import me.teble.xposed.autodaily.hook.function.impl.TroopManager
import me.teble.xposed.autodaily.hook.function.impl.YunDongStepsManager
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.utils.LogUtil
import net.bytebuddy.ByteBuddy
import net.bytebuddy.android.AndroidClassLoadingStrategy
import net.bytebuddy.implementation.MethodDelegation
import net.bytebuddy.matcher.ElementMatchers
import java.lang.reflect.Modifier


object FunctionPool {

    private val functionArray: Array<Class<out BaseFunction>> = arrayOf(
        FavoriteManager::class.java,
        TicketManager::class.java,
        FriendsManager::class.java,
        TroopManager::class.java,
        GuildManager::class.java,
        MiniLoginManager::class.java,
        NtSendMessageManager::class.java,
        SendMessageManager::class.java,
        GroupSignInManager::class.java,
        MiniProfileManager::class.java,
        PublicAccountManager::class.java,
        YunDongStepsManager::class.java,
        QZIntimateSpaceManager::class.java,
    )

    private val functionMap by lazy {
        val map = HashMap<Class<out BaseFunction>, BaseFunction>()
        val strategy = AndroidClassLoadingStrategy.Wrapping(
            hostContext.getDir(
                "generated",
                Context.MODE_PRIVATE
            )
        )
        for (cls in functionArray) {
            try {
                if (Modifier.toString(cls.modifiers).contains("final")) {
                    throw RuntimeException("修饰符错误")
                }
                map[cls] = ByteBuddy()
                    .subclass(cls)
                    .method(
                        ElementMatchers.not(ElementMatchers.isDeclaredBy(Any::class.java))
                            .and(ElementMatchers.not(ElementMatchers.isOverriddenFrom(BaseFunction::class.java)))
                    )
                    .intercept(MethodDelegation.to(FunctionProxy()))
                    .make()
                    .load(cls.classLoader, strategy)
                    .loaded.newInstance()
            } catch (e: Throwable) {
                LogUtil.e(e, "FunctionPool 创建 ${cls.name} 代理失败")
            }
        }
        map
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : BaseFunction> getFunction(functionClass: Class<T>) = functionMap[functionClass] as T

    /**
     * 预热功能管理器：触发 ByteBuddy 子类化 + 各管理器 init() 反射初始化。
     * 否则首次在定时任务里用到时才懒初始化，会拖慢首包 1~2 秒。
     *
     * 注意：发送消息管理器分 NT/非NT 两个版本（NtSendMessageManager / SendMessageManager），
     * 不能无脑全 init（会误初始化不匹配版本导致弹「初始化失败」），
     * 循环里跳过，改为只预热当前 QQ 版本对应的那个。
     */
    fun preWarm() {
        functionMap.values.forEach { function ->
            if (function is NtSendMessageManager || function is SendMessageManager) {
                return@forEach
            }
            try {
                function.isInit
            } catch (e: Throwable) {
                LogUtil.e(e, "preWarm ${function.TAG} 异常")
            }
        }
        // 只预热当前 QQ 版本对应的发送消息管理器（不影响其它版本的功能）
        try {
            sendMessageManager.isInit
        } catch (e: Throwable) {
            LogUtil.e(e, "preWarm sendMessageManager 异常")
        }
    }

    val favoriteManager by lazy { getFunction(FavoriteManager::class.java) }

    val ticketManager by lazy { getFunction(TicketManager::class.java) }

    val friendsManager by lazy { getFunction(FriendsManager::class.java) }

    val troopManager by lazy { getFunction(TroopManager::class.java) }

    val guildManager by lazy { getFunction(GuildManager::class.java) }

    val miniLoginManager by lazy { getFunction(MiniLoginManager::class.java) }

    val sendMessageManager: BaseSendMessage by lazy {
        if (QApplicationUtil.isNtQQ()) {
            getFunction(NtSendMessageManager::class.java)
        } else {
            getFunction(SendMessageManager::class.java)
        }
    }

    val groupSignInManager by lazy { getFunction(GroupSignInManager::class.java) }

    val miniProfileManager by lazy { getFunction(MiniProfileManager::class.java) }

    val publicAccountManager by lazy { getFunction(PublicAccountManager::class.java) }

    val yunDongStepsManager by lazy { getFunction(YunDongStepsManager::class.java) }

    val qzIntimateSpaceManager by lazy { getFunction(QZIntimateSpaceManager::class.java) }
}
