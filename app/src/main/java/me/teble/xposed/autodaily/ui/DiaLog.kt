package me.teble.xposed.autodaily.ui

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.teble.xposed.autodaily.task.model.Friend
import me.teble.xposed.autodaily.task.model.TaskEnv

@Composable
internal fun TargetCheckDialog(
    title: String,
    env: TaskEnv,
    targets: List<SelectionTarget>,
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var keyword by remember { mutableStateOf("") }
    var selected by remember(initial) {
        mutableStateOf(initial.split(',').filter { it.isNotEmpty() }.toSet())
    }
    val visible = remember(targets, keyword) { targets.filter { it.matches(keyword) } }
    val result = selected.joinToString(",")
    val valid = env.withinLimit(result)
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colors.surface) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "${title}列表(${targets.size})",
                    color = Color.Black,
                    fontSize = 23.sp,
                    modifier = Modifier.padding(8.dp)
                )
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = { Text(text = "关键词") }
                )
                Text(
                    text = buildString {
                        append("已选 ${selected.size} 项")
                        if (env.limit > 0) append("，最多 ${env.limit} 项")
                        if (keyword.isNotEmpty()) append("，全选和反选仅作用于搜索结果")
                    },
                    color = if (valid) MaterialTheme.colors.onSurface else MaterialTheme.colors.error,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                LineSpacer()
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(weight = 1f, fill = false)
                        .padding(vertical = 16.dp)
                ) {
                    visible.forEach { target ->
                        item {
                            val checked = target.uin in selected
                            LineCheckBox(
                                title = target.remark?.takeIf { it.isNotBlank() } ?: target.name,
                                desc = target.uin,
                                checked = remember(target.uin, checked) { mutableStateOf(checked) },
                                onChange = {
                                    selected = if (it) selected + target.uin else selected - target.uin
                                }
                            )
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { selected = selectVisible(selected, visible, invert = false) }) {
                        Text(text = "全选")
                    }
                    TextButton(onClick = { selected = selectVisible(selected, visible, invert = true) }) {
                        Text(text = "反选")
                    }
                    TextButton(onClick = onDismiss) { Text(text = "取消") }
                    TextButton(enabled = valid, onClick = { onConfirm(result) }) { Text(text = "确定") }
                }
            }
        }
    }
}

@Composable
fun UpdateDialog(
    title: String,
    text: String,
    onGithub: () -> Unit,
    onLanzou: () -> Unit,
    onDismiss: () -> Unit
) {

    Dialog(
        onDismissRequest = onDismiss,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colors.surface,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {

                // TITLE
                Text(
                    text = title,
                    fontSize = 23.sp,
                    modifier = Modifier.padding(8.dp)
                )
                LineSpacer()
                Text(
                    text = text,
                    fontSize = 18.sp,
                    modifier = Modifier.padding(8.dp)
                )
                LineSpacer()
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) {
                        Text(text = "返回")
                    }
                    TextButton(onClick = onLanzou) {
                        Text(text = "123盘")
                    }
                    TextButton(onClick = onGithub) {
                        Text(text = "Github")
                    }
                }
            }
        }
    }
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    onConfirmText: String,
    onConfirm: () -> Unit,
    onDismissText: String? = null,
    onDismiss: (() -> Unit)? = null,
    cancelable: Boolean = true
) {
    Dialog(
        onDismissRequest = { onDismiss?.invoke() },
        properties = DialogProperties(
            dismissOnBackPress = cancelable,
            dismissOnClickOutside = cancelable
        )
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colors.surface,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {

                // TITLE
                Text(
                    text = title,
                    fontSize = 23.sp,
                    modifier = Modifier.padding(8.dp)
                )
                LineSpacer()
                Text(
                    text = text,
                    fontSize = 18.sp,
                    modifier = Modifier.padding(8.dp)
                )
                LineSpacer()
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    if (onDismissText != null && onDismiss != null) {
                        TextButton(onClick = onDismiss) {
                            Text(text = onDismissText)
                        }
                    }
                    TextButton(onClick = onConfirm) {
                        Text(text = onConfirmText)
                    }
                }
            }
        }
    }
}

@SuppressLint("UnrememberedMutableState")
@Preview
@Composable
fun PreviewFriendsCheckDialog() {
    val showDialog = mutableStateOf(false)
    val friends = mutableListOf<Friend>().apply {
        for (i in 1..20) {
            add(
                Friend(
                    "$i",
                    "nick$i",
                    if (i % 2 == 0) "remarkremarkremarkremarkremarkremarkremark$i" else null
                )
            )
        }
    }
    val uinSelectSet = mutableStateOf(mutableSetOf("1", "3"))
    LazyColumn(
        modifier = Modifier
//                    .padding(13.dp)
            .height(600.dp)
    ) {
        friends.forEach { friend ->
            item {
                LineCheckBox(
                    title = friend.remark ?: friend.nike,
                    desc = friend.uin,
                    checked = mutableStateOf(uinSelectSet.value.contains(friend.uin)),
                    onChange = {
                        if (it) {
                            uinSelectSet.value.add(friend.uin)
                        } else {
                            uinSelectSet.value.remove(friend.uin)
                        }
                    }
                )
            }
        }
    }
}
