package me.teble.xposed.autodaily.task.request.impl

import me.teble.xposed.autodaily.hook.function.base.BaseFunction
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.favoriteManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.groupSignInManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.publicAccountManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.qzIntimateSpaceManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.sendMessageManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool.yunDongStepsManager
import me.teble.xposed.autodaily.hook.function.proxy.FunctionUnavailableException
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.request.ITaskReqUtil
import me.teble.xposed.autodaily.task.request.model.TaskRequest
import me.teble.xposed.autodaily.task.request.model.TaskResponse
import me.teble.xposed.autodaily.task.util.EnvFormatUtil
import me.teble.xposed.autodaily.utils.LogUtil
import me.teble.xposed.autodaily.utils.TaskGroupRunner
import me.teble.xposed.autodaily.utils.toJsonString
import java.lang.Integer.min

object FuncTaskReqUtil : ITaskReqUtil {

    override fun create(task: Task, env: MutableMap<String, Any>): List<TaskRequest> {
        return mutableListOf<TaskRequest>().apply {
            val evalUrls = EnvFormatUtil.formatList(task.reqUrl, task.domain, env)
            LogUtil.d("urls -> ${evalUrls.toJsonString()}")
            evalUrls.forEach {
                add(TaskRequest(it, null, null, null, null))
            }
        }
    }

    override fun executor(taskRequest: TaskRequest): TaskResponse = try {
        executeFunction(taskRequest.url)
    } catch (e: FunctionUnavailableException) {
        LogUtil.e(e)
        functionResult(201, "功能暂不可用，详情请看日志")
    }

    private fun <T : BaseFunction> T.ready(): T {
        if (!isInit) throw FunctionUnavailableException("功能 $TAG 初始化失败")
        TaskGroupRunner.checkCancelled()
        return this
    }

    private fun executeFunction(url: String): TaskResponse {
        val paramMap = splitParam(url)
        LogUtil.d("paramMap -> $paramMap")
        LogUtil.d("--------$url-------")
        var message = ""
        when {
            url.startsWith("xa://FavoriteManager/favoriteAllVoter") -> {
                LogUtil.d("--------favoriteAllVoter-------")
                val maxPage = paramMap["maxPage"]!!.toInt()
                val maxDays = paramMap["maxDays"]!!.toInt()
                LogUtil.d("maxPage: $maxPage, maxDays: $maxDays")
                val manager = favoriteManager.ready()
                val res = manager.getAllVoter(maxPage, maxDays)
                LogUtil.d("满足要求点赞列表人数: ${res.size}")
                var favoriteCnt = 0
                res.forEach {
                    LogUtil.d(it.toString())
                    val cnt = it.availableCnt
                    val uin = it.uin
                    if (it.availableCnt > 0) {
                        TaskGroupRunner.checkCancelled()
                        Thread.sleep(1000)
                        if (manager.syncFavorite(uin, min(cnt.toInt(), 20))) {
                            favoriteCnt++
                        }
                    }
                }
                message = "点赞成功: ${favoriteCnt}个, 失败: ${res.size - favoriteCnt}个"
            }
            url.startsWith("xa://FavoriteManager/favorite") -> {
                val uin = paramMap["uin"]!!.toLong()
                return actionResult { favoriteManager.ready().syncFavorite(uin, 20) }
            }
            url.startsWith("xa://SendMessageManager/sendMessage/friend") -> {
                val uin = paramMap["uin"]!!
                val data = paramMap["msg"]!!
                return actionResult { sendMessageManager.ready().sendTextMessage(uin, data, false) }
            }
            url.startsWith("xa://SendMessageManager/sendMessage/group") -> {
                val uin = paramMap["uin"]!!
                val data = paramMap["msg"]!!
                return actionResult { sendMessageManager.ready().sendTextMessage(uin, data, true) }
            }
            url.startsWith("xa://GroupSignInManager/signIn") -> {
                val groupUin = paramMap["uin"]!!
                return actionResult { groupSignInManager.ready().syncSignIn(groupUin) }
            }
            url.startsWith("xa://PublicAccountManager/vipPublicAccountSignIn") -> {
                publicAccountManager.ready().vipPublicAccountSignIn()
            }
            url.startsWith("xa://YunDongStepsManager/reportSteps") -> {
                val steps = paramMap["steps"]!!.toInt()
                yunDongStepsManager.ready().reportSteps(steps)
            }
            url.startsWith("xa://QZIntimateSpaceManager/doCheckInRequest") -> {
                val spaceId = paramMap["spaceId"]!!
                qzIntimateSpaceManager.ready().doCheckInRequest(spaceId)
            }
            else -> return TaskResponse(null, "不支持的功能", 500)
        }
        return functionResult(200, message)
    }

    private fun splitParam(url: String): Map<String, String> {
        return mutableMapOf<String, String>().apply {
            if (url.indexOf('?') == -1) {
                return@apply
            }
            val query = url.split("?").last()
            query.split("&").forEach {
                val arr = it.split("=")
                put(arr[0], arr[1])
            }
        }
    }
}
