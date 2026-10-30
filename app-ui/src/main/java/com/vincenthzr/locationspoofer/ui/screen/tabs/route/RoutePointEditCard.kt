package com.vincenthzr.locationspoofer.ui.screen.tabs.route

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vincenthzr.locationspoofer.ui.R
import com.vincenthzr.locationspoofer.ui.theme.AccentBlue
import com.vincenthzr.locationspoofer.ui.theme.ErrorRed
import com.vincenthzr.locationspoofer.ui.theme.noRippleClickable

/**
 * 点位编辑模式的顶部提示卡。
 *
 * 编辑模式改变了两件事的语义，所以必须有显眼的状态条：
 * - 点地图标记 = **删除**那个点（正常状态下点标记没有这个行为）；
 * - "添加点位"按**地图中心**取坐标（与选点/采集是同一套交互），默认追加到末尾。
 *
 * [insertPos] 是 1 起的插入位置：`pointCount + 1` 表示末尾（默认），
 * 更小的值表示新点会排到原第 `insertPos` 个点之前（原点位整体顺延）。
 * 地图上的标记本身就是编号的，所以"第 X 位"落在哪里一眼能对上。
 */
@Composable
fun RoutePointEditCard(
    modifier: Modifier = Modifier,
    pointCount: Int,
    canRemove: Boolean,
    insertPos: Int,
    onInsertPosChange: (Int) -> Unit,
    onAddPoint: () -> Unit,
    onDone: () -> Unit
) {
    val insertAtEnd = insertPos >= pointCount + 1
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shadowElevation = 8.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Rounded.EditLocationAlt,
                    contentDescription = null,
                    tint = ErrorRed,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.route_point_edit_title),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        stringResource(R.string.route_point_edit_count, pointCount),
                        fontSize = 12.sp,
                        color = ErrorRed
                    )
                    Text(
                        // 已经删到不能再删时把提示换成"至少保留两个点"，否则用户会以为点击失效了
                        text = stringResource(
                            if (canRemove) R.string.route_point_edit_hint else R.string.route_point_edit_min_hint
                        ),
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(AccentBlue.copy(alpha = 0.14f))
                        .noRippleClickable(onClick = onDone)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Rounded.Check,
                        contentDescription = null,
                        tint = AccentBlue,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        stringResource(R.string.route_point_edit_done),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AccentBlue
                    )
                }
            }

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    stringResource(R.string.route_point_edit_insert_label),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
                Spacer(Modifier.width(8.dp))
                StepperButton(
                    icon = Icons.Rounded.Remove,
                    enabled = insertPos > 1,
                    onClick = { onInsertPosChange((insertPos - 1).coerceAtLeast(1)) }
                )
                Text(
                    text = if (insertAtEnd) {
                        stringResource(R.string.route_point_edit_insert_end)
                    } else {
                        stringResource(R.string.route_point_edit_insert_at, insertPos)
                    },
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AccentBlue,
                    modifier = Modifier.padding(horizontal = 10.dp)
                )
                StepperButton(
                    icon = Icons.Rounded.Add,
                    enabled = insertPos < pointCount + 1,
                    onClick = { onInsertPosChange((insertPos + 1).coerceAtMost(pointCount + 1)) }
                )
                Spacer(Modifier.weight(1f))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(AccentBlue)
                        .noRippleClickable(onClick = onAddPoint)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        Icons.Rounded.AddLocationAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        stringResource(R.string.route_point_edit_add),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun StepperButton(icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val tint = if (enabled) AccentBlue else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    Icon(
        icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier
            .size(26.dp)
            .clip(RoundedCornerShape(8.dp))
            // noRippleClickable 没有 enabled 参数（共享 helper，不能为这里单独改签名），
            // 禁用态在这里自己拦：点击什么都不做，视觉上用淡色表达
            .noRippleClickable { if (enabled) onClick() }
            .padding(3.dp)
    )
}
