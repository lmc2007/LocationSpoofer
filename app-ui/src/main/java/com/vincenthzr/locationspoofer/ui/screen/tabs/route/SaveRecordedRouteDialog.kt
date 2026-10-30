package com.vincenthzr.locationspoofer.ui.screen.tabs.route

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.AppColors
import com.vincenthzr.locationspoofer.ui.theme.noRippleClickable
import com.vincenthzr.locationspoofer.viewmodel.MainViewModel
import com.vincenthzr.locationspoofer.viewmodel.discardRecordedRoute
import com.vincenthzr.locationspoofer.viewmodel.recordedRouteDistanceM
import com.vincenthzr.locationspoofer.viewmodel.saveRecordedRoute
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import top.yukonga.miuix.kmp.basic.Card as MiuixCard

/**
 * 录制结束后的保存框：给出这条轨迹的实际统计（点数 / 长度 / 时长），确认后写进"收藏路线"。
 * 与 [SaveRouteDialog] 的区别是它保存的是**刚录到的真实轨迹**，所以额外展示统计信息，
 * 默认名也带时间戳，避免连着录几条后分不清。
 *
 * [environmentSamples] 是录制过程中顺手扫到的沿途环境处数：大于 0 时明确告诉用户
 * "这条路线的环境数据也会一起存"，因为它会额外出现在「本地采集数据源」里（环境指纹只能挂在采集路线下）。
 *
 * [onEditPoints] 用于清理 GPS 跳点：交给地图上的点位编辑模式，编辑完这个框会自动回来
 * （录制会话一直挂在 `pendingRecordedRoute` 上，不会因为去编辑而丢失）。
 */
@Composable
fun SaveRecordedRouteDialog(
    viewModel: MainViewModel,
    pointCount: Int,
    durationSec: Long,
    environmentSamples: Int = 0,
    onEditPoints: () -> Unit = {},
    /** 无 root 工作台没有地图，点位编辑不可用，隐藏该按钮 */
    showEditPoints: Boolean = true,
    isDark: Boolean = isSystemInDarkTheme(),
    onDismiss: () -> Unit
) {
    // 默认名带时间戳：连着录几条时不用手动区分
    val defaultName = stringResource(
        R.string.route_record_default_name,
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
    )
    var routeName by remember { mutableStateOf(defaultName) }
    val focusRequester = remember { FocusRequester() }
    val textSecondary = AppColors.textSecondary(isDark)
    val distanceM = remember(pointCount) { viewModel.recordedRouteDistanceM() }
    val stats = stringResource(
        R.string.route_record_stats,
        pointCount,
        formatDistance(distanceM),
        formatDuration(durationSec)
    )

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            // 录到的轨迹不能因为"点了屏幕外面"就悄悄丢掉：必须显式选保存或放弃
            dismissOnClickOutside = false,
            dismissOnBackPress = false
        )
    ) {
        MiuixCard(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .padding(vertical = 20.dp)
                .imePadding(),
            cornerRadius = 24.dp,
            insideMargin = PaddingValues(20.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(AccentBlue.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.FiberManualRecord,
                            contentDescription = null,
                            tint = AccentBlue,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.route_record_save_title),
                            fontSize = 17.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(stats, fontSize = 12.sp, color = textSecondary)
                        if (environmentSamples > 0) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                stringResource(R.string.route_record_env_will_save, environmentSamples),
                                fontSize = 12.sp,
                                color = AccentBlue
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.06f) else Color.Black.copy(alpha = 0.04f)
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = routeName,
                            onValueChange = { routeName = it },
                            textStyle = TextStyle(
                                fontSize = 15.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium
                            ),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    viewModel.saveRecordedRoute(routeName)
                                    onDismiss()
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(focusRequester),
                            decorationBox = { innerTextField ->
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (routeName.isEmpty()) {
                                        Text(
                                            text = stringResource(R.string.route_name),
                                            fontSize = 15.sp,
                                            color = textSecondary.copy(alpha = 0.6f)
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        if (routeName.isNotEmpty()) {
                            IconButton(onClick = { routeName = "" }, modifier = Modifier.size(24.dp)) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = textSecondary.copy(alpha = 0.6f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
                            )
                            .noRippleClickable {
                                viewModel.discardRecordedRoute()
                                onDismiss()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.route_record_discard),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }

                    // GPS 跳点在录制里很常见，所以把"先清理再保存"放在与保存同级的显眼位置，
                    // 而不是藏进设置。它不落库，只是去地图上删点，编辑完这个框会自己回来。
                    // 无 root 工作台没有地图，无法编辑点位 → 整个按钮隐藏（showEditPoints=false）。
                    if (showEditPoints) Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(AccentBlue.copy(alpha = 0.12f))
                            .noRippleClickable(onClick = onEditPoints),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.route_record_edit_points),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = AccentBlue
                        )
                    }

                    Button(
                        onClick = {
                            viewModel.saveRecordedRoute(routeName)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.save),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

internal fun formatDistance(meters: Double): String =
    if (meters >= 1000.0) String.format(Locale.US, "%.2f km", meters / 1000.0)
    else String.format(Locale.US, "%.0f m", meters)

internal fun formatDuration(seconds: Long): String =
    String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
