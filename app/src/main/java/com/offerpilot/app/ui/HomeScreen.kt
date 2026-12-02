package com.offerpilot.app.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offerpilot.app.accessibility.MonitorState
import com.offerpilot.app.settings.AppSettings
import com.offerpilot.app.settings.OverlayPosition
import com.offerpilot.app.settings.SettingsRepository
import com.offerpilot.app.settings.ThemeMode
import com.offerpilot.core.i18n.Lang
import com.offerpilot.core.rules.ColorWheelStops
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun HomeScreen(s: AppSettings, repo: SettingsRepository, modifier: Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by MonitorState.status.collectAsStateWithLifecycle()
    val enabledInSystem = isServiceEnabled(ctx)
    fun upd(f: (AppSettings) -> AppSettings) = scope.launch { repo.update(f) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("FKUB", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Lang.entries.forEach { l ->
                val selected = s.language == l
                if (selected) {
                    Button(onClick = {}, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(l.nativeName) }
                } else {
                    TextButton(onClick = { upd { it.copy(language = l) } }) { Text(l.nativeName) }
                }
            }
            listOf(
                ThemeMode.SYSTEM to "⚙",
                ThemeMode.LIGHT  to "☀",
                ThemeMode.DARK   to "🌙",
            ).forEach { (mode, glyph) ->
                if (s.themeMode == mode) {
                    Button(onClick = {}, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(glyph) }
                } else {
                    TextButton(onClick = { upd { it.copy(themeMode = mode) } }) { Text(glyph) }
                }
            }
        }
        Text(tr("Filter & Kill Underpaid Bids · you decide what an offer is worth", "Filter & Kill Underpaid Bids · 筛掉低价单，报价好坏司机说了算"), style = MaterialTheme.typography.bodySmall)
        Text(tr("Recognition and advice only. It never accepts or rejects offers for you.", "只做识别与建议，不会替你接单或拒单。"), style = MaterialTheme.typography.bodySmall)

        TargetAppSection(s, repo)
        if (!s.rulesConfirmed) {
            Section(tr("Set your own numbers", "设置你自己的标准")) {
                Text(
                    tr("FKUB starts with example car costs and the Ontario minimum wage ($17.95/h) as the target. Open the Rules tab and enter yours; until then verdicts are based on the examples.",
                        "FKUB 一开始用的是示例车辆成本，目标时薪用的是安省最低工资（$17.95/h）。请到「规则」页填你自己的数字，在那之前的判断都按示例计算。"),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        Section(tr("Status", "运行状态")) {
            Text(tr("Accessibility service: ", "无障碍服务：") + when {
                status.serviceConnected -> tr("on", "已开启")
                enabledInSystem -> tr("enabled in system, waiting to connect", "已在系统中开启，等待连接")
                else -> tr("off", "未开启")
            })
            Text(tr("Watching Uber Driver: ", "监测 Uber Driver：") + when {
                !status.serviceConnected -> "—"
                !s.monitoringEnabled -> tr("paused", "已暂停")
                status.targetInForeground -> tr("active (target app in foreground)", "正在监测（目标应用在前台）")
                else -> tr("standby (target app not in foreground)", "待命（目标应用不在前台）")
            })
            val last = status.lastRecognition
            Text(
                tr("Last recognition: ", "最近一次识别：") + (last?.let {
                    "${DateFormat.getTimeInstance().format(Date(it.timeMs))} · ${if (it.success) tr("OK", "成功") else tr("unknown", "无法判断")} · ${it.summary}"
                } ?: tr("none yet", "暂无"))
            )
            // When the last offer couldn't be judged, show what was read and why, to make misreads easy to report.
            if (last != null && !last.success) {
                Text(
                    last.detail + (status.lastAdapterNote?.let { "\n" + it } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!status.serviceConnected) {
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }) {
                    Text(tr("Open accessibility settings", "打开系统无障碍设置"))
                }
                Text(
                    tr("Find FKUB in the list and turn it on. If the switch is greyed out on Android 13+ for a sideloaded app: ", "在列表中找到「FKUB · 订单判断」并开启。Android 13+ 侧载安装的应用如果开关是灰色的：") +
                        tr("Settings → Apps → FKUB → ⋮ (top right) → Allow restricted settings, then try again.", "系统设置 → 应用 → FKUB → 右上角 ⋮ → 允许受限设置，然后再开启。"),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SwitchRow(tr("Enable offer checks", "启用辅助判断"), s.monitoringEnabled, { v -> upd { it.copy(monitoringEnabled = v) } }, tr("When off, the service stays connected but doesn't recognize or alert", "关闭后服务保持连接但不识别、不提示"))
        }

        Section(tr("Alerts", "辅助设置")) {
            SwitchRow(tr("Vibration", "震动"), s.vibrationEnabled, { v -> upd { it.copy(vibrationEnabled = v) } })
            SwitchRow(
                tr("Screen edge glow", "屏幕边缘发光"), s.edgeGlowEnabled, { v -> upd { it.copy(edgeGlowEnabled = v) } },
                tr("Blue = must take, green = good pay, yellow = meets target, red = below target", "蓝 = 无脑接，绿 = 比较赚，黄 = 刚好达标，红 = 不达标"),
            )
            SwitchRow(
                tr("Colour wheel", "色环模式"), s.colorWheelEnabled, { v -> upd { it.copy(colorWheelEnabled = v) } },
                tr("Instead of four fixed colours, the colour mixes smoothly: red → orange → yellow → lime → green → teal → blue → purple. Each pure colour sits at the percentage you set below (100% = exactly your own standard); the further towards purple, the better. Sounds still follow the four tiers.",
                    "不再只有四种固定颜色，而是连续过渡：红 → 橙 → 黄 → 黄绿 → 绿 → 青 → 蓝 → 紫。每个纯色出现在下面设置的百分比处（100% = 刚好达到你自己的标准），越偏紫越值。提示音仍按四个档位。"),
            )
            if (s.colorWheelEnabled) {
                ColorWheelStopsSection(s, repo)
            }
            SwitchRow(tr("Top pill (estimated net hourly)", "顶部提示条（预估净时薪）"), s.overlayEnabled, { v -> upd { it.copy(overlayEnabled = v) } })
            SwitchRow(
                tr("Screenshot recognition (OCR)", "截图识别（OCR）"), s.ocrEnabled, { v -> upd { it.copy(ocrEnabled = v) } },
                tr("Uber hides the offer text from accessibility, so it's read from a screenshot on the device. Screenshots are never saved or uploaded", "Uber 弹出订单时会隐藏文字，需要截图后在本机识别。截图不保存、不上传"),
            )
            if (s.ocrEnabled) OcrBandSetting(s, repo)
            SwitchRow(
                tr("Show the pill in the middle of the screen", "悬浮提示放在屏幕中间"), s.overlayPosition == OverlayPosition.CENTER,
                { v -> upd { it.copy(overlayPosition = if (v) OverlayPosition.CENTER else OverlayPosition.TOP) } },
                tr("Top by default so it doesn't cover the accept area at the bottom (the overlay never intercepts touches)", "默认在顶部，避免遮挡底部接单区域（悬浮层不可点击，不会拦截触摸）"),
            )
            SwitchRow(
                tr("Keep the result until the offer is gone", "结果一直显示到订单消失"), s.overlayUntilGone,
                { v -> upd { it.copy(overlayUntilGone = v) } },
                tr("Off: hide it after a set time even if the offer is still on screen", "关闭后：到设定时间就收起，即使订单还在屏幕上"),
            )
            if (!s.overlayUntilGone) {
                Text(tr("Show the pill for ${s.overlaySeconds} s (hidden as soon as the offer disappears)", "悬浮提示显示 ${s.overlaySeconds} 秒（订单消失时立即隐藏）"))
                Slider(
                    value = s.overlaySeconds.toFloat(), valueRange = 3f..20f, steps = 16,
                    onValueChange = { v -> upd { it.copy(overlaySeconds = v.roundToInt()) } },
                )
            }
            if (s.developerMode) {
                SwitchRow(tr("Debug mode", "调试模式"), s.debugMode, { v -> upd { it.copy(debugMode = v) } }, tr("Enables snapshot capture and other tools (see the Debug tab)", "启用快照抓取等调试工具（见「调试」页）"))
            }
        }

        SoundSection(s, repo)

        // Fight Club style house rules: stay low-key. Private recommendations and the public repo are fine.
        Section(tr("The rules of FKUB", "FKUB 守则")) {
            Text(tr("1. The first rule of FKUB: you do not talk about FKUB in public.", "1. FKUB 第一条守则：不要公开跳脸谈论 FKUB。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("2. The second rule of FKUB: you DO NOT talk about FKUB in public.", "2. FKUB 第二条守则：不要！公开跳脸！谈论 FKUB。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("3. Want to share it? DM a driver you trust.", "3. 想推荐？私信发给信得过的司机。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("4. No screenshots in public groups or on TikTok, and no tagging the platform.", "4. 别在公开群、TikTok 上晒截图，别 @ 平台。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("5. FKUB never taps Accept or Decline. Which button you press is always your call.", "5. FKUB 不替你点接单或拒单，按哪个键永远是你自己决定。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("6. FKUB is free, forever. If someone charges you for it, it isn't FKUB.", "6. FKUB 永远免费。谁要你付钱，那就不是 FKUB。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("7. If this is your first night with FKUB, you have to set your own numbers.", "7. 如果这是你第一晚用 FKUB，你必须先填上自己的数字。"), style = MaterialTheme.typography.bodyMedium)
            Text(tr("Half a joke, half serious: keep it low-key. The source stays public on GitHub, and telling a friend in private is fine.", "半开玩笑半认真：低调就好。源码照常公开在 GitHub，私下告诉朋友完全没问题。"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        VersionFooter(s, repo)

    }
}

fun isServiceEnabled(ctx: Context): Boolean {
    val am = ctx.getSystemService(AccessibilityManager::class.java) ?: return false
    return am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.packageName == ctx.packageName }
}

/** Version line. Tapping it 7 times turns on developer options (the Debug tab), like Android's build number. */
@androidx.compose.runtime.Composable
private fun VersionFooter(s: AppSettings, repo: SettingsRepository) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var taps by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val version = androidx.compose.runtime.remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    Text(
        tr("Version $version", "版本 $version"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 16.dp).clickable {
            if (s.developerMode) return@clickable
            taps++
            if (taps >= 7) {
                taps = 0
                scope.launch { repo.update { it.copy(developerMode = true) } }
                android.widget.Toast.makeText(ctx, if (s.language == Lang.ZH) "已开启开发者选项（调试页）" else "Developer options on (Debug tab)", android.widget.Toast.LENGTH_SHORT).show()
            } else if (taps >= 4) {
                android.widget.Toast.makeText(ctx, if (s.language == Lang.ZH) "再点 ${7 - taps} 次" else "${7 - taps} more taps", android.widget.Toast.LENGTH_SHORT).show()
            }
        },
    )
}

/** Reading area for OCR: only this horizontal band of the screen is recognised. */
@androidx.compose.runtime.Composable
private fun OcrBandSetting(s: AppSettings, repo: SettingsRepository) {
    val scope = rememberCoroutineScope()
    var top by androidx.compose.runtime.remember(s.ocrTopPercent) { androidx.compose.runtime.mutableFloatStateOf(s.ocrTopPercent.toFloat()) }
    var bottom by androidx.compose.runtime.remember(s.ocrBottomPercent) { androidx.compose.runtime.mutableFloatStateOf(s.ocrBottomPercent.toFloat()) }
    fun save(t: Int, b: Int) = scope.launch { repo.update { it.copy(ocrTopPercent = t, ocrBottomPercent = b) } }
    fun show(t: Int, b: Int) = com.offerpilot.app.accessibility.OfferMonitorService.instance?.showOcrBand(t, b)
    Column {
        Text(tr("Reading area: ${top.roundToInt()}% – ${bottom.roundToInt()}% of the screen (top to bottom)", "读取范围：屏幕从上往下 ${top.roundToInt()}% – ${bottom.roundToInt()}%"))
        Text(tr("Top edge", "上边界"), style = MaterialTheme.typography.bodySmall)
        Slider(value = top, valueRange = 0f..90f, onValueChange = { top = minOf(it, bottom - 10f) },
            onValueChangeFinished = { save(top.roundToInt(), bottom.roundToInt()); show(top.roundToInt(), bottom.roundToInt()) })
        Text(tr("Bottom edge", "下边界"), style = MaterialTheme.typography.bodySmall)
        Slider(value = bottom, valueRange = 10f..100f, onValueChange = { bottom = maxOf(it, top + 10f) },
            onValueChangeFinished = { save(top.roundToInt(), bottom.roundToInt()); show(top.roundToInt(), bottom.roundToInt()) })
        Row {
            TextButton(onClick = { save(0, 100); show(0, 100) }) { Text(tr("Whole screen", "全屏")) }
            TextButton(onClick = { save(40, 100); show(40, 100) }) { Text(tr("Lower part", "下半部分")) }
            TextButton(onClick = { show(top.roundToInt(), bottom.roundToInt()) }) { Text(tr("Show on screen", "在屏幕上显示")) }
        }
        Text(
            tr("Smaller is faster and ignores map labels. Offer cards and Match cards sit in the lower part; the Trip Radar list starts near the top, so cards above the area won't get a badge.",
                "范围越小识别越快，也不会读到地图上的文字。弹出的订单和 Match 卡片都在下半部分；Trip Radar 列表从屏幕上方开始，范围以外的卡片不会显示标记。"),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * Five-thumb single-track slider for colour-wheel stops.
 * Red ≤ Yellow ≤ Green ≤ Blue ≤ Purple is enforced automatically.
 * Each thumb is taller than the previous one so they are easy to distinguish and hard to mis-tap.
 */
@Composable
private fun ColorWheelStopsSection(s: AppSettings, repo: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val cs = s.colorWheelStops
    fun commit(stops: ColorWheelStops) =
        scope.launch { repo.update { it.copy(colorWheelStops = stops) } }

    // Values in % (0–300), one per colour stop in ascending order.
    var values by remember(cs) {
        mutableStateOf(
            floatArrayOf(
                cs.red.toFloat() * 100f,
                cs.yellow.toFloat() * 100f,
                cs.green.toFloat() * 100f,
                cs.blue.toFloat() * 100f,
                cs.purple.toFloat() * 100f,
            )
        )
    }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp)) {
        Text(
            tr("Colour positions (% of required pay)", "颜色锚点（达标价的百分比）"),
            style = MaterialTheme.typography.labelMedium,
        )
        MultiThumbColorSlider(
            values = values,
            valueRange = 0f..300f,
            onValuesChange = { new ->
                values = new
            },
            onValuesChangeFinished = { new ->
                commit(
                    ColorWheelStops(
                        red    = new[0].toDouble() / 100.0,
                        yellow = new[1].toDouble() / 100.0,
                        green  = new[2].toDouble() / 100.0,
                        blue   = new[3].toDouble() / 100.0,
                        purple = new[4].toDouble() / 100.0,
                    )
                )
            },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
        Row {
            TextButton(onClick = {
                val def = ColorWheelStops()
                values = floatArrayOf(
                    def.red.toFloat() * 100f,
                    def.yellow.toFloat() * 100f,
                    def.green.toFloat() * 100f,
                    def.blue.toFloat() * 100f,
                    def.purple.toFloat() * 100f,
                )
                commit(def)
            }) { Text(tr("Reset", "恢复默认")) }
        }
        Text(
            tr(
                "Each thumb sets the ratio at which that colour is pure. The colour blends continuously between stops. " +
                    "Defaults: 🔴 50 % · 🟡 75 % · 🟢 100 % · 🔵 125 % · 🟣 150 %.",
                "每个滑块设定该颜色为纯色时对应的达标比值。两个锚点之间颜色连续过渡。" +
                    "默认：🔴 50% · 🟡 75% · 🟢 100% · 🔵 125% · 🟣 150%。",
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Multi-thumb slider
// ---------------------------------------------------------------------------

/** Colours for each of the five stops (pure form). */
private val STOP_COLORS = listOf(
    Color(0xFFE53935), // red
    Color(0xFFFDD835), // yellow
    Color(0xFF43A047), // green
    Color(0xFF1E88E5), // blue
    Color(0xFF8E24AA), // purple
)

/**
 * A single-track slider with [values.size] thumbs.
 * Thumbs are constrained so that [values[i] ≤ values[i+1]] at all times (a gap of at least 1 is kept on drag).
 * Each thumb is progressively taller: thumb 0 is the shortest (red), thumb 4 is the tallest (purple).
 */
@Composable
private fun MultiThumbColorSlider(
    values: FloatArray,
    valueRange: ClosedFloatingPointRange<Float>,
    onValuesChange: (FloatArray) -> Unit,
    onValuesChangeFinished: (FloatArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    // Track geometry in dp → px are computed inside Canvas.
    val trackHeightDp = 6.dp
    val thumbMinHeightDp = 20.dp  // red (shortest)
    val thumbStepDp = 8.dp        // each successive thumb is this much taller
    val thumbWidthDp = 10.dp
    val labelAreaDp = 20.dp       // space above track for labels + tick marks
    val totalHeightDp = labelAreaDp + thumbMinHeightDp + (thumbStepDp * (values.size - 1)) + 4.dp
    val hPadDp = thumbWidthDp / 2 + 2.dp  // horizontal padding so edge thumbs don't clip

    // Which thumb is currently being dragged (-1 = none).
    var dragging by remember { mutableIntStateOf(-1) }
    // Local mutable copy so the Canvas sees live updates during drag without a full recomposition round-trip.
    // One state object for the whole life of the slider: the gesture handlers below are created once and keep
    // pointing at it. (Re-creating it whenever [values] changed left them editing a stale copy, so the first touch
    // after "Reset" brought the old positions back.)
    val liveState = remember { mutableStateOf(values.copyOf()) }
    var liveValues by liveState
    androidx.compose.runtime.SideEffect {
        if (dragging < 0 && !liveState.value.contentEquals(values)) liveState.value = values.copyOf()
    }

    Box(modifier.height(totalHeightDp)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        // Snap the nearest thumb to the tapped position.
                        val hPadPx = with(density) { hPadDp.toPx() }
                        val trackWidth = size.width - hPadPx * 2
                        val tapped = ((offset.x - hPadPx) / trackWidth)
                            .coerceIn(0f, 1f) * (valueRange.endInclusive - valueRange.start) + valueRange.start
                        val nearest = liveValues.indices.minByOrNull { abs(liveValues[it] - tapped) } ?: return@detectTapGestures
                        val updated = liveValues.copyOf()
                        updated[nearest] = tapped
                        // Clamp neighbours.
                        for (i in 1 until updated.size) updated[i] = updated[i].coerceAtLeast(updated[i - 1])
                        for (i in updated.size - 2 downTo 0) updated[i] = updated[i].coerceAtMost(updated[i + 1])
                        liveValues = updated
                        onValuesChange(updated)
                        onValuesChangeFinished(updated)
                    }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            val hPadPx = with(density) { hPadDp.toPx() }
                            val trackWidth = size.width - hPadPx * 2
                            val ratio = ((offset.x - hPadPx) / trackWidth).coerceIn(0f, 1f)
                            val tapped = ratio * (valueRange.endInclusive - valueRange.start) + valueRange.start
                            // Pick the thumb whose centre is closest to the touch point.
                            dragging = liveValues.indices.minByOrNull { abs(liveValues[it] - tapped) } ?: -1
                        },
                        onDragEnd = {
                            if (dragging >= 0) onValuesChangeFinished(liveValues)
                            dragging = -1
                        },
                        onDragCancel = {
                            if (dragging >= 0) onValuesChangeFinished(liveValues)
                            dragging = -1
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val idx = dragging
                            if (idx < 0) return@detectHorizontalDragGestures
                            val hPadPx = with(density) { hPadDp.toPx() }
                            val trackWidth = size.width - hPadPx * 2
                            val rangeDelta = (dragAmount / trackWidth) * (valueRange.endInclusive - valueRange.start)
                            val updated = liveValues.copyOf()
                            updated[idx] = (updated[idx] + rangeDelta).coerceIn(valueRange.start, valueRange.endInclusive)
                            // Enforce ordering with a gap of at least 1 %.
                            if (idx > 0) updated[idx] = updated[idx].coerceAtLeast(updated[idx - 1] + 1f)
                            if (idx < updated.size - 1) updated[idx] = updated[idx].coerceAtMost(updated[idx + 1] - 1f)
                            liveValues = updated
                            onValuesChange(updated)
                        },
                    )
                }
        ) {
            val hPadPx = with(density) { hPadDp.toPx() }
            val trackH = with(density) { trackHeightDp.toPx() }
            val thumbW = with(density) { thumbWidthDp.toPx() }
            val thumbMinH = with(density) { thumbMinHeightDp.toPx() }
            val thumbStep = with(density) { thumbStepDp.toPx() }
            val labelAreaPx = with(density) { labelAreaDp.toPx() }

            val trackWidth = size.width - hPadPx * 2
            val trackY = labelAreaPx + (size.height - labelAreaPx) / 2f - trackH / 2f

            // --- Draw gradient track ---
            val gradientColors = listOf(
                Color(0xFFE53935), // red
                Color(0xFFFF7043), // orange
                Color(0xFFFDD835), // yellow
                Color(0xFF9CCC65), // lime
                Color(0xFF43A047), // green
                Color(0xFF26A69A), // teal
                Color(0xFF1E88E5), // blue
                Color(0xFF8E24AA), // purple
            )
            drawRect(
                brush = Brush.horizontalGradient(gradientColors, startX = hPadPx, endX = hPadPx + trackWidth),
                topLeft = Offset(hPadPx, trackY),
                size = Size(trackWidth, trackH),
            )

            // --- Draw thumbs ---
            liveValues.forEachIndexed { i, v ->
                val fraction = (v - valueRange.start) / (valueRange.endInclusive - valueRange.start)
                val cx = hPadPx + fraction * trackWidth
                val thumbH = thumbMinH + i * thumbStep
                val thumbTop = trackY + trackH / 2f - thumbH / 2f

                // Shadow / outline
                drawRoundRect(
                    color = Color(0x44000000),
                    topLeft = Offset(cx - thumbW / 2f - 1f, thumbTop - 1f),
                    size = Size(thumbW + 2f, thumbH + 2f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(thumbW / 2f + 1f),
                )
                // Fill with stop colour
                drawRoundRect(
                    color = STOP_COLORS[i],
                    topLeft = Offset(cx - thumbW / 2f, thumbTop),
                    size = Size(thumbW, thumbH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(thumbW / 2f),
                )

                // --- Label above thumb ---
                val labelStyle = TextStyle(
                    color = STOP_COLORS[i],
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
                val pct = "${liveValues[i].roundToInt()}%"
                val measured = textMeasurer.measure(pct, labelStyle)
                val lx = (cx - measured.size.width / 2f).coerceIn(0f, size.width - measured.size.width)
                drawText(measured, topLeft = Offset(lx, 0f))
            }
        }
    }
}
