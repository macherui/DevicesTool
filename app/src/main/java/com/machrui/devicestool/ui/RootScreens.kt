package com.machrui.devicestool.ui

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.machrui.devicestool.R
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 启动时 root 权限检测中的加载界面。
 *
 * 自己铺一层主题底色：整页除了转圈没有别的东西，不铺底就会露出窗口底色
 * （浅色主题下是一片纯白，看起来像「白屏」）。
 */
@Composable
fun RootCheckingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.root_checking),
                color = MiuixTheme.colorScheme.onBackground,
            )
        }
    }
}

/**
 * 未获取 root 权限时的引导界面：说明为什么进不去，并给出唯一的出口（退出应用）。
 *
 * 注意（白屏事故）：这里原来只有一只 Miuix `OverlayDialog`。MIUIX 0.9.5 起，`OverlayDialog`
 * 只是往 CompositionLocal 里「登记」一个对话框状态，真正把它画出来的是界面根部的
 * `MiuixPopupHost()`；宿主没被组合时弹窗一个都不显示，整页就只剩窗口底色 —— 正是用户
 * 反馈的「未授权时白屏」。现在这一页改成**自绘整页内容**，不再依赖任何弹窗宿主：
 * 即使宿主缺失 / 弹窗管线异常，用户也一定看得到这段引导。
 *
 * 根部的 `MiuixPopupHost()` 仍然补上了（见 [DevicesToolApp]），其他页面的 OverlayDialog 才能显示。
 */
@Composable
fun RootExitScreen() {
    RootExitContent(
        onExit = {
            kotlin.system.exitProcess(0)
        },
    )
}

/**
 * 未获取 root 提示内容。
 *
 * 保留这个名字是因为它曾经是「弹窗版」的入口；现在它和 [RootExitScreen] 画同一份内容，
 * 不经过 Miuix 弹窗，因此不会因为弹窗宿主缺失而什么都看不到。
 */
@Composable
fun RootExitDialog(onExit: () -> Unit) {
    RootExitContent(onExit = onExit)
}

/** 「需要 root」整页内容：锁图标 + 标题 + 说明 + 退出按钮，居中在主题底色上。 */
@Composable
private fun RootExitContent(onExit: () -> Unit) {
    val activity = LocalContext.current as? Activity
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Lock),
                contentDescription = null,
                tint = MiuixTheme.colorScheme.primary,
                modifier = Modifier.size(52.dp),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.root_required_title),
                fontSize = 21.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.root_not_detected),
                fontSize = 14.sp,
                lineHeight = 21.sp,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(30.dp))
            Button(
                onClick = {
                    activity?.finishAffinity()
                    onExit()
                },
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.root_exit_confirm),
                    color = MiuixTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}
