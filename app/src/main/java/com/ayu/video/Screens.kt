package com.ayu.video

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.toSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size

/**
 * 海报卡片：v1.0.1 的 bug 是只画纯色渐变 + 文字冒充海报，MacCMS 返回的 vod_pic
 * 解析到了却从来没加载，所以真机上全是色块。
 * v1.0.2 用 Coil（开源图片库）真加载 vod_pic：加载中显示占位、失败显示默认图，
 * 只有 pic 为空的演示片才用渐变占位。
 * v1.0.11 上滑卡顿主因（用户真机仍卡，v1.0.9 的触发提前 + 预取没根治）：
 * 以前这里用 SubcomposeAsyncImage：它对每个状态（加载中/成功/失败）都跑一次
 * 子组合（subcomposition），18 张海报一页、每张加载完成都再组合一次，
 * 快滑时主线程一边布局新行、一边给 18 张图逐个做子组合，就是掉帧的来源
 * （Coil 文档：SubcomposeAsyncImage 比 AsyncImage 慢，正是因为要子组合；
 * 只有需要在加载/失败态里放任意 Composable 内容时才用它）。
 * 现改回 AsyncImage + 占位 Box 垫在图下面：图到了盖住占位、失败就露占位，
 * 效果一样、少一次子组合。请求尺寸仍是 360×540（按显示尺寸下采样，
 * 显示约 330×495px，见 JVM 实测：原图 1280×1920 全解码比下采样慢得多，
 * 但请求尺寸本身已经是对的，不是卡顿主因）。
 * v1.0.4 防花屏/闪退仍保留：加载中/失败用纯色块占位，不再放带标题文字的
 * 渐变图做 crossfade（文字和图片交叠闪就是“花屏”）；稳定 memoryCacheKey +
 * 磁盘缓存，同一张图不重复解码。
 */
@Composable
fun PosterFallback(v: Video) {
    // v1.0.82 玻璃：占位用深蓝紫渐变（DarkGradientStops）——白粗体片名
    // 在上面可读；浅色主题也不用淡灰占位，与 App 渐变底同一套语言。
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(DarkGradientStops)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            v.title, color = Color.White.copy(alpha = 0.9f), fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(8.dp),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** v1.0.29 海报回归：加载失败的占位——与加载中的灰块区分开
 * （深底 + 文字 + 点按重试），失败原因记 Repo.recordPosterError。
 * v1.0.69：只剩详情页头图用它（头图无外层进详情点击，保留点按重试）；
 * 首页/搜索/猜你喜欢的海报卡失败时改画中性标题占位 PosterFallback，
 * 点海报走外层进详情（内层 clickable 曾盖住外层、点失败海报永远进
 * 不了详情）。 */
@Composable
fun PosterFailed(onRetry: () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.errorContainer)
            .clickable { onRetry() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "图片加载失败\n点按重试",
            color = MaterialTheme.colorScheme.onErrorContainer,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(8.dp),
        )
    }
}

/** 同上，无影片对象时用的纯色占位（v1.0.82：深蓝紫渐变，与 PosterFallback 同款）。 */
@Composable
fun PosterPlaceholder() {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(DarkGradientStops)))
}

/**
 * v1.0.22：海报卡片副标题“年份 · 类型”（参考 App 的做法）。
 * 年份/类型哪个有就写哪个，都没有返回空（调用方不显示这行）。
 */
internal fun posterSubtitle(year: Int, genre: String): String {
    val parts = listOfNotNull(
        year.takeIf { it > 0 }?.toString(),
        genre.trim().ifEmpty { null },
    )
    return parts.joinToString(" · ")
}

/** v1.0.31：海报请求带 Referer（防盗链图床 403 用，见 Data.kt 的
 * posterReferer）——源站域名优先，没有就用图自己的 origin。
 * v1.0.69：attempt 是 Referer 降级档位（见 posterRefererAttempt）——
 * 0 源站 origin、1 图自身 origin、2 不带 Referer；调用方失败时逐档推进。
 * v1.0.77：explicitReferer 非空时（图地址自带 @Referer=，见
 * stripPicUrlSuffixes）全档位都用它——源站给的值最权威，不参与降级。 */
private fun ImageRequest.Builder.withPosterReferer(picUrl: String, siteReferer: String, attempt: Int = 0, explicitReferer: String = ""): ImageRequest.Builder {
    val r = if (explicitReferer.isNotEmpty()) explicitReferer
        else posterRefererAttempt(picUrl, siteReferer, attempt) ?: return this
    if (r.isNotEmpty()) addHeader("Referer", r)
    return this
}

/** v1.0.77：图地址自带的其它显式头（@User-Agent=/@Cookie=/@Headers= 里
 * 的，见 stripPicUrlSuffixes）——Referer 除外（它走 withPosterReferer
 * 的 explicitReferer，全档位固定用源站给的值，不参与降级）。 */
private fun ImageRequest.Builder.withPicExtraHeaders(headers: Map<String, String>): ImageRequest.Builder {
    for ((k, v) in headers) {
        if (k.equals("Referer", ignoreCase = true)) continue
        if (v.isNotEmpty()) addHeader(k, v)
    }
    return this
}

@Composable
fun PosterCard(v: Video, onClick: () -> Unit, mergedCount: Int = 0) {
    // v1.0.78 B 组（FongMi 移动端 adapter_vod.xml + 任务）：竖版 2:3 海报、
    // 12dp 圆角；片名居中在图下方、13sp、单行省略（FongMi name：居中、
    // maxLines 1、autoSize 12–14sp，取 13sp）；右下角一个黑半透明小 pill
    // （更新至 N 集/清晰度，FongMi remark 角标 12sp、容器色 80% 底；任务
    // 定黑半透明底，沿用 PosterBadgeBackground）。
    // v1.0.22 的“年份 · 类型”副标题行已删（FongMi 网格卡只有片名一行）；
    // “另有 N 个源”聚合行保留（搜索跨源聚合的既有信息，见 v1.0.33）。
    Column(Modifier.clickable { onClick() }) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(12.dp))
                // v1.0.82 玻璃：海报 1px 玻璃描边（预览 .poster）。
                .border(1.dp, LocalGlass.current.border, RoundedCornerShape(12.dp))
        ) {
            val pic = normalizePicUrl(v.pic)
            if (pic.isNotEmpty()) {
                // v1.0.11：AsyncImage + 占位垫底（见文件头注释），不要
                // SubcomposeAsyncImage（每张图多一次子组合，快滑掉帧的主因）。
                // 图到了盖住占位；加载失败 AsyncImage 不画东西，露出占位。
                // v1.0.29：加载中/失败不再是同一个灰块——失败记错误日志
                // （地址 + 状态码）并显示可区分的失败占位，点按重试。
                // v1.0.77：TVBox @-后缀——干净地址 + 显式头（见
                // stripPicUrlSuffixes；后缀自带的 Referer 全档位固定用，
                // 不参与降级）。注意 remember/key 都用干净地址（同一张图
                // 一个身份，不因后缀不同多占一份缓存）。
                val (cleanPic, picHeaders) = remember(pic) { stripPicUrlSuffixes(pic) }
                val explicitReferer = picHeaders["Referer"].orEmpty()
                var posterFailed by remember(cleanPic) { mutableStateOf(false) }
                // v1.0.69：Referer 降级档位——失败时自动换下一档重建请求再试
                // 一次（源站 origin → 图自身 origin → 不带 Referer），档位
                // 用完才算真失败；失败态画中性标题占位，不再吞点按（外层
                // Column 的进详情点击照常生效）。
                var refererAttempt by remember(cleanPic) { mutableStateOf(0) }
                Box(Modifier.fillMaxSize()) {
                    if (posterFailed) {
                        PosterFallback(v)
                    } else {
                        PosterPlaceholder()
                    }
                    key(cleanPic, refererAttempt) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(cleanPic)
                                .withPicExtraHeaders(picHeaders)
                                .withPosterReferer(cleanPic, v.picReferer, refererAttempt, explicitReferer)
                                .size(Size(360, 540))
                                // v1.0.6：memoryCacheKey 规范化——同一张图多个 URL
                                // （只差 ?w= 这类尺寸参数）只缓存一份，不重复解码。
                                // v1052 part7 P2-03：内存键与磁盘键用同一归一化规则
                                // （normalizedPosterCacheKey），磁盘不再为尺寸参数
                                // 存多份，鉴权参数不同的图也不再撞内存键串图。
                                .memoryCacheKey(normalizedPosterCacheKey(cleanPic))
                                .diskCacheKey(normalizedPosterCacheKey(cleanPic))
                                .diskCachePolicy(CachePolicy.ENABLED)
                                .build(),
                            contentDescription = v.title,
                            contentScale = ContentScale.Crop,
                            onError = {
                                // v1.0.77：显式 Referer 在手时不降级（没有新档
                                // 位可试），直接算真失败；否则按三档推进。
                                val hasNext = explicitReferer.isEmpty() &&
                                    posterRefererAttempt(cleanPic, v.picReferer, refererAttempt + 1) != null
                                Repo.recordPosterError(cleanPic, it.result.throwable, refererAttempt, !hasNext)
                                if (hasNext) refererAttempt++ else posterFailed = true
                            },
                            onSuccess = { posterFailed = false },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            } else {
                PosterFallback(v)
            }
            // v1.0.78 B 组：右下角一个黑半透明小 pill——有更新状态写状态
            // （更新至 N 集/已完结），没有写 badge（清晰度等）；类型不再压
            // 在图上（FongMi 网格卡图上只有 site/remark 角标，类型不在卡上）。
            // 旧的顶部 badge 角标与底部通栏渐变条（状态左 + 类型右）已删。
            val pillText = v.status.ifEmpty { v.badge }
            if (pillText.isNotEmpty()) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(PosterBadgeBackground)
                        // v1.0.82 玻璃：角标白 22% 描边（预览 .poster .remark）。
                        .border(1.dp, VideoGlassBorder, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        pillText, color = Color.White, fontSize = FongMiBadgeSize,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            v.title, fontSize = 13.sp, lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 6.dp),
        )
        // v1.0.33：搜索跨源同名聚合——同一部片多源只列一次（先出现者胜），
        // 另有几个源就多一行蓝色小字（Repo.searchMerged 里的计数，见
        // Store.dedupeSearchGroup）；首页/片库不走这条（mergedCount=0
        // 时不画这行）。
        if (mergedCount > 0) {
            Text(
                "另有 $mergedCount 个源", fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 2.dp),
            )
        }
    }
}

/**
 * v1.0.12：PagedVideoGrid 已删（只被已废弃的 DiscoverScreen 用）。
 * 无限滚动海报网格现在是 HomeScreen 里整页 LazyColumn 的一部分：
 * 离底部还剩一屏（9 项）触发显示更多/拉下一页，还剩两批（36 项）时
 * 后台预取下一页，debounce 100ms、节流 300ms；底部脚显示
 * “正在加载更多…”或“已全部加载 · 共 N 部”。
 */
/**
 * v1.0.22：滑动 pill 指示器（对标 Ayu-go 底部导航的手感——Ayu-go 的
 * tabIndicator 是 ObjectAnimator 350ms + OvershootInterpolator(1.6f)，
 * 指示条弹性滑过去、轻微冲过再回弹）。
 *
 * v1.0.23 两处修正（PJZ110 21:07 截图实测）：
 * ① 居中：1.0.22 用 boundsInParent() 量 chip——它是 chip 在「行」
 *    里的矩形，含 Row 自身的顶部内边距（主行 padding(vertical=8dp)、
 *    子行 padding(top=8dp)），而 pill 画在 SlidingPillBox 自己的 Box
 *    里；实测 pill 比 chip 高出约 8dp，文字在 pill 里偏下 27.5px、
 *    两行偏移完全相同。现在改按 Box 相对坐标量（localBoundingBoxOf），
 *    padding 与滚动偏移由坐标变换自己算，pill 与选中 chip 严格对中
 *    （水平与垂直）；Box 坐标未到时回退 boundsInParent。
 * ② 动效：1.0.22 用 spring(0.8f / StiffnessMediumLow) 同时推 left
 *    与 width——弹簧来回震荡、宽高同步拉伸，视觉上就是拖影/重影；
 *    Ayu-go 1.0.171 源码 placeTabIndicator 只给 X 做动画（350ms +
 *    OvershootInterpolator(1.6f)，单次轻微过冲后停稳），宽高与 Y
 *    直接贴到目标，1.0.163 还明确删了横向拉伸（scaleX 会把 pill
 *    圆角拉扁）。这里改成完全等价的做法：只动 left，宽高/Y 直接
 *    snap；动画开始前取消上一轮（LaunchedEffect 重启即取消），
 *    同一时刻只画一个实心 pill，不许残影/双影。
 *
 * 用法：把 SlidingPillBox 当作直接包着那一行选项的容器（可横滑的容器也行，
 * pill 在容器里、会跟着内容一起滚），行里每个选项挂 Modifier.pillRect(key)
 * 量自己的位置；选中 key 一变，pill 就滑过去。首次出现时直接贴到选中项上
 * （不从 0 滑入）；同一选项只因滚动/布局变位时直接跟上，不动画。
 * 只加动画，不改结构与颜色：pill 的颜色/圆角由调用方传（就是原来选中项的底）。
 */
internal class SlidingPillState {
    val left = Animatable(0f, Float.VectorConverter)
    val top = Animatable(0f, Float.VectorConverter)
    val width = Animatable(0f, Float.VectorConverter)
    val height = Animatable(0f, Float.VectorConverter)
    private var initialized = false
    /** 最后一次动画/贴合的选中 key（v1.0.41：SlidingPillBox 用它判断
     * 位置漂移是不是“同一选中项”的事）。 */
    var lastKey: String? = null
        private set

    /** 同一选中项的位置漂移直接贴过去（不启动动画、不取消正在滑的动画
     * 的调用方责任——只在动画没跑时调，见 SlidingPillBox）。 */
    suspend fun snapTo(rect: Rect) {
        left.snapTo(rect.left)
        top.snapTo(rect.top)
        width.snapTo(rect.width)
        height.snapTo(rect.height)
    }

    // v1.0.43 P1-13：无选中项时把 pill 尺寸 snap 到 0（隐藏），不留在
    // 上一个选中项的旧坐标上（空 key 时 LaunchedEffect 直接调它，不死等矩形）。
    suspend fun snapZero() {
        width.snapTo(0f)
        height.snapTo(0f)
    }

    suspend fun moveTo(key: String, rect: Rect) {
        if (!initialized) {
            left.snapTo(rect.left)
            top.snapTo(rect.top)
            width.snapTo(rect.width)
            height.snapTo(rect.height)
            initialized = true
            lastKey = key
            return
        }
        // 尺寸与纵向直接贴到目标（Ayu-go：宽高走 LayoutParams 直接设、
        // Y 直接 setY，只给 X 做动画）；横向不拉伸，pill 圆角不变形。
        top.snapTo(rect.top)
        height.snapTo(rect.height)
        if (key != lastKey) {
            lastKey = key
            // Ayu-go 等价：350ms + OvershootInterpolator(1.6f)，单次
            // 轻微过冲（峰值约 1.09）后停稳，不震荡；上一轮动画已由
            // LaunchedEffect 重启取消。
            // v1.0.24 拖影再修：left 与 width 用同一个 350ms 补间并行
            // 动画——分类 chip 宽度各不相同（“全部” vs “连续剧”），旧
            // 做法宽瞬间 snap、只有 left 在滑，pill 先在原地突然变宽
            // 再扫过去，看着就是拖影/抹过去。Ayu-go 四个 tab 等宽、宽
            // 从不变，所以它只推 X 就够；这里宽也要跟着滑，但改的是
            // 布局尺寸、不是 scaleX，圆角不会拉扁。两路同 duration/
            // easing、同时启动，取消时一起取消（LaunchedEffect 重启即
            // 取消 moveTo 的整个协程）。底部 tab 三项等宽，宽动画在
            // 那里是空操作，不影响底部手感。
            coroutineScope {
                launch { left.animateTo(rect.left, tween(durationMillis = 350, easing = overshootEasing(1.6f))) }
                launch { width.animateTo(rect.width, tween(durationMillis = 350, easing = overshootEasing(1.6f))) }
            }
        } else {
            left.snapTo(rect.left)
            width.snapTo(rect.width)
        }
    }
}

/** Android OvershootInterpolator(tension) 的曲线（Ayu-go
 *  placeTabIndicator 同款）：f(t) = (t-1)²·((tension+1)(t-1)+tension)+1。
 *  tension=1.6 时峰值约 1.09，单次冲过目标再回落，不震荡。纯函数，可测。 */
internal fun overshootEasing(tension: Float): Easing = Easing { t ->
    val f = t - 1f
    f * f * ((tension + 1f) * f + tension) + 1f
}

/** chip 在 SlidingPillBox 的 Box 内的矩形：优先用 Box 相对坐标
 *  （localPositionOf + 自身尺寸——行的内边距与滚动偏移都由坐标变换算掉），
 *  Box 坐标未到或不在同一层级时回退 boundsInParent。 */
internal fun pillRectInBox(coords: LayoutCoordinates, boxCoords: LayoutCoordinates?): Rect {
    val fromBox = try {
        boxCoords?.let { box ->
            val topLeft = box.localPositionOf(coords, Offset.Zero)
            Rect(topLeft, coords.size.toSize())
        }
    } catch (_: Exception) {
        null
    }
    return fromBox ?: coords.boundsInParent()
}

/** SlidingPillBox 的作用域：选项用它量位置。 */
internal class PillScope internal constructor(
    private val rects: MutableMap<String, Rect>,
    private val chipCoords: MutableMap<String, LayoutCoordinates>,
    private val boxCoords: LayoutCoordinates?,
) {
    fun Modifier.pillRect(key: String): Modifier = this.onGloballyPositioned { coords ->
        chipCoords[key] = coords
        val r = pillRectInBox(coords, boxCoords)
        if (rects[key] != r) rects[key] = r
    }
}

@Composable
internal fun SlidingPillBox(
    modifier: Modifier = Modifier,
    selectedKey: String,
    pillColor: Color,
    pillShape: RoundedCornerShape,
    content: @Composable PillScope.() -> Unit,
) {
    val rects = remember { mutableStateMapOf<String, Rect>() }
    val chipCoords = remember { mutableStateMapOf<String, LayoutCoordinates>() }
    val boxCoordsState = remember { mutableStateOf<LayoutCoordinates?>(null) }
    val state = remember { SlidingPillState() }
    val target = rects[selectedKey]
    // v1.0.41 蓝块卡住修（用户 2026-12-08 21:37 反馈：顶部点击滑动的
    // 蓝色方块有概率卡住）：动画 effect 的 key 只含 selectedKey，不含
    // target。以前 key 是 (selectedKey, target)——选中后 chip 变粗改宽、
    // 横滑行滚动、列表重建都会让 target 变，effect 重启、把跑了一半的
    // 350ms 动画取消重跑；更新一来就重跑，pill 就卡在半路不动了。
    // 矩形没量到时等一帧（snapshotFlow 等第一个非空矩形），不等到就
    // 不动，不提前返回丢掉这次选中。
    // v1.0.43 P1-13：selectedKey 为空时直接把 pill 藏起来（snap 到 0），
    // 不等矩形——以前空 key 会在 snapshotFlow.first { it != null } 上
    // 永远挂起，pill 卡在上一个父分类的子项位置不动。
    LaunchedEffect(selectedKey) {
        if (selectedKey.isEmpty()) {
            state.snapZero()
            return@LaunchedEffect
        }
        val r = snapshotFlow { rects[selectedKey] }.first { it != null } ?: return@LaunchedEffect
        state.moveTo(selectedKey, r)
    }
    // 同一选中项的位置漂移（滚动、变粗定型后）只在动画跑完后贴过去，
    // 不取消正在滑的动画。
    LaunchedEffect(target) {
        val r = target ?: return@LaunchedEffect
        if (state.lastKey == selectedKey && !state.left.isRunning && !state.width.isRunning) {
            state.snapTo(r)
        }
    }
    // Box 坐标一到，把已量到的 chip 按 Box 相对坐标重算一遍
    // （不依赖 pillRect 回调重跑——首帧 chip 回调先于 Box 回调）。
    LaunchedEffect(boxCoordsState.value) {
        val bc = boxCoordsState.value ?: return@LaunchedEffect
        chipCoords.forEach { (key, coords) ->
            val r = pillRectInBox(coords, bc)
            if (rects[key] != r) rects[key] = r
        }
    }
    val density = LocalDensity.current
    Box(modifier.onGloballyPositioned { boxCoordsState.value = it }) {
        // pill 在内容下面一层；还没量到位置时宽高为 0，不可见、不占地方。
        Box(
            Modifier
                .offset { IntOffset(state.left.value.roundToInt(), state.top.value.roundToInt()) }
                .size(
                    with(density) { state.width.value.toDp() },
                    with(density) { state.height.value.toDp() },
                )
                .background(pillColor, pillShape)
        )
        // 读 boxCoordsState.value 让组合订阅它：Box 坐标一到就重组，
        // pillRect 修饰符重建、回调重跑，rects 按 Box 相对坐标重算。
        PillScope(rects, chipCoords, boxCoordsState.value).content()
    }
}

// v1.0.43 P2-14：分类 chip 的 key 与选中比较用 id，显示才用映射名——
// 源站“电视剧”和“电视”都映射成“剧集”时，两个 chip 共用 key "剧集"、
// rects 互相覆盖、点第二个永远选中第一个。回退分类（LIB_CATS，名字
// 本身唯一）在调用处 map 成 CatChip(it, it)；不再留 List<String> 重载，
// 两个重载擦除后 JVM 签名相同会平台声明冲突。
// v1052 part4 P1-01：“全部”的合法 key——SlidingPillBox 里空字符串是“无选中”
// 的哨兵（v1.0.43 P1-13：空 key 藏 pill；底部导航非 tab 屏也靠它藏 pill），
// 不能再拿 "" 当“全部”的 key，否则默认态 pill 永远不显示。CatRow 的“全部”
// 用这个非空 key，调用方在进出 pickCategory 时与 "" 互转。
internal const val ALL_CATEGORY_ID = "__all__"

data class CatChip(val id: String, val label: String)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CatRow(items: List<CatChip>, selectedId: String, onSelect: (String) -> Unit) {
    // v1.0.78 B 组（FongMi fragment_vod.xml type 行 + adapter_type.xml）：
    // 横向滚动行，左右边距 8dp、下边距 12dp（FongMiTypeRowPaddingBottom）；
    // chip 是 shape_item_round：28dp 圆角、12dp/6dp 内边距、14sp；
    // v1.0.82 玻璃：选中态按预览 .chip.on = 强调色实心 pill + 白字
    // （滑动 pill 整体滑过，用户定的 Ayu-go 做法，保留 SlidingPillBox）；
    // 未选中透明底 + 65% 灰字。
    // v1.0.20 的玻璃容器 + v1.0.22 的滑动 pill 保留（只换颜色/圆角/字阶，
    // 不改交互）；选中字不再加粗（FongMi 无加粗）。
    SlidingPillBox(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(start = 8.dp, end = 8.dp, bottom = FongMiTypeRowPaddingBottom),
        selectedKey = selectedId,
        pillColor = MaterialTheme.colorScheme.primary,
        pillShape = RoundedCornerShape(50),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { item ->
                val sel = item.id == selectedId
                Box(
                    Modifier.pillRect(item.id)
                        .clip(RoundedCornerShape(28.dp))
                        .clickable { onSelect(item.id) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        item.label,
                        fontSize = 14.sp,
                        color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                    )
                }
            }
        }
    }
}

/**
 * v1.0.11 首页（用户：移除豆瓣首页显示，直接用视频源显示）：
 * - 豆瓣全部删掉：DoubanRowBlock / DoubanCard / DoubanRowScreen /
 *   pickDoubanTitle / Repo.loadDouban / Douban.kt / doubanio 拦截器，
 *   一个不留，不留死代码。
 * - 结构：源站自己的分类（父分类一行 + 子分类一行，与片库同一套，
 *   不是写死的推荐/电影/剧集）→ 三列海报网格 → 上滑无限分页（v1.0.9 的
 *   触发提前 + 预取提速保留）。
 * - v1.0.17：顶栏当前源名与“导入”删掉，源切换在“我的 → 片源与配置 →
 *   视频源”子页里。
 * - v1.0.18：首页顶部加搜索栏（点进压栈搜索页，底部不再有搜索 tab）；
 *   “继续观看”大卡从首页删掉；v1.0.37 起“我的”页也不用大卡（改 3 张
 *   数字快捷卡），ResumeCard 已删。
 * - 分类状态与片库共用 Repo.remoteTypeId（同一片库显示源、同一分类），
 *   首页换分类 = 片库换分类，不会两边各拉一套。
 * - 列表由源站分页按 typeId 过滤（loadBrowse 已做），UI 不再按分类名
 *   二次过滤；只有源站没拉到、回退演示数据时才按分类名过滤。
 */
@Composable
fun HomeScreen(
    mod: Modifier,
    onOpen: (String) -> Unit,
    onOpenSearch: () -> Unit = {},
    // v1052 part4 P2-05：去“我的 → 视频源”导入页的出口（MainActivity 侧接
    // goTab(Screen.My) 后置 mySub = "sources-list"；默认空实现，调用方未接线时
    // 菜单项不出现——见下源菜单空态）。
    onOpenSources: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var visibleCount by ScrollMemory.homeVisibleCount
    val listState = ScrollMemory.homeListState
    // v1.0.7：首页/片库用设置里自选的片库显示源（默认影子资源），不再写死
    // sources[0]。启动时 Repo.init 已先恢复上次缓存的第 1 页，列表秒出，
    // 这里再拉新替换；回到首页时源没换就不重拉（不重置滚动位置）。
    // v1.0.21：加载改成对片库显示源做响应式订阅——key 是显示源 api，
    // 源一变就按 shouldReloadHome 判断重拉。根因（用户 1.0.20 反馈）：
    // 原 LaunchedEffect(Unit) 只在首次组合跑一次，tab 常驻不销毁、回
    // 首页不重跑；加源又只落库、不设显示源、不触发 loadBrowse，所以加
    // 完源首页还停在旧源列表上，非重启不刷新。条件本身不变（源一致且
    // 列表非空就不重拉，保滚动位置；setDisplaySource 已拉过时
    // currentSource 已是新源，不重复拉）。
    val displayApi = Repo.displaySource()?.api
    // v1.0.78 B 组：首页顶部搜索栏已删（搜索只走工具栏菜单，见
    // UI_SPEC_FONGMI.md §4.2）——原来嵌在搜索栏里的切换片源下拉随之去掉，
    // 切源走工具栏“站点”菜单进源管理页（MainActivity VodToolbar 已接）。
    // v1.0.78 B 组：链接 FAB 弹窗状态（见文末 FAB 与弹窗）。
    val ctx = LocalContext.current
    var showLinkDialog by remember { mutableStateOf(false) }
    var linkInput by remember { mutableStateOf("") }
    // 确认链接：按 MainActivity.openParseUrl 同款构造临时解析 Video
    // （标题“解析视频”，与源管理页 ParseResultView 的回退标题一致），
    // 注册后 onOpen 进详情页（autoPlay 接不到，见文末 FAB 注释）。
    fun confirmLink() {
        val url = linkInput.trim()
        if (url.isEmpty()) return
        val v = Video(
            id = stableParseVideoId(url), title = "解析视频",
            category = "解析", type = "解析", year = 2026,
            region = "", genre = "", rating = 0f, status = "",
            badge = "", episodes = 1, desc = url, hot = 0,
            c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, playPage = url,
        )
        Repo.setTempVideo(v)
        showLinkDialog = false
        onOpen(v.id)
    }
    // v1.0.47 P0-1：自动切源提示在首页只显示一次——3 秒后清掉（与
    // MyMainPage 的 importedInfo 3 秒自动消失同款；只清当时那条，
    // 3 秒内换了新提示就以新提示为准，不误删）。loadBrowse 开始时
    // 也会清 remoteNotice（Store.kt），这里是显示后的兜底清理。
    val remoteNotice = Repo.remoteNotice.value
    LaunchedEffect(remoteNotice) {
        if (remoteNotice.isNotEmpty()) {
            delay(3000)
            if (Repo.remoteNotice.value == remoteNotice) Repo.remoteNotice.value = ""
        }
    }
    // v1.0.33：分类切换 100ms 防抖——快速连点多个分类只发最后一次
    // loadBrowse（前面的取消掉）；滚动回顶与 visibleCount = 18 保持
    // 同步立即执行（不防抖，点下去立刻有反馈）。Repo.loadBrowse 入口
    // 本身也有取消上一轮的保护，这里是第二道（少一次无效请求）。
    // （v1.0.47 P2-9：声明提前到 LaunchedEffect(displayApi) 之前——
    // effect 里要取消 pickJob，Kotlin 不许 lambda 捕获后声明的局部变量。）
    var pickJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // v1.0.47 P2-1：回顶 + 重置显示批数（源菜单 onClick、换分类、
    // LaunchedEffect(displayApi) 兜底重拉三处共用）。
    fun resetHomeList() {
        visibleCount = 18
        scope.launch { listState.scrollToTopSafe() }
    }
    LaunchedEffect(displayApi) {
        // v1.0.47 P2-9：兜底重拉前先取消分类防抖任务——100ms 内切源时
        // 旧源的 pickJob 到时再发 loadBrowse(旧源, 分类) 会后发先至、
        // 把首页抢回旧源（源菜单 onClick 里也取消，见下）。
        pickJob?.cancel()
        if (shouldReloadHome(displayApi, Repo.currentSource.value?.api, Repo.remoteVideos.isEmpty(), Repo.remoteLoading.value)) {
            // v1.0.47 P2-1：兜底路径换源也回顶 + 重置批数（以前只重拉，
            // 用户落在新源短列表的底部附近）。
            resetHomeList()
            Repo.displaySource()?.let { Repo.loadBrowse(it) }
        }
    }

    // 分类：源站返回的真实分类。源站的“电视剧”按用户习惯显示为“剧集”，
    // 选中的仍按源站 type_id 拉列表。
    fun displayName(n: String) = if (n == "电视剧" || n == "电视") "剧集" else n
    val cats = Repo.remoteCats
    val curTypeId = Repo.remoteTypeId.value
    val curCat = cats.firstOrNull { it.id == curTypeId }
    val selectedParentId = when {
        curTypeId.isEmpty() -> ""
        curCat == null -> curTypeId
        curCat.parentId == "0" || curCat.parentId.isEmpty() -> curCat.id
        else -> curCat.parentId
    }
    // v1052 part7 P2-02：分类派生用 derivedStateOf 缓存——以前每次重组都
    // 重新 filter 整份分类表；derivedStateOf 只在 Repo.remoteCats 快照变化
    // （或 selectedParentId 变化，见 remember key）时重算。
    val topCats by remember {
        derivedStateOf { Repo.remoteCats.filter { it.parentId == "0" || it.parentId.isEmpty() } }
    }
    val childCats by remember(selectedParentId) {
        derivedStateOf {
            if (selectedParentId.isEmpty()) emptyList()
            else Repo.remoteCats.filter { it.parentId == selectedParentId }
        }
    }
    val selParentName = when {
        curTypeId.isEmpty() -> "全部"
        else -> cats.firstOrNull { it.id == selectedParentId }?.let { displayName(it.name) } ?: "全部"
    }
    // 回退分类（源站分类拉不到时）：本地选中的分类名，默认“全部”
    var fallbackCat by remember { mutableStateOf("全部") }
    fun typeIdFor(catName: String): String {
        if (catName == "全部") return ""
        return cats.firstOrNull { it.name == catName }?.id
            ?: cats.firstOrNull { it.name.contains(catName) }?.id ?: ""
    }
    fun pickCategory(id: String) {
        // v1.0.47 P1-1：换分类用 currentSource（自动切源后的实际列表源），
        // 不再用 displaySource() 重走已死的原源（与 loadNextBrowsePage /
        // prefetchNextBrowsePage 同口径）。
        val src = Repo.currentSource.value ?: Repo.displaySource() ?: return
        resetHomeList()
        pickJob?.cancel()
        pickJob = scope.launch {
            kotlinx.coroutines.delay(100)
            Repo.loadBrowse(src, id, 1)
        }
    }

    // v1.0.47 P1-5：蜘蛛筛选切换也回顶 + 重置显示批数（与换分类一致）——
    // 以前只重拉第 1 页，用户停在新短列表的底部附近。
    fun pickSpiderFilter(key: String, value: String) {
        resetHomeList()
        Repo.setSpiderFilter(key, value)
    }

    // v1.0.43 P1-11：回退分类真正过滤演示数据——源站分类拉不到时
    // curTypeId 恒 ""、selParentName 恒“全部”，演示过滤从不生效；现在
    // 回退分支下用 fallbackCat（用户点的那个回退分类）当过滤名。
    val effectiveParentName = if (cats.isEmpty() && Repo.remoteCatsFallback.value) fallbackCat else selParentName
    // 列表：源站已按 typeId 过滤，不再按分类名二次过滤。
    // v1.0.47 P0-1：首页不再静默回退演示片——remoteError/remoteNotice
    // 全 App 无人渲染时，拉取失败/源无数据也显示演示片、失败原因被吞
    // 掉（见 audit47-home-search.md §P0-1）。新规则（homeListMode，
    // 纯函数可单测）：有远程列表用它；加载中且列表为空只显示骨架；
    // 加载结束仍为空且有错误时显示错误态（文案 + 重试）；v1.0.66 起
    // 一个源都没加也走空态（“还没有视频源”+ 导入引导），演示片不再
    // 在首屏出场。
    // v1052 part7 P2-02：remoteVideos 快照用 derivedStateOf 缓存——以前每次
    // 重组都 toList() 拷一份；derivedStateOf 只在状态列表本身变化时重算。
    val remoteList by remember { derivedStateOf { Repo.remoteVideos.toList() } }
    val homeMode = homeListMode(
        remoteEmpty = remoteList.isEmpty(),
        loading = Repo.remoteLoading.value,
        hasSources = Repo.sources.isNotEmpty(),
        remoteError = Repo.remoteError.value,
    )
    val list = when (homeMode) {
        HomeListMode.REMOTE -> remoteList
        else -> emptyList()
    }
    // v1.0.15 阶段 7：“最近更新”就是源站列表的默认顺序（按更新时间排），
    // 不是另一套热度榜。
    // v1.0.66：首屏不再放演示片——无源时走空态 + 导入引导，不再有“演示数据”标题。
    // v1.0.78 B 组：“最近更新”/分类名标题行已删（FongMi 点播页网格上方
    // 没有标题，当前分类已由分类轨的选中态标出）；shouldShowGridTitle
    // 纯函数保留（单测覆盖），首页不再调用。

    // v1.0.9 上滑提速（整页 LazyColumn 上）：
    // 离底部还剩一屏（9 项）触发显示更多/拉下一页；还剩两屏（18 项）时
    // 先后台预取下一页；debounce 100ms、节流 300ms。
    // v1.0.12 性能 P5：预取提前到还剩两批（36 项，约 4 屏）——以前 18 项
    // （约两屏）才预取，滑得快时预取还没回来就滑到底了；节流 500ms → 300ms。
    var lastFireAt by remember { mutableLongStateOf(0L) }
    var lastVisibleIdx by remember { mutableIntStateOf(-1) }
    var lastPrefetchIdx by remember { mutableIntStateOf(-1) }
    var prevSize by remember { mutableIntStateOf(0) }
    val listSizeState by rememberUpdatedState(list.size)
    fun tryFire() {
        val now = System.currentTimeMillis()
        if (now - lastFireAt < 300) return
        lastFireAt = now
        if (visibleCount < listSizeState) {
            visibleCount += 18
        } else if (Repo.remoteVideos.isNotEmpty()) {
            // v1.0.7：真分页——按源站分页拉下一页，直到源站真没数据；
            // 不设 54/100 之类硬上限，失败不推进页码（见 Repo.loadNextBrowsePage）
            Repo.loadNextBrowsePage()
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: -1) to info.totalItemsCount
        }.distinctUntilChanged().debounce(100).collect { (lastIdx, total) ->
            lastVisibleIdx = lastIdx
            if (lastIdx >= 0 && total > 0 && lastIdx >= total - 9) tryFire()
            if (lastIdx >= 0 && total > 0 && lastIdx >= total - 36 && lastIdx > lastPrefetchIdx) {
                lastPrefetchIdx = lastIdx
                if (Repo.remoteVideos.isNotEmpty()) Repo.prefetchNextBrowsePage()
            }
        }
    }
    // 贴底补触发：新一页进来后用户还停在底边、snapshotFlow 不发新下标时补一次；
    // 列表一多（新一批进来）且用户已不在底边时不补，不形成加载循环。
    LaunchedEffect(list.size) {
        val total = listState.layoutInfo.totalItemsCount
        if (list.size < prevSize) {
            lastPrefetchIdx = -1
        } else if (list.size > prevSize && lastVisibleIdx >= total - 9 && lastVisibleIdx >= 0) {
            tryFire()
        }
        prevSize = list.size
    }

    // v1052 part7 P2-02：分行结果用 remember 缓存——以前每次重组都
    // take + chunked 重算整表；list/visibleCount 内容不变时复用。
    // 注意：remember 不能写在 LazyColumn 的 DSL 块里（不是 @Composable 上下文），提到 LazyColumn 之前。
    val gridRows = remember(list, visibleCount) { list.take(visibleCount).chunked(3) }

    // v1.0.65 回顶部按钮：列表包进 Box 做叠加层；主页内容区已在 Scaffold
    // padding 内（导航占的高度已扣掉），按钮 bottom 16dp 即在胶囊顶上方
    // 一小段距离（与预览 bottom:88px 相对屏幕底等价）；tab 不可见时外层
    // alpha 为 0，按钮随之不可见，不用另处理。
    Box(mod.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        // v1.0.78 B 组：首页顶部搜索栏已删（见上），第一项就是分类行。
        // v1.0.47 P0-1：自动切源提示在列表顶部显示一次（3 秒后自动清掉，见上）。
        if (remoteNotice.isNotEmpty()) {
            item(key = "remote-notice") {
                Text(
                    remoteNotice,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        item(key = "cats") {
            if (cats.isNotEmpty()) {
                // v1.0.43 P2-14：顶部分类走 id（CatChip），显示才用映射名——
                // “电视剧”和“电视”都显示成“剧集”时也不共用 key、不选错。
                // v1052 part4 P1-01：“全部”用 ALL_CATEGORY_ID（非空），不再用 ""——
                // "" 在 SlidingPillBox 里是藏 pill 的哨兵，"" 当 key 时默认态 pill 永不显示。
                CatRow(
                    listOf(CatChip(ALL_CATEGORY_ID, "全部")) + topCats.map { CatChip(it.id, displayName(it.name)) },
                    if (selectedParentId.isEmpty()) ALL_CATEGORY_ID else selectedParentId,
                ) { id -> pickCategory(if (id == ALL_CATEGORY_ID) "" else id) }
                if (childCats.isNotEmpty()) {
                    // v1.0.21：子分类改成第二排小 chip，与主分类 chip 同一套
                    // 语言（选中浅蓝 pill + 深蓝字、未选中灰字），不再是光秃
                    // 秃的灰字行（用户原话“格格不入”）；有子分类才显示，
                    // 没有就不占地方。
                    // v1.0.22：选中 pill 同样改滑动（与主分类行同一套 SlidingPillBox）。
                    SlidingPillBox(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        selectedKey = childCats.firstOrNull { it.id == curTypeId }?.id ?: "",
                        // v1.0.82 玻璃：与主分类轨同一套选中态（强调色实心 pill + 白字）。
                        pillColor = MaterialTheme.colorScheme.primary,
                        pillShape = RoundedCornerShape(50),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            childCats.forEach { c ->
                                val sel = curTypeId == c.id
                                Box(
                                    Modifier.pillRect(c.id)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable { pickCategory(c.id) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        c.name,
                                        fontSize = 13.sp,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                        color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                                    )
                                }
                            }
                        }
                    }
                }
                // v1.0.27：drpy 分类筛选——按源返回的 filters 定义出筛选项
                // （类型/年份/地区等），不写死筛选项，全以源返回的为准；
                // 没有 filters 的源不显示筛选区。选后拼 extend 重新拉
                // 第 1 页（Repo.setSpiderFilter）。chip 与子分类同一套
                // 语言（v1.0.82 玻璃 chip：选中强调色实心 + 白字、未选中弱玻璃）。
                SpiderJson.filtersForType(Repo.spiderFilterGroups.value, curTypeId).forEach { group ->
                    val selected = Repo.spiderExtend.value[group.key] ?: ""
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            .padding(top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            // v1.0.80：筛选标签只改显示（class/lang/area/year/
                            // extend_sort → 类型/语言/地区/年份/排序），底层
                            // 筛选键 group.key 不动（extend 照旧拼它）。
                            filterGroupDisplayName(group.key, group.name), fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                            modifier = Modifier.padding(end = 4.dp),
                        )
                        // “全部”：源没给空值选项时补一个（选它 = extend 值 ""）。
                        val options = if (group.values.any { it.second.isEmpty() }) group.values
                        else listOf("全部" to "") + group.values
                        options.forEach { (label, value) ->
                            val sel = selected == value
                            FongMiChip(label, selected = sel, fontSize = 13.sp) { pickSpiderFilter(group.key, value) }
                        }
                    }
                }
            } else if (Repo.displaySource()?.type == "网站" || Repo.displaySource()?.type == "爬虫") {
                // v1.0.11：网站型源没有分类接口（remoteCats 永远是空的），
                // 以前这里一直显示“正在拉取该源分类…”卡住。现在明说没有分类、
                // 直接显示首页影片列表，不留假的加载提示。
                Text(
                    "该站没有分类接口，直接显示首页影片列表",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else if (Repo.remoteCatsFallback.value) {
                // 分类拉不到才回退默认分类，并明确标注不是该源的真实分类
                Text(
                    "⚠ 该源分类拉取失败，显示默认分类（非该源真实分类）",
                    color = LocalAppColors.current.warning, fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                // v1052 part4 P1-01：回退分类补上“全部”这一项——以前 LIB_CATS 里根本
                // 没有“全部”，fallbackCat 默认“全部”时 rects 里永远没有这个 key，
                // pill 同样永不出现。
                CatRow(listOf(CatChip("全部", "全部")) + LIB_CATS.map { CatChip(it, it) }, fallbackCat) {
                    fallbackCat = it
                    pickCategory(typeIdFor(it))
                }
            }
            // v1.0.70：分类加载中该位置什么都不显示（不要“正在拉取该源分类…”
            // 这行字），分类到了直接出分类行；上面两条状态提示不动。
        }
        // v1.0.78 B 组：“最近更新”/分类名标题行已删（FongMi 点播页网格
        // 上方没有标题，当前分类已由分类轨的选中态标出）；shouldShowGridTitle
        // 随之不再被首页调用（纯函数保留，单测覆盖）。
        if (Repo.remoteLoading.value && remoteList.isEmpty()) {
            // v1.0.12 性能 P9：首屏加载时不再只有一行“正在拉取影片…”
            // 的转圈——先出 6 张海报占位（骨架），列表一到就替换，
            // 用户看到的是“内容正在长出来”，不是白屏等。
            item(key = "skeleton") {
                Column {
                    repeat(2) {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            repeat(3) {
                                // v1.0.22：骨架与新卡片同形——2:3 满幅 + 12dp 圆角
                                // （v1.0.78 B 组：与 PosterCard 同款 12dp）。
                                // v1.0.82 玻璃：弱玻璃底 + 细描边，不用 surfaceVariant 实底。
                                Box(
                                    Modifier.weight(1f).aspectRatio(2f / 3f)
                                        .glassWeakSurface(RoundedCornerShape(12.dp))
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("正在拉取影片…", fontSize = 13.sp)
                    }
                }
            }
        } else if (homeMode == HomeListMode.ERROR) {
            // v1.0.47 P0-1：加载结束仍为空且有错误时显示错误态（文案 +
            // 重试），不再回退演示片。
            item(key = "home-error") {
                Column(
                    Modifier.fillMaxWidth().padding(top = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        Repo.remoteError.value,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    )
                    Spacer(Modifier.height(12.dp))
                    // v1.0.69 审计：重试保留当前分类——旧代码 loadBrowse(it)
                    // 默认 typeId=""，在某分类里加载失败点重试会跳回默认
                    // 视图；重试应重拉当前分类（remoteTypeId）。
                    TextButton(onClick = { Repo.displaySource()?.let { Repo.loadBrowse(it, Repo.remoteTypeId.value, 1) } }) {
                        Text("重试", fontSize = 14.sp)
                    }
                }
            }
        } else if (list.isEmpty()) {
            item(key = "empty") {
                if (Repo.sources.isEmpty()) {
                    // v1.0.66：无源空态——不再放演示片（20 部无海报假影片看着像
                    // 加载失败）。一句提醒 + 显眼的导入按钮；不要彩色渐变占位。
                    Column(
                        Modifier.fillMaxWidth().padding(top = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("还没有视频源", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "导入配置或添加视频源后，这里会显示影片",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                        )
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = onOpenSources) {
                            Text("导入配置 / 添加视频源", fontSize = 14.sp)
                        }
                    }
                } else {
                    // v1.0.69：干净空态——只给短提示一行 + 重试按钮，不再印
                    // 取数诊断全文（v1.0.66 把 fetchInfo 全印出来的空态太丑；
                    // 完整诊断仍在源的“测试”文案里，见 SettingsScreens
                    // .testSourceOnce）。v1.0.66 加这个空态的本意是“不再空白
                    // 网格”，干净空态仍保留，不退回空白。
                    val src = Repo.displaySource()
                    Column(
                        Modifier.fillMaxWidth().padding(top = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            if (src?.type == "爬虫") "该分类没有拉到内容" else "没有找到相关影片",
                            fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(12.dp))
                        // v1.0.69 审计：同上，重试保留当前分类，不跳回默认视图。
                        TextButton(onClick = { Repo.displaySource()?.let { Repo.loadBrowse(it, Repo.remoteTypeId.value, 1) } }) {
                            Text("重试", fontSize = 14.sp)
                        }
                    }
                }
            }
        } else {
            // v1052 part7 P2-02：分行结果在 LazyColumn 之前 remember 缓存
            //（remember 不能写在 LazyColumn 的 DSL 块里，不是 @Composable 上下文）。
            // v1.0.43 P1-9：行 key 加下标后缀（与直播页 LivePlaylist.liveItemKey
            // 同款）——源站分页重叠/重复 id 时只用首项 id 会抛 duplicate key 闪退。
            itemsIndexed(gridRows, key = { index, row -> "${row.first().id}#$index" }) { _, row3 ->
                PosterRow(row3, onOpen)
            }
            // v1.0.9 底部脚：正在拉下一页显示“正在加载更多…”；
            // 真没更多才显示“已全部加载”，不再滑到底一片空白。
            val loadingMore = Repo.remoteLoadingMore.value
            val hasMore = visibleCount < list.size || Repo.hasMoreBrowsePages()
            if (loadingMore || !hasMore) {
                item(key = "footer") {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (loadingMore) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("正在加载更多…", fontSize = 13.sp)
                        } else {
                            Text(
                                "已全部加载 · 共 ${list.size} 部",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                            )
                        }
                    }
                }
            }
        }
    }
        // v1.0.78 B 组：链接 FAB（FongMi fragment_vod.xml link：圆形、
        // 边距 16dp、底 colorSecondaryContainer、图标 colorOnSecondaryContainer；
        // 图标 pathData 照抄 mobile drawable ic_fab_link，GPL-3.0）。
        // 显隐与回顶部按钮互斥（FongMi VodFragment：滚下去出 top、link 藏；
        // 回顶出 link、top 藏），共用 shouldShowBackToTop 判定。
        // 点开粘贴链接弹窗（标题“播放”、输入框为空不预填剪贴板、
        // 确认即播；咱们的解析入口在 MainActivity.openParseUrl，这里按
        // 同款构造临时 Video + onOpen 进详情——onOpen 签名没有 autoPlay，
        // 落到详情页后由用户点中央播放键开播，与 FongMi 点链接直接播有差，
        // 见汇报）。
        val showLinkFab by remember {
            derivedStateOf {
                !shouldShowBackToTop(
                    listState.firstVisibleItemIndex,
                    listState.firstVisibleItemScrollOffset,
                    listState.layoutInfo.viewportSize.height,
                )
            }
        }
        if (showLinkFab) {
            // v1.0.82 玻璃：链接 FAB 改玻璃圆 + 强调色图标（预览 .fab），
            // 阴影 0；回顶部火箭钮不动（用户选的实心蓝火箭，见 BackToTopButton）。
            FloatingActionButton(
                onClick = {
                    // v1.0.100：弹窗打开不自动填充剪贴板（用户截图：
                    // 剪贴板里的文案被预填显示，不要）——输入框为空，
                    // 只留占位提示，用户自己粘贴才显示。
                    linkInput = ""
                    showLinkDialog = true
                },
                containerColor = LocalGlass.current.card,
                contentColor = MaterialTheme.colorScheme.primary,
                elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = FongMiFabMargin, bottom = FongMiFabMargin),
            ) {
                Icon(FongMiLinkIcon, "链接", modifier = Modifier.size(24.dp))
            }
        }
        BackToTopButton(
            listState = listState,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp),
        )
    }
    // v1.0.78 B 组：粘贴链接弹窗（FongMi LinkDialog 对齐，见上）。
    // v1.0.80：框做小一点、紧凑一点——“粘贴”按钮去掉，只留取消和确定；
    // 粘贴走输入框长按/键盘（系统输入框自带粘贴），输入框与粘贴链接
    // 播放流程不动。
    if (showLinkDialog) {
        GlassAlertDialog(
            onDismissRequest = { showLinkDialog = false },
            title = { Text("播放", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
            text = {
                TextField(
                    value = linkInput,
                    onValueChange = { linkInput = it },
                    placeholder = { Text("粘贴视频链接…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { confirmLink() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { confirmLink() }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showLinkDialog = false }) { Text("取消") }
            },
        )
    }
}

/** 三列网格里的一行：3 张海报卡，不满 3 张用空白占位补齐 */
@Composable
fun PosterRow(
    row: List<Video>,
    onOpen: (String) -> Unit,
    mergedCountFor: (Video) -> Int = { 0 },
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        row.forEach { v ->
            Box(Modifier.weight(1f)) { PosterCard(v, onClick = { onOpen(v.id) }, mergedCount = mergedCountFor(v)) }
        }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

/**
 * v1.0.12 直播页（替代 v1.0.11 的“发现”/片库——用户原话：“把片库改成直播吧”）：
 * - 首页保持 v1.0.11：搜索 + 源站真实分类 + 三列网格 + 上滑无限分页，
 *   目录浏览全在首页；片库不再另起一页（两页重合的问题就此消失）。
 * - 直播页显示已导入 TVBox JSON 里的 lives 数据：Repo.loadLivePlaylists
 *   把播放列表地址（.m3u/.txt）拉下来解析成真频道（见 Spider.kt 的
 *   LivePlaylist），group/channels 形态的直接用。
 * - 分组横滑切换；频道行显示格式标签（m3u8/flv/mp4）；点频道进直播播放；
 *   FLV 走 Exo 直播内核（v1.0.31），和 m3u8/mp4 一样直接进播放页。
 * - 没导入过带直播的配置时不留空白死页：写清去哪导入 + 给入口。
 * - 滚动位置 + 选中分组存在 ScrollMemory（App 级），切 tab 回来不丢。
 */
// v1.0.43 P1-10：三处 scrollToItem(0) 的安全版——列表为空/已被撤掉时
// scrollToItem(0) 会抛越界（协程内未捕获即闪退）；先判 totalItemsCount
// 再调，仍抛就吞掉（回顶是幂等操作，失败了也只是不回顶）。
internal suspend fun LazyListState.scrollToTopSafe() {
    try {
        if (layoutInfo.totalItemsCount > 0) scrollToItem(0)
    } catch (_: Exception) {
    }
}

// v1.0.65 回顶部按钮：scrollToTopSafe 的安全模式 + 平滑滚动——先判
// totalItemsCount > 0 再调 animateScrollToItem(0)，异常吞掉（回顶是
// 幂等操作，失败了也只是不回顶）。主页/搜索页的 BackToTopButton 共用。
internal suspend fun LazyListState.scrollToTopSmooth() {
    try {
        if (layoutInfo.totalItemsCount > 0) animateScrollToItem(0)
    } catch (_: Exception) {
    }
}

// v1.0.43 跨组契约：直播 id 双形态比对——W1 已把 live id 改成
// "live:<stableHash16(url)>"（Store.liveVideo）；hashCode 分支只作防御
// （旧进程残留的播放页 id / 旧 tempVideos 形态），新形态命中即返回。
internal fun liveIdMatchesChannel(ch: LivePlaylist.LiveChannel, id: String): Boolean =
    id == stableLiveVideoId(ch.url) || id == "live:${ch.url.hashCode()}"

// v1.0.43 P2-2：EPG 按频道查节目单的 key——以前以 ch.url 为 key，同 URL
// 不同名的频道会共享同一份节目单；改成组名+频道名。
internal fun epgChannelKey(ch: LivePlaylist.LiveChannel): String = "${ch.group}\u0001${ch.name}"

/** EPG 节目时间：epoch 毫秒 → HH:mm（只显示时分，不显示日期） */
// v1.0.43 P2-2：SimpleDateFormat 提为单例复用——以前每次 fmtClock 都 new
// 一个，每分钟 ticker 重算全量 EPG 时每行都新建；SimpleDateFormat 非线程
// 安全，调用处加 synchronized（本 App 只在主线程调，测试线程也安全）。
private val fmtClockFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
fun fmtClock(ms: Long): String {
    return try {
        synchronized(fmtClockFormat) { fmtClockFormat.format(java.util.Date(ms)) }
    } catch (_: Exception) {
        ""
    }
}

@Composable
fun LiveScreen(
    mod: Modifier,
    // v1.0.48 修 1：第二个参数是小窗当时正在播的 PlayTarget（有则 url/
    // headers 用它的，没有则回退用频道自身的；频道 id 仍按第一个参数算）——
    // tryNextLiveSameName 换台后 inlineChannel 还是旧频道，旧签名单传频道
    // 会让全屏按旧地址建 key、失配新建引擎真重缓冲（见 NOTES §41 真因 1）。
    onOpenChannel: (LivePlaylist.LiveChannel, PlayTarget?) -> Unit,
    // v1.0.43 P2-2：直播 tab 是否可见（MainActivity 传 screen == Screen.Live）——
    // 三个 tab 常驻组合，EPG ticker 与拉取只在可见时运行，不可见时不耗电。
    visible: Boolean = true,
) {
    var group by ScrollMemory.liveGroup
    val listState = ScrollMemory.liveListState
    val scope = rememberCoroutineScope()
    // v1.0.23：直播页单独的“导入直播源”入口（有源没源都能找到；不往
    // 添加视频源页再加第 5 个 tab——那 4 个 tab 已经等宽排满了）。
    var showLiveImport by remember { mutableStateOf(false) }
    // v1.0.45：直播小窗——点频道卡即在小窗里换台播放（不跳页）；null = 还没
    // 点过频道，小窗不显示（页面与以前一样）。inlineLineIdx 是当前频道在
    // 同名地址列表里的下标（“线路 x/y”与换线路 pill 用）。
    var inlineChannel by remember { mutableStateOf<LivePlaylist.LiveChannel?>(null) }
    var inlineLineIdx by remember { mutableIntStateOf(0) }
    // v1.0.48：内嵌播放武装——回 tab 是否自动挂载播放器。点频道卡/
    // “继续观看”卡/小窗播放按钮（playInline/播放按钮）、全屏返回
    // （LiveRestore 消费）时置真；切走 tab 时清掉（见下面 visible effect），
    // 回来只显示占位 + 播放按钮，不自动播。

    var inlinePlayArmed by remember { mutableStateOf(false) }

    // v1.0.45：小窗里播指定频道（点频道卡 / 继续观看卡 / 上下切台都走这里，
    // 不跳页；“继续观看”照旧记下来）。同名多地址时按下发的顺序定线路下标。
    fun playInline(ch: LivePlaylist.LiveChannel) {
        // v1052 part4 D-6：Repo.liveNotice 已删（表 D-6 另一半；直播片区已删
        // Store.kt 里的状态定义），这里的清零行同步删掉，否则全仓编译失败。
        Repo.saveLastLiveChannel(ch)
        inlineChannel = ch
        // v1.0.48：明确点了频道才武装（自动续播的意图只由用户点按给）。
        inlinePlayArmed = true
        inlineLineIdx = sameNameLineIndex(
            Repo.liveChannels.filter { it.name == ch.name }.map { it.url },
            ch.url,
        )
    }

    // v1.0.45：小窗里上下切台——在全部频道里按顺序切（与整页播放器的
    // onPrev/NextChannel 同口径），切完留在小窗里，不跳页。
    fun stepInlineChannel(delta: Int) {
        val cur = inlineChannel ?: return
        val idx = Repo.liveChannelIndex(cur.url)
        if (idx < 0 || Repo.liveChannels.isEmpty()) return
        val next = Repo.liveChannels[(idx + delta + Repo.liveChannels.size) % Repo.liveChannels.size]
        playInline(next)
    }

    // v1.0.85：进直播页不自动刷新——频道从落盘缓存显示（init 读回）；
    // 只有缓存为空（第一次添加/升级后第一次）才自动拉一次，之后
    // 用户点“刷新”才刷（force+probe）。
    LaunchedEffect(Unit) {
        if (Repo.liveChannels.isEmpty() && Repo.liveGroups.isNotEmpty()) {
            Repo.loadLivePlaylists()
        }
    }

    // v1.0.15 阶段 7：EPG——按频道名匹配当前/下一个节目（见 Epg.kt）。
    // 地址只从配置里来（频道 epg 字段 + M3U 文件头的 x-tvg-url），
    // 没有地址的频道不显示节目单，不编造。数据 1 小时缓存（EpgCache），
    // 拉不到也不报错、不挡频道列表。
    var epgByChannel by remember { mutableStateOf<Map<String, Pair<EpgProgramme?, EpgProgramme?>>>(emptyMap()) }
    // v1.0.29 P1：EPG“当前节目”每 60 秒重算一次——只重算、不重拉。
    // 拉取只在分组/频道变化时做一次（下面那个 effect），原始数据存
    // epgFetched；ticker 只驱动重算（重算不重拉、不读磁盘、不解析 XML）。
    var epgFetched by remember { mutableStateOf<List<Pair<List<EpgChannel>, List<EpgProgramme>>>>(emptyList()) }
    var epgTick by remember { mutableStateOf(0) }
    // v1.0.43 P2-2：ticker 只在直播 tab 可见时运行——以前 LaunchedEffect(Unit)
    // 在应用启动时就跑，每 60 秒触发整页重组（哪怕一次都没打开过直播页）。
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(60_000)
            epgTick++
        }
    }
    // v1.0.46：全屏里换过台再回来——MainActivity 的 onPrev/NextChannel
    // 把新频道地址写进 LiveRestore；直播页可见时消费它，小窗切到新台。
    // 没换过台时 restore 为空、什么都不做，小窗按原频道复用共享引擎。
    // v1.0.48：手动续播——切走 tab（visible 变假）时撤掉内嵌播放武装，
    // 回来不再自动挂载播放器（回 tab 一次就重建解码器 + 重拉一路直播流，
    // 只是想看一眼频道列表也要付这笔开销）；小窗留占位 + 播放按钮，
    // 点一下才播。武装只由三处恢复：点频道卡/“继续观看”卡/播放按钮
    // （playInline/播放按钮）、全屏返回（LiveRestore 消费，见下）、
    // 画中画展开（播放器本来就没卸载，武装一直在，不走这里）。
    LaunchedEffect(visible) {
        if (!visible) {
            inlinePlayArmed = false
            return@LaunchedEffect
        }
        val restoredUrl = SharedEngineHolder.takeLiveRestore() ?: return@LaunchedEffect
        // 全屏返回自动续播——消费到 LiveRestore 即武装（即使是同一频道：
        // playInline 只在换台时调，但挂载本身也要武装）。
        inlinePlayArmed = true
        val ch = Repo.liveChannels.firstOrNull { it.url == restoredUrl } ?: return@LaunchedEffect
        if (inlineChannel?.url != restoredUrl) playInline(ch)
    }
    // v1.0.43 P2-2：EPG 拉取只在可见时运行；effect key 改成组名/频道列表
    // 内容摘要（以前只看两个 size，总数不变但内容换了时不重拉，节目单停
    // 在旧分组上）。toList() 快照按内容比较，内容不变不重启。
    // v1052 part7 P2-02：内容快照用 derivedStateOf 缓存——以前每次重组都
    // toList() 拷两份全表；derivedStateOf 只在状态列表本身变化时重算。
    val liveGroupsSnap by remember { derivedStateOf { Repo.liveGroups.toList() } }
    val liveChannelsSnap by remember { derivedStateOf { Repo.liveChannels.toList() } }
    // v1052 part7 P2-09：EPG 拉取 effect 的 key 改成 EPG 地址集合本身——以前
    // 是频道列表内容快照，验活每剔除一个频道就重启整轮拉取与重算；地址集合
    // 不变时不重启。liveEpgUrls() 本身读磁盘文件，同样进 derivedStateOf，
    // 只在 liveGroups 变化时重算。
    val epgUrls by remember { derivedStateOf { Repo.liveEpgUrls() } }
    LaunchedEffect(visible, epgUrls) {
        if (!visible) return@LaunchedEffect
        val urls = epgUrls
        if (urls.isEmpty()) {
            epgFetched = emptyList()
            return@LaunchedEffect
        }
        // v1.0.33：8 路并行拉取（信号量限流）——原来顺序逐个拉，EPG
        // 地址一多（x-tvg-url 展开后每个频道一个地址）要等几十秒才
        // 全出；并行后各地址同时拉、结果按原顺序拼（awaitAll 保序），
        // 单个地址的拉取与缓存（EpgCache，1 小时）逻辑不动。
        val fetched = kotlinx.coroutines.coroutineScope {
            val sem = kotlinx.coroutines.sync.Semaphore(8)
            urls.map { url ->
                async {
                    sem.withPermit { EpgCache.get(url) }
                }
            }.awaitAll().filterNotNull()
        }
        epgFetched = fetched
    }
    // v1052 part7 P1-02：EPG 预索引——epgFetched 变化时建一次（频道 id 索引 +
    // 节目按频道分组排序），60 秒 ticker 只查索引取当前/下个，不再每频道
    // 全量扫节目单与频道表；索引随 EPG 数据更新而重建。
    val epgIndex = remember(epgFetched) {
        epgFetched.map { (channels, programmes) -> Epg.indexEpgPart(channels, programmes) }
    }
    LaunchedEffect(epgIndex, epgTick) {
        if (epgIndex.isEmpty()) {
            epgByChannel = emptyMap()
            return@LaunchedEffect
        }
        val now = System.currentTimeMillis()
        val map = mutableMapOf<String, Pair<EpgProgramme?, EpgProgramme?>>()
        Repo.liveChannels.forEach { ch ->
            for (part in epgIndex) {
                // v1.0.27：M3U 频道优先按 tvg-id 匹配 EPG，tvg-id 为空
                // 或对不上再回退按频道名；TXT 频道没有 tvg-id，仍按名。
                val id = part.channels.idFor(ch.name, ch.tvgId) ?: continue
                // v1.0.43 P2-2：key 改成组名+频道名（epgChannelKey），同 URL
                // 不同名的频道不再共享同一份节目单。
                map[epgChannelKey(ch)] = Epg.nowAndNext(part.programmesByChannel, id, now)
                break
            }
        }
        epgByChannel = map
    }

    // v1.0.48：画中画时小窗只留视频——外层 padding 归零（播放器全窗铺满），
    // 标题行/状态行/继续观看卡/分组频道列表在下面用 !inPip / return@Column
    // 截断（见各处注释）；导航胶囊在 MainActivity 的 showNav 里另行截断。
    val inPip = PipController.isInPip
    // v1052 part4 P1-03：横屏时外层改可滚动 + 小窗与两栏区固定高——以前外层是
    // 不可滚动的 Column，16:9 小窗高恒超横屏视口，两栏 Row(fillMaxSize) 被压
    // 成 0 高、频道列表消失且无任何办法翻到；竖屏与画中画保持原样。
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Column(
        if (inPip) mod.fillMaxSize()
        else if (isLandscape) mod.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp).verticalScroll(rememberScrollState())
        else mod.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        if (!inPip) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("直播", fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(
                "导入直播源",
                color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { showLiveImport = true }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
            if (Repo.liveGroups.isNotEmpty()) {
                Text(
                    if (Repo.liveLoading.value) "刷新中…" else "刷新",
                    color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(enabled = !Repo.liveLoading.value) {
                        // v1.0.48：手动验活——只有点“刷新”才验（probe=true）；
                        // 平时进页不验（loadLivePlaylists 默认 probe=false）。
                        Repo.loadLivePlaylists(force = true, probe = true)
                    }.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
        }
        if (Repo.liveGroups.isEmpty()) {
            // v1.0.27：空态只留一句话短提示，导入入口只剩标题栏“导入直播源”
            Column(Modifier.padding(top = 32.dp)) {
                Text(
                    "还没有直播源。",
                    fontSize = 14.sp, lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                )
            }
            return@Column
        }
        // v1.0.43 P0-7：直播“继续观看”卡渲染前校验频道仍在当前直播分组里——
        // 删组删频道后它不再出现；不在则不渲染并清掉 last_live_channel。
        // 只在“有分组且频道已拉到、或根本没有分组且不在拉取中”时才清——
        // 刚进页频道还没拉回来时不误清（lastLiveChannelSurvives 按 url
        // 查 liveGroups，与 W1 在 removeLiveGroups 里的同步清理同款口径）。
        // 注意：过期清理走 Repo.clearLastLiveChannel()（内存 + prefs
        // 一起清），只清内存值重启后旧值会从 prefs 读回。
        val lastLive = Repo.lastLiveChannelParsed()
        val lastLiveSurvives = lastLiveChannelSurvives(lastLive, Repo.liveGroups.toList())
        // v1.0.47 P2-5：effect key 改成 liveGroups 内容快照（与 EPG 拉取
        // effect 同款）——以前只 key size，分组内容换了但总数不变时不重跑，
        // 过期的 last_live_channel 残留在 prefs 里。
        LaunchedEffect(lastLive, liveGroupsSnap, Repo.liveChannels.size, Repo.liveLoading.value) {
            if (lastLive == null || lastLiveSurvives) return@LaunchedEffect
            if (Repo.liveGroups.isEmpty() && !Repo.liveLoading.value) {
                Repo.clearLastLiveChannel()
            } else if (Repo.liveChannels.isNotEmpty()) {
                Repo.clearLastLiveChannel()
            }
        }
        // v1.0.45：直播小窗——顶部 16:9 竖屏播放器（原来直播页没有预览窗，
        // 新加在分组/频道列表上方）；复用同一个 PlayerScreen（embedded=true，
        // 直播模式：断流重试、换台、EPG 照旧）。点频道卡即在小窗里换台播放，
        // 点线路 pill 换线路；全屏按钮进现有整页 PlayerScreen。tab 不可见时
        // 不组合播放器（与 EPG ticker 的可见门同款，不耗电）。
        // v1.0.48：回 tab 不再自动续播（旧注释“回 tab 后自动续播”作废）——
        // 未武装时小窗只留占位 + 播放按钮，点一下才挂载播放器。
        val inlineCh = inlineChannel
        // v1.0.48：挂载判定一次算好（纯函数，见 shouldMountInlinePlayer）——
        // 有频道 + 可见 + 已武装才挂载播放器；普通回 tab 未武装时只显示占位。
        val mountInlinePlayer = shouldMountInlinePlayer(inlineCh != null, visible, inlinePlayArmed)
        if (inlineCh != null && visible) {
            val inlineVideo = remember(inlineCh.url) { Repo.liveVideo(inlineCh) }
            // v1052 part7 P2-02：同名地址列表用 derivedStateOf 缓存——以前每次
            // 重组都 filter + map 全表；频道名变化时 remember key 重建派生态。
            val sameNameUrls by remember(inlineCh.name) {
                derivedStateOf { Repo.liveChannels.filter { it.name == inlineCh.name }.map { it.url } }
            }
            val lineCount = sameNameUrls.size.coerceAtLeast(1)
            val lineIdx = inlineLineIdx.coerceIn(0, lineCount - 1)
            // v1.0.46：小窗内“线路”小图标与下方“换线路”pill 共用同一条
            // 换线路逻辑（轮换同名地址列表）；PlayerScreen 只在多条同名
            // 地址时才拿到它（onNextLine 非空时才画线路钮）。
            val cycleInlineLine: () -> Unit = {
                val nextIdx = cycleLineIndex(lineIdx, lineCount)
                val next = Repo.liveChannels.firstOrNull { it.name == inlineCh.name && it.url == sameNameUrls[nextIdx] }
                if (next != null) playInline(next)
            }
            Box(
                // v1.0.48：画中画时全窗铺满（不要 16:9 框 + 圆角，窗口本身
                // 就是视频比例）；平时保持 16:9 圆角小窗。
                // v1052 part4 P1-03：横屏时小窗固定 200dp 高——16:9 按横屏宽算
                // 出的高恒超横屏视口，是频道列表被压成 0 高的头号原因。
                if (inPip) Modifier.fillMaxSize().background(Color.Black)
                else if (isLandscape) Modifier.fillMaxWidth().height(200.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black)
                else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black),
            ) {
                // v1.0.48：手动续播——武装时才挂载播放器；未武装（普通回 tab）
                // 只显示占位 + 居中播放按钮，点一下才开始播（频道名/线路/
                // 当前节目在下方状态行照旧显示）。
                if (mountInlinePlayer) {
                    key(inlineCh.url) {
                        PlayerScreen(
                            Modifier.fillMaxSize(),
                            inlineVideo, 1, 0L, inlineCh.url,
                            initialHeaders = inlineCh.headers,
                            isLive = true,
                            liveName = inlineCh.name,
                            liveGroup = inlineCh.group,
                            embedded = true,
                            onRequestFullscreen = { target, _, _ -> onOpenChannel(inlineCh, target) },
                            onBack = {},
                            onEpChange = { _, _ -> },
                            onPrevChannel = { stepInlineChannel(-1) },
                            onNextChannel = { stepInlineChannel(1) },
                            onNextLine = if (lineCount > 1) cycleInlineLine else null,
                            originalVideoId = inlineVideo.id,
                        )
                    }
                } else {
                    IconButton(
                        onClick = { inlinePlayArmed = true },
                        modifier = Modifier.align(Alignment.Center).size(64.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, "播放", tint = Color.White, modifier = Modifier.size(48.dp))
                    }
                }
            }
            // 小窗下方状态行：“直播中 · 频道名 · 线路 x/y”+ 当前节目（EPG 照旧，
            // 只显示、不编造）+ 换线路 pill（同名多地址时才显示）。
            // v1.0.48：画中画时不画（小窗只留视频；播放器已是全窗，状态行
            // 本来就在折叠线下，这里显式截断、不留歧义）。
            if (!inPip) {
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        liveStatusLine(inlineCh.name, lineIdx, lineCount),
                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    )
                    val (curProg, _) = epgByChannel[epgChannelKey(inlineCh)] ?: (null to null)
                    if (curProg != null) {
                        Text(
                            "${fmtClock(curProg.startMs)}–${fmtClock(curProg.stopMs)} ${curProg.title}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                if (lineCount > 1) {
                    Text(
                        "换线路",
                        color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { cycleInlineLine() }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            }
        }
        // v1.0.48：画中画时小窗只留视频——上面只剩播放器（全窗），这里直接
        // 截断，继续观看卡/分组频道列表/验活进度一律不画。
        if (inPip) return@Column
        if (lastLive != null && lastLiveSurvives) {
            Row(
                Modifier.fillMaxWidth()
                    // v1.0.82 玻璃：继续观看卡圆角改 GlassCardRadius（20dp），
                    // 不再是 28dp（启动页 logo 卡才是 28dp，见预览 .logo-card）。
                    .glassSurface(RoundedCornerShape(GlassCardRadius))
                    .clickable { playInline(lastLive) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // v1.0.45：继续观看卡也进小窗播（与点频道卡一致，不跳页）；
                // 全屏仍走小窗里的全屏按钮。
                Text("继续观看", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${lastLive.name} · ${lastLive.group}", fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                Text("›", color = MaterialTheme.colorScheme.primary, fontSize = 18.sp)
                // v1.0.43 P0-7：卡片加关闭按钮（内存 + prefs 一起清，
                // 不再每次进直播页都冒出来）。
                IconButton(
                    onClick = { Repo.clearLastLiveChannel() },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(Icons.Filled.Close, "关闭继续观看", tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        // v1.0.15 阶段 7：左分组右频道两栏（分组多的时候横滑 chips 找起来
        // 费劲，左栏固定列出分组、右栏只显示该组频道）。
        val groups = Repo.liveGroupNames.toList()
        val allGroups = listOf("全部") + groups
        val selGroup = if (group == "全部" || groups.contains(group)) group else "全部"
        // v1.0.47 P2-6：选中分组被删后 selGroup 派生回“全部”，同步把
        // ScrollMemory.liveGroup 也写回“全部”，否则残留的已删组名在重导
        // 同名分组时会自动复选它；只在回退时写一次，不形成循环。
        LaunchedEffect(selGroup) {
            if (group != selGroup && selGroup == "全部") group = "全部"
        }
        // v1.0.39：直播页不再显示任何拉取错误——失败的分组、失败计数、
        // “已隐藏不可播频道”、红色 liveNotice 一律不渲染（数据仍记在
        // Store.liveGroupErrors / logcat 里，排障看得到；失败的组只是
        // 不出现在列表里，重新导入可再拉）。只显示成功拉到的频道与分组。
        if (!Repo.liveLoading.value && Repo.liveChannels.isNotEmpty()) {
            val summary = Repo.summarizeLiveFetch(
                Repo.liveChannels.size,
                Repo.liveGroupNames.toList(),
            )
            Text(
                "共 ${summary.channelCount} 个频道 · ${summary.groupCount} 个分组",
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f), fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        // v1.0.27：后台验活进度——导入后/打开页验活在后台慢慢做，列表先
        // 显示，进度这里实时报（“正在验活 120/340…”），不堵导入。
        if (Repo.liveProbeProgress.value.isNotEmpty()) {
            Text(
                Repo.liveProbeProgress.value,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f), fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (Repo.liveLoading.value && Repo.liveChannels.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 16.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("正在拉取直播频道…", fontSize = 13.sp)
            }
        }
        // v1052 part7 P2-02：频道过滤用 derivedStateOf 缓存——以前每次重组都
        // toList + filter 全表；选中分组变化时 remember key 重建派生态。
        val channels by remember(selGroup) {
            derivedStateOf {
                Repo.liveChannels.toList().filter { selGroup == "全部" || it.group == selGroup }
            }
        }
        // v1.0.29 P1：侧栏常驻——以前选到空分组时整个两栏都不渲染（只剩一行
        // 空提示），侧栏消失就切不回别的分组。空分组只在右栏显示提示。
        // v1052 part4 P1-03：横屏时两栏区固定 360dp 高（外层已可滚动），不再
        // 用 fillMaxSize 抢剩余空间——横屏剩余空间为 0 时它就是被压扁的那一个。
        Row(if (isLandscape) Modifier.fillMaxWidth().height(360.dp) else Modifier.fillMaxSize()) {
                // 左栏：分组（竖排，点一个换一组；当前组高亮）
                Column(
                    Modifier.width(104.dp).fillMaxHeight()
                        .verticalScroll(rememberScrollState())
                        .padding(end = 8.dp),
                ) {
                    allGroups.forEach { g ->
                        val sel = g == selGroup
                        Box(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (sel) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .clickable {
                                    group = g
                                    // v1.0.43 P1-10：回顶包保护（空分组时 LazyColumn 已撤掉，scrollToItem(0) 会越界闪退）。
                                    scope.launch { listState.scrollToTopSafe() }
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                g, fontSize = 14.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                color = if (sel) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onBackground,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                // 右栏：该组频道（带 EPG 当前/下一个节目）；空分组显示提示。
                if (channels.isEmpty() && !Repo.liveLoading.value) {
                    Text(
                        "这个分组下没有频道。",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                        modifier = Modifier.padding(top = 24.dp),
                    )
                } else {
                    LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxHeight()) {
                    // v1.0.27 闪退修：key 不能只用 url——同一地址常以不同名字
                    // 出现两次（如 CCTV-1 / 央视 1 同流），重复 key 会在组成
                    // 时抛 IllegalArgumentException 直接闪退；下标后缀保证唯一
                    // （见 LivePlaylist.liveItemKey）。
                    itemsIndexed(channels, key = { index, ch -> LivePlaylist.liveItemKey(ch, index) }) { _, ch ->
                        val format = LivePlaylist.formatOf(ch.url)
                        Column {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        // v1.0.26：FLV 不再拦——Exo 直播内核
                                        // 能播 FLV，和 m3u8/mp4 一样直接进播放页；
                                        // 播不了的由播放页按三类失败写清（兜底切内核、
                                        // 同名重试），不在列表页先判死刑。
                                        // v1.0.45：点频道卡在小窗里换台播放，不跳页
                                        //（全屏走小窗里的全屏按钮）。
                                        playInline(ch)
                                    }
                                    .padding(vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        ch.name, fontSize = 16.sp,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    // v1.0.15 阶段 7：EPG——当前节目 + 接下来；没有节目
                                    // 单的频道不显示这行，不编造。
                                    val (cur, next) = epgByChannel[epgChannelKey(ch)] ?: (null to null)
                                    if (cur != null || next != null) {
                                        Text(
                                            buildString {
                                                cur?.let { append("${fmtClock(it.startMs)}–${fmtClock(it.stopMs)} ${it.title}") }
                                                next?.let {
                                                    if (cur != null) append("  ·  ")
                                                    append("接下来：${it.title} ${fmtClock(it.startMs)}")
                                                }
                                            },
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                                if (selGroup == "全部") {
                                    Text(
                                        ch.group, fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                                        modifier = Modifier.padding(end = 8.dp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    format, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    // v1.0.26：FLV 不再标红（走直播专用内核能播，
                                    // 不再是“点不开”的意思）。
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.clip(RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Box(
                                Modifier.fillMaxWidth().height(0.5.dp)
                                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f)),
                            )
                        }
                    }
                    item(key = "live-footer") {
                        Text(
                            "共 ${channels.size} 个频道",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f),
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                    }
                }
            }
    }
    if (showLiveImport) {
        LiveImportDialog(onClose = { showLiveImport = false })
    }
}

/**
 * v1.0.23：直播页“导入直播源”弹窗——三种方式，全部复用现有的导入管线
 * （Repo.importFromUrl / importText / importBytes，不另写一套解析）：
 * 填 .txt/.m3u 网址、粘贴 TXT/M3U 内容、选择本地文件。
 * 导入结果说清进了多少个频道、哪些分组（见 importReportText）；成功且
 * 有直播组时立刻刷新直播列表，不用手动再点刷新。
 */
@Composable
private fun LiveImportDialog(onClose: () -> Unit) {
    var url by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var resultError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // v1.0.27：导入进行中的任务句柄——“取消导入”按钮用它停掉导入
    // （之前导入没有取消入口，慢网上只能干等“正在拉取…”）。
    var importJob by remember { mutableStateOf<Job?>(null) }
    // v1.0.43 P2-12：导入代号——每发起一次导入加一，取消时也加一；三路
    // 完成回调先对代号，代号对不上（已取消/已被新一次导入取代）就丢弃，
    // “已取消导入”不再被迟到的完成回调覆盖成导入成功。
    var importGen by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current

    fun setResult(msg: String, isError: Boolean = false) {
        result = msg
        resultError = isError
    }

    // 三路共用的收尾：结果人话 + 成功且有直播组时刷新直播列表。
    // 只认“当前这一代”的完成回调（见 importGen）。
    fun finish(gen: Int, report: ImportReport) {
        if (gen != importGen) return
        setResult(
            importReportText(report),
            report.errors.isNotEmpty() && report.sites.isEmpty() && report.lives == 0,
        )
        // v1.0.48：导入后重载不传 probe（默认 false，不再探）——导入时已
        // 在 import 里探过一次（Store.kt 的 startLiveProbeFilter，
        // persistRemoval=true），重载再探就是一次导入探两次。
        if (report.lives > 0) Repo.loadLivePlaylists(force = true)
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        setResult("正在读取文件…")
        val gen = ++importGen
        importJob = scope.launch(Dispatchers.IO) {
            try {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
                    ImportFormat.readLimitedBytes(input)
                        ?: throw RuntimeException("文件超过 16 MB 上限")
                } ?: throw RuntimeException("打不开这个文件")
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "导入文件"
                val report = Repo.importBytes(bytes, name)
                withContext(Dispatchers.Main) {
                    if (gen != importGen) return@withContext
                    importJob = null; busy = false; finish(gen, report)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (gen != importGen) return@withContext
                    importJob = null
                    busy = false
                    setResult("读取文件失败：${e.message ?: e.javaClass.simpleName}", true)
                }
            }
        }
    }

    GlassAlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("导入直播源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("直播源地址（.txt / .m3u）", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                TextField(
                    value = url, onValueChange = { url = it },
                    placeholder = { Text("https://…/xxx.txt") },
                    singleLine = true, colors = videoTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        val u = url.trim()
                        if (u.isEmpty()) {
                            setResult("请先填写直播源地址", true)
                            return@Button
                        }
                        if (!u.startsWith("http://") && !u.startsWith("https://")) {
                            setResult("地址无效，请粘贴 http(s) 开头的网址", true)
                            return@Button
                        }
                        busy = true
                        setResult("正在拉取…")
                        val gen = ++importGen
                        importJob = scope.launch(Dispatchers.IO) {
                            val report = Repo.importFromUrl(u)
                            withContext(Dispatchers.Main) {
                                if (gen != importGen) return@withContext
                                importJob = null; busy = false; finish(gen, report)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) { Text("导入地址") }
                Spacer(Modifier.height(16.dp))
                Text("或粘贴直播列表内容", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                TextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text("央视频道,#genre#\nCCTV1,http://…") },
                    minLines = 4, maxLines = 6, colors = videoTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        val t = text.trim()
                        if (t.isEmpty()) {
                            setResult("请先粘贴直播列表内容", true)
                            return@Button
                        }
                        busy = true
                        setResult("正在识别并导入…")
                        val gen = ++importGen
                        importJob = scope.launch(Dispatchers.IO) {
                            val report = Repo.importText(t)
                            withContext(Dispatchers.Main) {
                                if (gen != importGen) return@withContext
                                importJob = null; busy = false; finish(gen, report)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) { Text("解析并导入") }
                Spacer(Modifier.height(16.dp))
                Text("或选择本地文件", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    enabled = !busy,
                    onClick = { filePicker.launch("*/*") },
                ) { Text("选择本地文件（.txt / .m3u）") }
                // v1.0.27：导入进行中可取消——停掉导入任务与后台验活，
                // 按钮恢复可用；拉取本身有 10 秒硬超时，后台至多再等一会。
                if (busy) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            importJob?.cancel()
                            importJob = null
                            Repo.cancelLiveProbe()
                            busy = false
                            // v1.0.43 P2-12：取消时代号加一，迟到的完成回调
                            // 对不上代号就丢弃，不再覆盖“已取消导入”。
                            importGen++
                            setResult("已取消导入")
                        },
                    ) { Text("取消导入") }
                }
                if (result.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        result,
                        fontSize = 13.sp,
                        color = if (resultError) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                    )
                }
            }
        },
        confirmButton = {
            // v1.0.43 P1-14：“完成”也加 busy 守卫（进行中置灰）——以前
            // 导入中点“完成”能直接关弹窗，后台跑完的结果写进已不存在的
            // result 状态，导入结果与刷新提示全部丢失。
            TextButton(onClick = { if (!busy) onClose() }, enabled = !busy) { Text("完成") }
        },
    )
}


/** v1.0.18：详情页线路名（纯函数，可单测）：接口 from 优先；from 为空
 * 时用当前源名；都没有才回退“线路N”。 */
fun displayLineName(from: String, index: Int, sourceName: String): String =
    if (from.isBlank()) sourceName.ifBlank { "线路${index + 1}" } else from

/**
 * v1.0.82 玻璃 chip（预览 .chip）：圆角 pill、弱玻璃底 + 1px 细描边、
 * 14sp（筛选行传 13sp）、16dp/8dp 内边距、最小高 36dp；选中态 =
 * 强调色实心 + 白字（深色主题字 #0D1440，即 onPrimary），不再是
 * FongMi 的 4dp 圆角 + 黑 15% 底 / 次容器色 65% 底。详情页线路 chips /
 * 选集 pills / >50 集分组 chips / 搜索页历史·热词 chips / 首页筛选
 * chips 共用这一套（播放器选集面板用 PanelGroupChip + 选集格，选中态
 * 同款强调色实心；旧的 EpisodePill 已无调用，v1.0.82 删除）。
 * corner 参数已删（搜索页曾传 28dp，玻璃 chip 全是 pill）。
 */
@Composable
internal fun FongMiChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = FongMiBodySize,
    progress: Float? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .sizeIn(minHeight = 36.dp)
            .then(
                if (selected) Modifier.clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                else Modifier.glassWeakSurface(CircleShape),
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = fontSize,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
        // v1.0.13：第 5 点补充——有断点的那集，chip 底部一条 3dp 进度条。
        // 选中态底是强调色，进度条改白字（onPrimary），未选中仍用强调色。
        if (progress != null) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .height(3.dp)
                    .background(
                        if (selected) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.primary,
                    ),
            )
        }
    }
}

/**
 * v1.0.78 B 组：FongMi 原版矢量图标（GPL-3.0，pathData 照抄
 * fongmi-tv-ref 对应 drawable，与 MainActivity 的 FongMiNavVod /
 * FongMiActionSearch 同款做法；NOTES 由主代理补来源说明）。
 * link：mobile drawable ic_fab_link（首页链接 FAB）；reverse：
 * mobile drawable ic_action_reverse（详情选集倒序钮，双 path）。
 */
private fun fongMiPathIcon(name: String, viewport: Float, vararg paths: String): androidx.compose.ui.graphics.vector.ImageVector {
    val b = androidx.compose.ui.graphics.vector.ImageVector.Builder(name, 24.dp, 24.dp, viewport, viewport)
    for (p in paths) {
        b.addPath(
            pathData = androidx.compose.ui.graphics.vector.PathParser().parsePathString(p).toNodes(),
            pathFillType = androidx.compose.ui.graphics.PathFillType.NonZero,
            fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
        )
    }
    return b.build()
}

private val FongMiLinkIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    fongMiPathIcon(
        "FongMiLink", 24f,
        "M3.9,12c0,-1.71 1.39,-3.1 3.1,-3.1h4L11,7L7,7c-2.76,0 -5,2.24 -5,5s2.24,5 5,5h4v-1.9L7,15.1c-1.71,0 -3.1,-1.39 -3.1,-3.1zM8,13h8v-2L8,11v2zM17,7h-4v1.9h4c1.71,0 3.1,1.39 3.1,3.1s-1.39,3.1 -3.1,3.1h-4L13,17h4c2.76,0 5,-2.24 5,-5s-2.24,-5 -5,-5z",
    )
}

private val FongMiReverseIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    fongMiPathIcon(
        "FongMiReverse", 24f,
        "M18,12l4,-4l-4,-4l0,3l-15,0l0,2l15,0z",
        "M6,12l-4,4l4,4l0,-3l15,0l0,-2l-15,0z",
    )
}

/** v1.0.37：详情页副标题（纯函数，可单测）——类型 · 类型 · 全 N 集，
 * 缺项省略（静态稿不写年份）。 */
fun detailSubtitle(v: Video, epCount: Int): String {
    val parts = mutableListOf<String>()
    if (v.type.isNotBlank()) parts += v.type
    if (v.genre.isNotBlank()) parts += v.genre
    if (epCount > 0) parts += "全 $epCount 集"
    return parts.joinToString(" · ")
}

/** v1.0.48：详情头图显示状态（纯函数，可单测）——有图未失败 → 海报
 * （v1.0.49 横排：115dp 竖版小图，Fit 完整显示不裁剪）；无图 → 占位；
 * 失败 → 失败占位（点按重试）。失败优先于有图（失败时不留坏图占着头图区）。 */
internal enum class HeaderPosterState { POSTER, PLACEHOLDER, FAILED }

internal fun headerPosterState(hasPic: Boolean, failed: Boolean): HeaderPosterState = when {
    failed -> HeaderPosterState.FAILED
    hasPic -> HeaderPosterState.POSTER
    else -> HeaderPosterState.PLACEHOLDER
}

/** v1052 part7 P2-03：海报缓存键归一化时只剥离的尺寸参数名。 */
private val posterSizeQueryKeys = setOf("w", "h", "width", "height", "resize")

/**
 * v1052 part7 P2-03：海报缓存键归一化（纯函数，可单测）——内存键与磁盘键用
 * 同一条规则：只剥离已知的尺寸参数（w/h/width/height/resize），其余 query
 * 原样保留。以前内存键是 substringBefore("?")（全剥），磁盘键默认完整 URL：
 * 同一张图多个尺寸 URL 磁盘存多份；反过来只差鉴权参数（token/sign）的两张
 * 不同图会撞同一个内存键、串图。两处 AsyncImage（海报卡 + 详情头图）都走它，
 * 内存键与磁盘键显式设成同一值。
 */
internal fun normalizedPosterCacheKey(pic: String): String {
    val q = pic.indexOf('?')
    if (q < 0) return pic
    val base = pic.substring(0, q)
    val kept = pic.substring(q + 1).split('&').filter { part ->
        part.substringBefore('=').lowercase() !in posterSizeQueryKeys
    }
    return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
}

/**
 * v1.0.49：详情页横排头图海报尺寸（纯函数，可单测）——竖版小图，正方向、
 * 宽 115dp、2:3（高 172.5dp），Fit 完整显示不裁剪。返回（宽 dp，高 dp）。
 * v1.0.55：高度跟图片实际比例走——竖图保持 2:3；横图高 = 宽 / 宽高比，
 * 格子恰好包住图片、里面不再有灰底空白带；拿不到比例（null/非法）回退
 * 固定 2:3 格子（现在的行为）。
 */
fun detailHeaderPosterSize(widthDp: Float = 115f, aspect: Float? = null): Pair<Float, Float> {
    val height = if (aspect != null && aspect.isFinite() && aspect > 0f) widthDp / aspect else widthDp * 3f / 2f
    return widthDp to height
}

/** v1.0.37：选集分组（纯函数，可单测）——每 50 集一档，返回每档的
 * 起止集号（集号升序）；倒序显示时调用方把档列表反过来。 */
fun episodeGroupRanges(total: Int, perGroup: Int = 50): List<IntRange> {
    if (total <= 0) return emptyList()
    return (1..total).chunked(perGroup).map { it.first()..it.last() }
}

/**
 * v1.0.55：选集收起态横滑行滚动目标（纯函数，可单测）——选中集在当前
 * 展示列表里的下标，打开页/换组/换序时横滑行滚到它；不在列表里返回 -1，
 * 调用方不滚动。集号是真实集号（倒序显示时列表已倒过，下标照样对得上）。
 */
fun episodeScrollIndex(shownEps: List<Pair<Int, String>>, epSel: Int): Int =
    shownEps.indexOfFirst { it.first == epSel }

/**
 * v1.0.47 P0-1：首页列表状态判定（纯函数，可单测）——HomeScreen 的
 * list / 骨架 / 错误态 / 空态出场都按它走，不再静默回退演示片：
 * 有远程列表用它；加载中且列表为空只显示骨架；加载结束仍为空时，
 * 有源且有错误显示错误态，有源无错误显示空态；v1.0.66 起一个源都
 * 没加也显示空态（“还没有视频源”+ 导入引导），演示片不再在首屏出场。
 */
internal enum class HomeListMode { REMOTE, LOADING, ERROR, EMPTY }

internal fun homeListMode(
    remoteEmpty: Boolean,
    loading: Boolean,
    hasSources: Boolean,
    remoteError: String,
): HomeListMode {
    if (!remoteEmpty) return HomeListMode.REMOTE
    if (loading) return HomeListMode.LOADING
    // 无源时即使有旧错误也不显示错误态——没有源可重试，走空态 + 导入引导。
    if (remoteError.isNotEmpty() && hasSources) return HomeListMode.ERROR
    return HomeListMode.EMPTY
}

/**
 * v1.0.69：默认视图“最近更新”标题是否显示（纯函数，可单测）——默认视图
 * 只在加载中或列表非空时显示标题；加载结束且列表为空（包括出错态）时
 * 隐藏，免得空态上方还顶一个“最近更新”标题。选了具体分类时标题是分类
 * 名（isDefaultTitle=false），恒显示，不受这条影响。
 */
internal fun shouldShowGridTitle(isDefaultTitle: Boolean, loading: Boolean, listEmpty: Boolean): Boolean =
    !isDefaultTitle || loading || !listEmpty

/**
 * v1.0.54 A：详情页画中画显示模式（纯函数，可单测）——直播页同款口径：
 * 非 PiP 全量显示；PiP + 内嵌在播只留视频；PiP + 未在播只留黑底，不让
 * 头图/简介/选集/猜你喜欢进小窗。调用方按模式决定画什么。
 */
internal enum class DetailPipMode { FULL, PLAYER_ONLY, BLACK }

internal fun detailPipMode(isInPip: Boolean, inlinePlaying: Boolean): DetailPipMode =
    when {
        !isInPip -> DetailPipMode.FULL
        inlinePlaying -> DetailPipMode.PLAYER_ONLY
        else -> DetailPipMode.BLACK
    }

/**
 * v1.0.56：历史入口自动续播的判定（纯函数，可单测）——autoPlay 的
 * LaunchedEffect(autoPlay, detailDone) 只在详情拉完时跑一次，但用户
 * 点“收起播放器”停播后，若之后 detailDone 因任何原因再翻转，旧条件
 * （autoPlay && detailDone && !inlinePlaying && !resolving）会把播放器
 * 又自动顶起来，收起等于没收；用户主动收起后必须由用户再点播才恢复，
 * userCollapsedInline 为真时一律不自动续播（resolveAndPlay 成功时清掉）。
 * v1.0.69：“收起播放器”按钮已删，标记不再有写方，调用方恒传 false；
 * 纯函数本身保留（Fix56Test 覆盖），语义不动。
 */
internal fun shouldAutoResume(
    autoPlay: Boolean,
    detailDone: Boolean,
    inlinePlaying: Boolean,
    resolving: Boolean,
    userCollapsedInline: Boolean,
): Boolean = autoPlay && detailDone && !inlinePlaying && !resolving && !userCollapsedInline

/**
 * v1.0.47 P1-3：epSel 所在的选集分组下标（纯函数，可单测）——找不到
 * 返回 -1，调用方保持原值；倒序时调用方传反过来的分组列表即可。
 */
internal fun episodeGroupIndexFor(epSel: Int, epGroups: List<List<Pair<Int, String>>>): Int =
    epGroups.indexOfFirst { g -> g.any { it.first == epSel } }

/**
 * v1052 part4 P2-04：选集分组初始下标（纯函数，可单测）——直接按 epSel
 * 所在的档算，不再先 0 再由 effect 纠（长剧断点在后段时首帧先画第一组再跳，
 * 可见一次分组闪动）。找不到回 0。
 */
internal fun initialEpisodeGroupIndex(epSel: Int, total: Int, desc: Boolean): Int {
    if (total <= 0) return 0
    val ranges = episodeGroupRanges(total).let { if (desc) it.reversed() else it }
    return ranges.indexOfFirst { epSel in it }.coerceAtLeast(0)
}

/**
 * v1.0.47 P1-6：详情未加载成功时点播放的拦截判定（纯函数，可单测）——
 * 只有 Mac/蜘蛛源、remoteLines 为空且不在加载中时才拦截；加载中不拦
 * （详情可能马上回来），非在线源不拦（演示片本来就没有 remoteLines）。
 */
internal fun shouldBlockPlayForMissingDetail(
    isMac: Boolean,
    isSpider: Boolean,
    remoteLinesEmpty: Boolean,
    detailLoading: Boolean,
): Boolean = (isMac || isSpider) && remoteLinesEmpty && !detailLoading

/**
 * v1052 part4 P1-02：详情加载中点播放的等待判定（纯函数，可单测）——与
 * shouldBlockPlayForMissingDetail 分档：加载中不是“没有地址”，而是“还没
 * 回来”，调用方先给“正在加载线路，请稍候”并 return，不再让 resolveAndPlay
 * 的循环空跑一圈、报出冒号后为空的“该集播不了：，请换线路…”。
 * shouldBlockPlayForMissingDetail 本身不动（Audit47HomeTest 的“加载中
 * 不拦截”断言仍成立，两档判定各管各的窗口）。
 */
internal fun shouldWaitForDetailLoading(
    isMac: Boolean,
    isSpider: Boolean,
    remoteLinesEmpty: Boolean,
    detailLoading: Boolean,
): Boolean = (isMac || isSpider) && remoteLinesEmpty && detailLoading

/** v1.0.37：选集顺序（纯函数，可单测）——正序 1..N，倒序 N..1。 */
fun orderedEpisodeNumbers(total: Int, desc: Boolean): List<Int> =
    if (desc) (total downTo 1).toList() else (1..total).toList()

/**
 * v1.0.84：详情快照缓存（App 级，按影片 id，只留最近 32 部）——全屏
 * 返回时详情页整页重挂，remember(id) 状态全丢、LaunchedEffect(id) 又
 * 重拉详情；重拉期间选集被夹、内嵌挂不上，整页看起来像重载了一遍
 * （用户 2026-12-11：横屏切竖屏黑屏重载）。重挂时先用缓存里的详情与
 * 线路渲染（海报/标题/线路/选集立刻就有），后台再重拉刷新；缓存是
 * 几秒前刚拉过的数据，不会 stale 到哪去，刷新失败也留着缓存显示。
 * 只缓存成功结果（失败/空不缓存，与蜘蛛搜索缓存同款约定）。
 */
object DetailSnapshotCache {
    private val cache = LinkedHashMap<String, Pair<MacCms.VodItem, List<MacCms.MacLine>>>()
    @Synchronized
    fun get(id: String): Pair<MacCms.VodItem, List<MacCms.MacLine>>? = cache[id]
    @Synchronized
    fun put(id: String, detail: MacCms.VodItem, lines: List<MacCms.MacLine>) {
        // v1.0.84 审查：满了逐出最旧一条（LinkedHashMap 按插入序），
        // 以前满 32 部就整表清空、缓存永远攒不满 32 部。
        while (cache.size >= 32) {
            val eldest = cache.keys.firstOrNull() ?: break
            cache.remove(eldest)
        }
        cache[id] = detail to lines
    }
}

/**
 * v1.0.84：详情未拉完时的选集（纯函数，可单测）——详情重拉期间
 * epNames 只能按缓存的集数回退（(1..v.episodes)，首条线路的集数），
 * 正在播的那集可能比它大，ep.coerceIn 会把 epSel 夹到 1，内嵌挂载
 * 条件（inlineEpPlayed == epSel）对不上、播放器先不挂，视频区只剩
 * 海报/黑底——这就是全屏返回黑屏的根因之一（Activity 没重建、
 * surface 也没重建，见 NOTES §78）。恢复快照的集号是正在播的真值，
 * 详情没拉完时直接按它走，不夹；详情拉完后按真实线路集数正常夹。
 */
internal fun restoreAwareEpSel(ep: Int, epNamesSize: Int, restoreEpisode: Int?, detailLoaded: Boolean): Int =
    if (!detailLoaded && restoreEpisode != null) restoreEpisode
    else ep.coerceIn(1, epNamesSize.coerceAtLeast(1))

@Composable
/**
 * v1.0.15 阶段 6：onPlay 第 6 个参数是解析结果的请求头（站点配置 +
 * 解析接口返回），一路带给播放页；没有就传 emptyMap()。
 * v1.0.18：onOpenDetail 是“猜你喜欢”点进另一部详情的入口。
 * v1.0.45：onPlay 第 8 个参数 startLandscape——内嵌点全屏进来时为真
 *（整页进页即转横屏），其余入口为假（竖屏进页，v1.0.44）。
 */
fun DetailScreen(mod: Modifier, id: String, autoPlay: Boolean = false, onBack: () -> Unit, onPlay: (String, Int, String, Int, String, Map<String, String>, Boolean, Boolean) -> Unit, onOpenDetail: (String) -> Unit = {}) {
    // v1.0.43 P0-1：详情页入口一律用 videoByIdOrNull，查不到就是查不到——
    // 以前 Repo.videoById(id) 查不到回退演示片 videos[0]，重启后历史点开
    // 全是《星河长明》。v 为空时先显示加载态（下面 detailDone 分支），
    // 等 LaunchedEffect(id) 拉详情注册 tempVideos 后重组出真实影片，
    // 仍查不到显示“影片已失效/源已删除”，绝不先显示演示片。
    val v = Repo.videoByIdOrNull(id)
    // v1.0.46：全屏返回恢复内嵌——goFullscreen 写下的 InlineRestore 在
    // 这里只看（peek，不消费）：集号/线路/目标地址/起播位置都按它初始化
    // 内嵌态；没有它（正常进详情页）全部按老规则初始化。
    // v1.0.49：绝不能在这里 take——回程时内嵌未必立刻挂载（详情未拉完
    // 时 epSel 被夹到 1），先消费会让全屏退出处置看不到待恢复快照而
    // RELEASE 引擎，详情拉完后内嵌只能建新引擎真重载（NOTES §42 真因）；
    // 消费改到内嵌真正挂载时（下面 key 块里的 LaunchedEffect），离开详情
    // 页时未认领的快照由 DisposableEffect 经 abandon 清掉。
    // ep 优先按恢复的集（全屏里换过集时它是最新的），userPickedEp 置真
    // 免得下面的断点纠正 effect 又把它改回旧历史集。
    val inlineRestore = remember(id) { SharedEngineHolder.peekInlineRestore(id) }
    // v1.0.47 P0-3：inlinePlaying 提前到这里声明——下面的断点纠正 effect
    // 要读它，Kotlin 不许 lambda 捕获后声明的局部变量（kotlinc 实测报
    // unresolved reference）；初始值与原处一致（全屏返回恢复时即为在播）。
    var inlinePlaying by remember(id) { mutableStateOf(inlineRestore != null) }
    // v1.0.70 (4)：内嵌播放器读出的总时长（毫秒）——PlayerScreen 的
    // onDurationKnown 回填；播放中下方片名信息行“年份 · 类型 · 片长”
    // 里的片长就取它，读出前那行不写片长。按影片 id 重置（与 inlinePlaying 同款）。
    var inlineDurMs by remember(id) { mutableLongStateOf(0L) }
    // v1.0.43 P1-7：详情页状态全部按影片 id 重置——以前 lineIdx/remoteLines/
    // remoteDetail/detailLoading/castAfterResolve/info 是无 key 的 remember，
    // 从“猜你喜欢”点进另一部影片时全沿用上部影片的（线路下标、旧海报、
    // 旧报错文案串片）；现在全部 remember(id)。
    var lineIdx by remember(id) { mutableStateOf(inlineRestore?.lineIdx ?: 0) }
    // v1.0.13 第 5 点补充：默认选中的集数 = 上次看到的那集（有有效断点
    // 才跳过去；已看到结尾/没历史就第 1 集）。以前默认永远第 1 集，断点
    // 提示只在 hist.ep == ep 时出现，用户得先点一下第 5 集药丸才看得到
    // 提示，这就是“断点续播应该怎么点”的根因。remember(id)：换片重算。
    val resumeHist = Repo.history[id]?.takeIf { it.posMs > 0 && it.durMs > 0 && it.posMs < it.durMs - 10_000 }
    var ep by remember(id) { mutableStateOf(inlineRestore?.episode ?: (resumeHist?.ep ?: 1)) }
    // v1.0.43 P1-1：断点到达后且用户未手动选集时纠正一次——进详情页时
    // 历史可能尚未回填（我的页回填是异步网络请求），ep 先按 1 初始化，
    // 回填写入 history 后 resumeHist 才出现；这里把它纠正到断点集。
    // 用户已手动点过线路/选集（userPickedEp）时不纠正，不抢用户选择。
    var userPickedEp by remember(id) { mutableStateOf(inlineRestore != null) }
    // v1.0.49：详情页离开时，若 peek 到的恢复快照从未被内嵌认领（内嵌
    // 一直没挂），清掉它、并在引擎已无主时一并释放——否则无人认领的引擎
    // 会在后台继续出声，快照还会粘到下次进详情页。已认领（挂载 effect
    // 消费过）时持有者里已不是同一对象，abandon 按引用比对直接 no-op；
    // Detail→全屏刚写下的新快照也是不同对象，不会被误清。
    DisposableEffect(id) {
        onDispose { SharedEngineHolder.abandonInlineRestoreIfUnclaimed(inlineRestore) }
    }
    LaunchedEffect(resumeHist) {
        val rh = resumeHist ?: return@LaunchedEffect
        // v1.0.47 P0-3：已在播就绝不纠正集号——迟到的历史回填不能掐掉正在播的内嵌。
        // v1052 part7 D-1：判定接回 EmbeddedPlayer.shouldApplyResumeCorrection，删内联重复实现。
        if (shouldApplyResumeCorrection(inlinePlaying, userPickedEp)) ep = rh.ep
    }
    val fav = Repo.favorites.contains(id)
    // 在线源影片：拉 MacCMS 详情拿全部线路；蜘蛛站影片：拉蜘蛛详情拿全部线路；
    // 自定义网站影片：播放入口是 playPage
    val isMac = id.startsWith("mac:")
    val isSpider = id.startsWith("spider:")
    var remoteLines by remember(id) { mutableStateOf(DetailSnapshotCache.get(id)?.second ?: emptyList()) }
    var remoteDetail by remember(id) { mutableStateOf(DetailSnapshotCache.get(id)?.first) }
    var detailLoading by remember(id) { mutableStateOf(false) }
    // v1.0.47 P1-7：resolving 也按影片 id 重置——无 key 时切片后残留解析中
    // 状态，另一部片的播放按钮变死按钮（旧审计 P1-7 的残留）。
    var resolving by remember(id) { mutableStateOf(false) }
    // v1.0.37：详情页投屏按钮——点投屏先解析当前集，解析成功后进播放页
    // 时自动打开投屏面板（onPlay 第 7 个参数 openCast）；解析失败不进页。
    var castAfterResolve by remember(id) { mutableStateOf(false) }
    var info by remember(id) { mutableStateOf("") }
    // v1.0.43 P0-1：详情拉取是否已结束（成功/失败/源不存在都算结束）——
    // v 为空且未结束时显示“正在打开…”加载态，结束后仍为空才显示失效空态。
    var detailDone by remember(id) { mutableStateOf(DetailSnapshotCache.get(id) != null) }
    // v1.0.85：detailDone 与“本轮详情刷新是否结束”分开——v1.0.84 有
    // 快照缓存时 detailDone 初始即 true（为的是重挂直接渲染、不闪空态），
    // 但恢复集号判定与恢复失败兜底读的也是它：后台刷新还没回来，兜底
    // 就按缓存的旧线路/旧集数判失配，抢先 releaseActiveEngine + 清内嵌，
    // 横屏切竖屏直接退出播放（回归）。detailRefreshDone 恒从 false 起、
    // 本轮 LaunchedEffect(id) 真正结束才 true；恢复判定只读它，渲染仍
    // 读 detailDone（缓存先画、刷新后纠正，两不耽误）。
    var detailRefreshDone by remember(id) { mutableStateOf(false) }
    // v1.0.85：本轮刷新真拿到新详情才算成功——刷新失败/源没了时缓存
    // 线路可能已过期，拿它判恢复失配会把正在播的内嵌杀掉；失败时宁可
    // 按恢复快照继续播（引擎手里有地址），不退出播放。
    var detailRefreshSucceeded by remember(id) { mutableStateOf(false) }
    // v1052 part4 P2-08：简介展开态提到 DetailScreen 顶层（与 epDesc 等状态
    // 同级）——以前声明在海报 else 分支的 Column 内，一点播放分支切换状态
    // 即丢弃；展开态要随详情页保留。
    var descExpanded by remember(id) { mutableStateOf(false) }
    // v1.0.85：详情解析代次+任务句柄——手动选线/选集立即作废在途解析
    // （代次+1、取消任务、旧写回丢弃），不再记 pending 等全部线路试完
    // 才补播（手动优先，TVBoxOS 手动操作清 tried+stopParse 同款）。
    var resolveGeneration by remember(id) { mutableIntStateOf(0) }
    var resolveJob by remember(id) { mutableStateOf<Job?>(null) }
    // v1.0.15 阶段 6：解析成功的结果（地址 + 线路下标 + Referer + 请求头）。
    // v1.0.45：提到 DetailScreen 层、放在内嵌状态之前——inlineTarget 状态要
    // 存它（以前只活在 resolveAndPlay 内部，用完就传给 onPlay）；本地类必须
    // 先声明后使用，放后面编译器认不到。
    data class PlayedResult(
        val url: String,
        val lineIdx: Int,
        val referer: String,
        val headers: Map<String, String>,
        // v1.0.77：本次解析里嗅探到的其它已验活直链（重试阶梯第一步用，
        // 见 MacCms.ResolveOutcome.candidates；进 PlayerScreen 后由
        // initialCandidates 接过去）。
        val candidates: List<String> = emptyList(),
    )
    // v1.0.45：竖屏内嵌播放器——点播放/选集后不再跳整页播放器，海报区域原地
    // 变成 16:9 内嵌播放器（复用同一个 PlayerScreen，embedded=true；手机
    // 保持竖屏，不强制横屏）。inlineTarget 是解析好的直链（地址 + 线路下标
    // + Referer + 请求头），inlineStartMs 是起播位置（断点续播规则，见
    // resumeStartMs；换线路时是 InlineHandover 快照的当前位置）。
    // （v1.0.47 P0-3：inlinePlaying 已提前到 inlineRestore 后声明，见上。）
    var inlineTarget by remember(id) {
        mutableStateOf(inlineRestore?.let { PlayedResult(it.url, it.lineIdx, it.referer, it.headers) })
    }
    var inlineStartMs by remember(id) {
        // v1.0.46：起播位置先读全屏轮询写的 InlineHandover 快照（最新），
        // 没有再用恢复快照里的起播位置；共享引擎复用成功时这个值根本不用
        //（load 跳过、位置以引擎实时位置为准），只当复用失败的回退。
        mutableLongStateOf(
            InlineHandover.positionFor(id, inlineRestore?.episode ?: -1) ?: inlineRestore?.startMs ?: 0L,
        )
    }
    var inlineInitialPanel by remember(id) { mutableStateOf("") }
    // v1.0.45：内嵌正在播的集（resolveAndPlay 成功时写；换集解析中仍是旧集，
    // ep 状态不提前变，避免内嵌 PlayerScreen 与详情页并行解析两次）。
    var inlineEpPlayed by remember(id) { mutableStateOf(inlineRestore?.episode) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(id) {
        // v1.0.43 P1-7：先清上部影片的残留状态再拉新片（配合 remember(id)，
        // 切片后不闪旧线路/旧海报/旧报错）。
        // v1.0.47 P1-7：解析中状态与待补播也清掉——resolving 残留会让另一部片
        // 的播放按钮变死按钮，pending 残留会让新片自动播错集。
        resolving = false
        // v1.0.84：有缓存时不清空（重挂直接用缓存渲染，后台重拉刷新；
        // 清空会让整页先闪回空态、再重拉一遍，就是用户说的“重载”）。
        // 没缓存（首次进详情）仍清空，避免切到另一部片时闪旧数据。
        val cachedDetail = DetailSnapshotCache.get(id)
        if (cachedDetail == null) {
            remoteLines = emptyList()
            remoteDetail = null
            info = ""
        }
        if (!isMac && !isSpider) {
            // 非在线源（演示片/网站/直播/解析片）：没有详情可拉，v 若为空
            // 说明 tempVideos 里也没有，detailDone 直接结束走失效空态。
            detailDone = true
            detailRefreshDone = true
            return@LaunchedEffect
        }
        if (isMac) {
            // v1.0.43 跨组契约：按名查源改按 api 哈希查源——W1 的
            // findMacSourceForId：新形态 mac:<stableHash16(api)>:<vodId>
            // 按哈希反查，旧形态 mac:<源名>:<vodId> 按源名查。
            val macSource = findMacSourceForId(id, Repo.sources.toList())
            if (macSource == null) {
                detailDone = true
                detailRefreshDone = true
                return@LaunchedEffect
            }
            val (source, vodId) = macSource
            val site = id.removePrefix("mac:").substringBefore(":")
            detailLoading = true
            try {
                val item = withContext(Dispatchers.IO) { MacCms.detail(source.api, vodId, macSiteHeaders(source)) }
                remoteDetail = item
                // 注册成真正的 Video（带标题/集数/海报），否则 videoById 找不到在线片，
                // 播放页会回退到演示片 videos[0]，标题和集数全错
                Repo.setTempVideo(MacCms.toVideo(site, item, source.api))
                // v1.0.47 P2-4：打开即回填历史标题/海报——以前只有最后看的那部
                // 在“我的”页回填，非最后观看的旧历史记录永远显示原始 id。
                Repo.backfillHistoryMeta(id, item.name, item.pic)
                remoteLines = MacCms.lines(item)
                // v1.0.84：成功结果进快照缓存（全屏返回重挂时先用它渲染）。
                DetailSnapshotCache.put(id, item, remoteLines)
                detailRefreshSucceeded = true
                if (remoteLines.isEmpty()) info = "该影片没有播放地址"
            } catch (e: Exception) {
                // v1.0.84：有缓存时刷新失败不报错（缓存数据还在正常显示，
                // 报错文案盖在好数据上是噪音）；没缓存才报。
                if (cachedDetail == null) info = "详情加载失败：${e.message}，仍可尝试播放列表里的地址"
            } finally {
                detailLoading = false
                detailDone = true
                detailRefreshDone = true
            }
        } else {
            // v1.0.12：蜘蛛站详情（detailContent），映射成 VodItem 后线路/集数
            // 解析与 MacCMS 共用 MacCms.lines()。
            val spiderId = SpiderJson.parseSpiderVideoId(id)
            if (spiderId == null) {
                detailDone = true
                detailRefreshDone = true
                return@LaunchedEffect
            }
            val (siteKey, vodId) = spiderId
            val source = Repo.sources.firstOrNull { it.key == siteKey }
            if (source == null) {
                detailDone = true
                detailRefreshDone = true
                return@LaunchedEffect
            }
            detailLoading = true
            try {
                val item = withContext(Dispatchers.IO) { Repo.spiderDetail(source, vodId) }
                if (item == null) {
                    if (cachedDetail == null) info = "详情加载失败：蜘蛛没有返回该影片"
                } else {
                    remoteDetail = item
                    Repo.setTempVideo(SpiderJson.detailToVideo(siteKey, item))
                    // v1.0.47 P2-4：打开即回填历史标题/海报（与 MacCMS 分支同款）。
                    Repo.backfillHistoryMeta(id, item.name, item.pic)
                    remoteLines = MacCms.lines(item)
                    // v1.0.84：成功结果进快照缓存（全屏返回重挂时先用它渲染）。
                    DetailSnapshotCache.put(id, item, remoteLines)
                    detailRefreshSucceeded = true
                    if (remoteLines.isEmpty()) info = "该影片没有播放地址"
                }
            } catch (e: Exception) {
                // v1.0.84：有缓存时刷新失败不报错（见上面 Mac 分支同款）。
                if (cachedDetail == null) info = "详情加载失败：${e.message}，仍可尝试播放列表里的地址"
            } finally {
                detailLoading = false
                detailDone = true
                detailRefreshDone = true
            }
        }
    }

    // v1.0.43 P0-1：查不到真实影片时不渲染详情（绝不回退演示片）——
    // 拉取中显示加载态，拉完仍查不到显示失效空态并给返回按钮。
    if (v == null) {
        Column(
            mod.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (!detailDone) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(12.dp))
                Text("正在打开…", fontSize = 14.sp)
            } else {
                Text("影片已失效/源已删除", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    "该影片的源已被删除，或详情拉取失败，无法播放。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                )
                Spacer(Modifier.height(16.dp))
                // v1052 part4 P2-06：源已删的收藏快照点进来不再是死胡同——在
                // 该页就能取消收藏，不用回收藏页再找叉删。
                if (fav) {
                    TextButton(onClick = { Repo.toggleFav(id) }) {
                        Text("取消收藏", fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(onClick = onBack) { Text("返回") }
            }
        }
        return
    }

    // 当前线路的选集：在线源用集名，本地演示用数字
    // v1.0.43 P2-16：epNames 用 remember(remoteLines, lineIdx) 缓存——以前
    // 每次重组都新生成 List，orderedEps 的 remember(epNames, …) 每次都变，
    // 千集长剧切线/切集时一帧内全量重建分组；现在只在线路/集数真的变时重算。
    val epNames: List<String> = remember(remoteLines, lineIdx, v.episodes) {
        if (remoteLines.isNotEmpty()) {
            remoteLines[lineIdx.coerceIn(0, remoteLines.size - 1)].eps.map { it.name }
        } else {
            (1..v.episodes).map { "$it" }
        }
    }
    // v1.0.13：集数越界保护——历史那集可能超出当前线路集数（源站更新
    // 后集数变了），选中态与断点提示都按夹紧后的集数走；点播仍按药丸
    // 编号（本身就在范围内）。
    // v1.0.84：详情未拉完时按恢复快照的集号走（见 restoreAwareEpSel）——
    // 全屏返回重挂时详情还没拉完，epNames 只能按缓存集数回退，正在播
    // 的那集可能比它大，夹到 1 会让内嵌挂不上、视频区黑屏。
    val epSel = restoreAwareEpSel(ep, epNames.size, inlineRestore?.episode, detailRefreshSucceeded)
    // v1.0.15 阶段 7：选集分组状态（超过 50 集才分组，每 50 集一档；
    // 正序/倒序只在分组时出现，50 集以下保持原样不加开关）。
    // v1052 part4 P2-04：初始值直接按 epSel 所在的档算（initialEpisodeGroupIndex），
    // 不再恒为 0 再由 effect 纠——断点在后段时首帧不再先闪第一组。
    var epDesc by remember(id) { mutableStateOf(false) }
    var epGroup by remember(id) { mutableIntStateOf(initialEpisodeGroupIndex(epSel, epNames.size, epDesc)) }
    // v1.0.55：选集收起/展开态——收起默认一行横滑，展开后全部集数流式排布；
    // 只记本片，换片重进时 remember(id) 归零回横滑。
    var epExpanded by remember(id) { mutableStateOf(false) }
    // v1052 part7 P2-02：详情页查源合并成一次派生态——以前每次重组都在三个
    // run 块里各做一次 toList() 拷贝 + 线性扫源（findMacSourceForId ×3、
    // 蜘蛛按 key 查源 ×1）；现在只在 id / Repo.sources 快照变化时算一次，
    // 名字/接口地址/请求头都从它派生。LaunchedEffect(id) 里的那次查源在
    // effect 内、不在组合路径上，不动。
    val detailSourceEntry by remember(id) {
        derivedStateOf {
            when {
                isMac -> findMacSourceForId(id, Repo.sources.toList())?.first
                isSpider -> SpiderJson.parseSpiderVideoId(id)?.let { (k, _) ->
                    Repo.sources.firstOrNull { it.key == k }
                }
                else -> null
            }
        }
    }
    // v1.0.18：详情页线路名——接口返回的 from 优先；from 为空时用当前源名
    // （改名后跟新名字走）；都没有才回退“线路N”。接口返回的线路名是源站
    // 数据，本地改名改不了它。源名按视频 id 里的源名/key 查当前源。
    // v1.0.43 跨组契约：源名按视频 id 里的源名/key 查当前源——MacCMS 新形态
    // id 里第二段是 api 哈希不是源名，用 findMacSourceForId 反查源再取
    // 当前名字（改名后跟新名字走）；蜘蛛站仍按 key 查。
    val detailSourceName: String = when {
        isMac -> detailSourceEntry?.name ?: id.removePrefix("mac:").substringBefore(":")
        isSpider -> detailSourceEntry?.name ?: ""
        else -> ""
    }
    val lineNames: List<String> = if (remoteLines.isNotEmpty()) {
        remoteLines.mapIndexed { i, l -> displayLineName(l.from, i, detailSourceName) }
    } else {
        emptyList()
    }

    // v1.0.7：播放前先把选集地址解析成真正可播的直链（MacCms
    // resolvePlayUrlDetailed，按 TVboxOSC 的链路：直链先验活（v1.0.13
    // 第 7 点，死链顺次试同集其他线路）；/play/ 播放页和 /share/ 短链
    // 走解析，解析失败给真实原因、由播放器自动换源接手）。解析结果里的
    // Referer（只在解析接口返回的 header 里才有）要一路带给播放页，
    // 直链的 Referer 为空。
    // v1.0.43 跨组契约：同上，api/请求头按 api 哈希反查源（不用源名查）。
    val detailSourceApi: String = if (isMac) detailSourceEntry?.api ?: "" else ""
    // v1.0.15 阶段 6：详情页解析时带的站点请求头（User-Agent / Referer /
    // Cookie 等，来自用户配置）；蜘蛛站用各自 src.header（见下）。
    val detailSourceHeaders: Map<String, String> =
        if (isMac) detailSourceEntry?.header ?: emptyMap() else emptyMap()

    // v1.0.87：详情页后台预解析整段删除。参考项目（TVBoxOS/
    // FongMi）都不在详情页预解析：点哪集解哪集。预解析的孤儿
    // 任务取消不掉、占着 WebView 嗅探单许可，正式解析排在后面
    // 等，播放钮一直灰、卡在“正在解析”（2026-12-11 光速
    // gsyun）。解析缓存仍在，正式解析成功后同地址直接播。
    // v1.0.45：内嵌 → 整页全屏交接——先把内嵌当前位置写进同一份 history
    //（与整页播放器同一套存档：位置/总时长有效才写，集号用当前选集快照），
    // 再走 onPlay 入口；入口按断点规则从该位置起播，同一条直链不重新解析。
    // startLandscape 为真时进页即转横屏（内嵌全屏按钮），否则竖屏进页
    //（投屏按钮走的老路：整页开投屏面板）。
    // v1.0.48 修 1：target 是内嵌屏当时的 PlayTarget（PlayerScreen 的
    // onRequestFullscreen 传出来），url/referer/headers 一律用它的，不再
    // 用页面层 inlineTarget 快照的三元组——attemptSwitch 换源后快照还是
    // 旧地址，key 对不上即新建引擎真重缓冲（见 NOTES §41 真因 1）；
    // id/ep/lineIdx 仍用详情页状态，startMs 用传进来的位置（经 history）。
    fun goFullscreenFromInline(target: PlayTarget, posMs: Long, durMs: Long, openCast: Boolean, startLandscape: Boolean) {
        if (posMs > 0L && durMs > 0L) {
            try { Repo.saveHistory(id, posMs, durMs, epSel, v.title, v.pic, v.type, v.genre) } catch (_: Exception) {}
        }
        // v1.0.46：共享引擎交接——把内嵌恢复快照写进持有者（返回时详情页
        // 按它恢复内嵌、复用同一引擎），并武装交接（内嵌退出时凭它保留
        // 引擎、不释放）；起播位置按断点口径夹过（剩不到 10 秒算看完）。
        SharedEngineHolder.noteInlineRestore(
            InlineRestore(id, epSel, target.url, lineIdx, target.referer, target.headers, computeHandoverStartMs(posMs, durMs)),
        )
        SharedEngineHolder.armHandover(target.url, isLive = false)
        onPlay(id, epSel, target.url, lineIdx, target.referer, target.headers, openCast, startLandscape)
    }

    fun resolveAndPlay(
        epIndex: Int,
        startMsOverride: Long? = null,
        manual: Boolean = false,
        // v1.0.97：手动选线只试所选线（见 MacCms.manualLineOrder），
        // 失败如实报错，不静默播回其他线假装已换。
        manualLineOnly: Boolean = false,
        // v1.0.116：手动换线失败恢复原线路下标（chip 不停在失败线）。
        restoreLineIdxOnFail: Int? = null,
    ) {
        // v1.0.85：自动触发（autoPlay/补播）解析中重复点按直接 return；
        // 手动选线/选集/点播放立即打断在途解析、按新选择重解，旧结果
        // 靠代次丢弃，不等旧线路全部试完。
        // v1.0.99：点播即取消海报预取——以前等出画面（isPlaying）
        // 才取消，解析与起播缓冲期间海报还在抢带宽。极简壳首帧前
        // 只有播放请求一条流量。
        Repo.cancelPosterPrefetch()
        if (resolving && !manual) return
        if (manual) {
            resolveGeneration++
            resolveJob?.cancel()
            resolveJob = null
            resolving = false
        }
        val gen = resolveGeneration
        // v1052 part4 P1-02：详情加载中（remoteLines 还没回来）点播放，先给
        // “正在加载线路，请稍候”并 return——不等解析循环空跑报空原因。
        // castAfterResolve 不同时清掉：这次点按被拒了、不是排队，等详情回来
        // 用户再点播放不应意外打开投屏面板。
        if (shouldWaitForDetailLoading(isMac, isSpider, remoteLines.isEmpty(), detailLoading)) {
            info = "正在加载线路，请稍候"
            castAfterResolve = false
            return
        }
        // v1.0.47 P1-6：详情未加载成功时点播放不再报空原因——Mac/蜘蛛源
        // remoteLines 为空且不在加载中时，直接给明确提示并返回（以前
        // 循环一条原因都不加，文案变成“该集播不了：，请换线路…”）。
        if (shouldBlockPlayForMissingDetail(isMac, isSpider, remoteLines.isEmpty(), detailLoading)) {
            info = "该影片没有播放地址（详情未加载成功，请检查网络或源是否可用）"
            return
        }
        // v1.0.45：本次开播的起播位置——调用方显式给（换线路时 InlineHandover
        // 快照的当前位置）就用它，否则按断点续播规则算（同一集的断点才续播，
        // 见 resumeStartMs；与 MainActivity onPlay 同口径）。
        val startForThisPlay = startMsOverride ?: run {
            val h = Repo.history[id]
            resumeStartMs(h?.posMs ?: 0L, h?.durMs ?: 0L, h?.ep ?: -1, epIndex, AppSettings.playRememberProgress.value, h?.identityVerified == true)
        }
        if (!isMac && !isSpider && v.playPage.isEmpty()) {
            // v1.0.45：演示片/无播放页的影片也走内嵌（直链为空时 PlayerScreen
            // 用 DemoStreams 兜底，与以前进整页的行为一致，只是不跳页）。
            ep = epIndex
            inlineTarget = PlayedResult("", lineIdx, "", emptyMap())
            inlineStartMs = startForThisPlay
            inlineInitialPanel = if (castAfterResolve) "cast" else ""
            castAfterResolve = false
            inlinePlaying = true
            inlineEpPlayed = epIndex
            // v1.0.47 P0-3：已开播本身就是用户选择，断点纠正 effect 不再改集号。
            userPickedEp = true
            return
        }
        // v1.0.2 播放前校验：地址含空格/非法字符/不是 http(s) 的直链不能进播放器，
        // 否则系统播放器 setDataSource 会抛异常直接闪退。先拦下来给明确提示。
        // v1.0.13 第 7 点：选的线路死链（如直链已失效）时，顺次试同集的其他
        // 线路，先成功者播（并把 lineIdx 换成成功那条），全部失败才报原因。
        // 以前只试选中的一条，死链就停在详情页让用户自己换。
        // 注意：这里不再提前 return“没有可播放的地址”——选中的线路没地址时，
        // 循环里会继续试其他线路，只有全部线路都没地址才报。
        resolving = true
        info = "正在解析播放地址…"
        resolveJob = scope.launch(Dispatchers.IO) {
            // v1.0.82：整个解析体包在 try/finally 里——任何一步抛取消
            //（如页面已退出）都不能把 resolving 留在 true，否则播放钮
            // 一直灰、再点也进不来（与纸超时同款“静默灰住”）；复位在
            // NonCancellable 下写回 Main 态（取消时也照写）。
            try {
            val reasons = mutableListOf<String>()
            var played: PlayedResult? = null
            // v1.0.83：本线路解析硬超时预算（毫秒，见 MacCms.resolveHardTimeoutMs）——
            // Mac 路取详情源超时，蜘蛛路取影片源超时；取不到源时按默认 15 秒
            // （45 秒预算），下面分支里严格的源查找照旧（源真没了仍按“解析异常”
            // 记原因，不影响）。预算只掐本线路、不掐全局（慢但能播的线路不被切）。
            val resolveTimeoutSec = if (isMac) {
                MacCms.playTimeoutSeconds(Repo.sources.firstOrNull { it.api == detailSourceApi }?.timeout ?: 0)
            } else if (isSpider) {
                runCatching {
                    val (siteKey, _) = SpiderJson.parseSpiderVideoId(id)
                        ?: return@runCatching MacCms.playTimeoutSeconds(0)
                    MacCms.playTimeoutSeconds(Repo.sources.firstOrNull { it.key == siteKey }?.timeout ?: 0)
                }.getOrDefault(MacCms.playTimeoutSeconds(0))
            } else {
                MacCms.playTimeoutSeconds(0)
            }
            val resolveHardTimeoutMs = MacCms.resolveHardTimeoutMs(resolveTimeoutSec)
            if (isMac || isSpider) {
                val orderedIdx = MacCms.manualLineOrder(lineIdx, remoteLines.size, manualLineOnly)
                val epName = remoteLines.getOrNull(lineIdx)?.eps?.getOrNull(epIndex - 1)?.name.orEmpty()
                for ((pos, idx) in orderedIdx.withIndex()) {
                    if (played != null) break
                    val line = remoteLines.getOrNull(idx) ?: continue
                    val lineName = line.from.ifEmpty { "线路${idx + 1}" }
                    // v1.0.85：解析进度可见——逐线试时报当前线路与序号，
                    // 不再只有播放钮变暗、黑屏像死住。
                    withContext(Dispatchers.Main) {
                        if (gen == resolveGeneration) {
                            info = "正在解析：$lineName（${pos + 1}/${orderedIdx.size}）…"
                        }
                    }
                    val raw = MacCms.episodeForLine(line, epIndex, epName)?.url?.trim().orEmpty()
                    if (raw.isEmpty()) {
                        reasons.add("$lineName：没有播放地址")
                        continue
                    }
                    // v1.0.75：门前校验整个拿掉（只留上面空地址一条）——
                    // 对照 FongMi 的 SiteApi.loadPlayerContent 与 Source.fetch：
                    // 详情给的播放地址直接进解析链试错，没有任何“地址无效”式
                    // 的事前拦阻；含空格/换行、相对地址、validRemoteUrl 为
                    // false 的都交给 resolvePlayUrlDetailed 去试（入口先规整
                    // 再判定，见 MacCms.kt），失败才换线路。v1.0.2 那道关是
                    // 多出来的，瓜子源《我家有个孙悟空》就是被它拦了。
                    val outcome = try {
                    // v1.0.83：整条线路解析包硬超时（SpiderJarLoader.withHardTimeout）——
                    // resolvePlayUrlDetailed 内部只有协程纸超时，coroutineScope 等一个
                    // 不可取消的子任务（如 WebView 嗅探）时会一直等下去；v1.0.82 只给
                    // spiderPlayUrl 的 playerContent 加了硬超时，它后面的解析链没盖到，
                    // 详情已加载、线路已出时点播放仍会一直灰（2026-12-11 用户报《想你了》
                    // 独播·影视）。到时即抛 TimeoutException，记原因、自动试下一条线路。
                    SpiderJarLoader.withHardTimeout(resolveHardTimeoutMs) {
                            if (isMac) {
                                // v1.0.15 阶段 6：带站点 header 解析
                                // v1.0.23：带线路 flag，解析接口按 flag 匹配
                                // v1.0.75：喂原地址（规整在 resolvePlayUrlDetailed
                                // 入口做，见 MacCms.kt；这里不再规整、不再校验）。
                                // v1.0.77：站级 playUrl（TVBoxOS SourceBean
                                // .getPlayerUrl 同款）与源超时一起传进去——
                                // json:/parse: 前缀按 selectParsesForPlayUrl
                                // 选接口；站级 playUrl 为空时行为不变。
                                val detailSource = Repo.sources.firstOrNull { it.api == detailSourceApi }
                                MacCms.resolvePlayUrlDetailed(
                                    raw, detailSourceApi, Repo.parses.toList(), detailSourceHeaders,
                                    onStep = { step ->
                                        scope.launch(Dispatchers.Main) {
                                            if (gen == resolveGeneration) info = step
                                        }
                                    },
                                    flag = line.from,
                                    playUrl = detailSource?.playUrl.orEmpty(),
                                    playTimeoutSec = MacCms.playTimeoutSeconds(detailSource?.timeout ?: 0),
                                )
                            } else {
                                val (siteKey, _) = SpiderJson.parseSpiderVideoId(id)
                                    ?: throw RuntimeException("蜘蛛影片 id 异常")
                                val src = Repo.sources.firstOrNull { it.key == siteKey }
                                    ?: throw RuntimeException("源已删除，找不到该影片")
                                // v1.0.85：统一蜘蛛解析链（header 合并/msg/jx/
                                // playUrl 指令/空地址回退，见 Store.resolveSpiderLine）。
                                Repo.resolveSpiderLine(src, line.from, raw, Repo.parses.toList()) { step ->
                                    scope.launch(Dispatchers.Main) {
                                        if (gen == resolveGeneration) info = step
                                    }
                                }
                            }
                    }
                    } catch (e: CancellationException) {
                        // v1.0.82：取消不吞——以前 catch (e: Exception) 把取消也当成
                        // 一条线路失败记原因继续循环，循环结束 withContext(Main)
                        // 再抛取消，resolving 永远不复位、播放钮一直灰且无报错
                        // （与纸超时同款“静默灰住”）。取消直接上传。
                        throw e
                    } catch (e: TimeoutException) {
                        // v1.0.83：本线路解析硬超时——记原因、自动试下一条线路；
                        // 全部线路都超时才在循环后报原因。spiderPlayUrl 自己的超时
                        // 已在 Store 侧翻成“取播放地址超时（N 秒）”，到不了这里。
                        MacCms.ResolveOutcome(null, "解析超时（${resolveHardTimeoutMs / 1000} 秒）")
                    } catch (e: Exception) {
                        MacCms.ResolveOutcome(null, "解析异常：${e.message}")
                    }
                    val resolved = outcome.play
                    if (resolved != null) {
                        played = PlayedResult(resolved.url, idx, resolved.referer, resolved.headers, outcome.candidates)
                    } else {
                        reasons.add("$lineName：${outcome.reason}")
                    }
                }
            } else {
                // 非 Mac 自定义站仍走万能解析；Mac 线路走 resolvePlayUrl（含直链验活）
                // v1.0.12：蜘蛛站走 playerContent（parse=1 才走解析接口，parse=0 直播
                // 接播 url/playUrl + header 里的 Referer）。
                val targetUrl: String? = v.playPage
                if (targetUrl.isNullOrEmpty()) {
                    reasons.add("没有可播放的地址")
                } else {
                    // v1.0.75：门前校验同款拿掉（只留上面空地址一条）——
                    // 交给 PageParser.parseUrl 去试，失败原因由解析链给。
                    val outcome = try {
                        val r = PageParser.parseUrl(targetUrl.trim())
                            val u = r.sources.firstOrNull { it.verified }?.url
                                ?: r.sources.firstOrNull()?.url
                            // v1.0.77：其余已验活的直链随结果带给调用方（重试阶梯第一步用）。
                            val cands = r.sources.filter { it.verified }.drop(1).map { it.url }.filter { it != u }.distinct()
                            if (u != null) MacCms.ResolveOutcome(MacCms.ResolvedPlay(u, ""), "", cands)
                            else MacCms.ResolveOutcome(null, "万能解析没找到可播地址")
                        } catch (e: CancellationException) {
                            // v1.0.82：取消不吞（同上蜘蛛分支，见该处注释）。
                            throw e
                        } catch (e: Exception) {
                            MacCms.ResolveOutcome(null, "解析异常：${e.message}")
                        }
                        val resolved = outcome.play
                        if (resolved != null) played = PlayedResult(resolved.url, lineIdx, resolved.referer, resolved.headers, outcome.candidates)
                        else reasons.add(outcome.reason)
                }
            }
            withContext(Dispatchers.Main) {
                if (gen != resolveGeneration) return@withContext
                resolving = false
                resolveJob = null
                val p = played
                val openCast = castAfterResolve
                castAfterResolve = false
                if (p != null) {
                    info = ""
                    // v1.0.45：解析成功不再跳整页播放器——海报区域原地变内嵌播放器。
                    // ep 在这里才改（成功时）：解析中 ep 状态不动，内嵌 PlayerScreen
                    // 的 ep 参数不变，不会与详情页并行解析两次；key 按新集重建播放器。
                    // v1052 part4 P2-03：lineIdx 同步成实际播出的线路——死链顺次
                    // 试线成功在别的线路时，选中线路必须跟过去，否则 epSel 仍按
                    // 旧选中线路夹、恢复失败兜底会误杀正在播的内嵌。
                    ep = epIndex
                    lineIdx = p.lineIdx
                    inlineTarget = p
                    inlineStartMs = startForThisPlay
                    inlineInitialPanel = if (openCast) "cast" else ""
                    inlinePlaying = true
                    inlineEpPlayed = epIndex
                    // v1.0.47 P0-3：已开播本身就是用户选择，断点纠正 effect 不再改集号。
                    userPickedEp = true
                } else {
                    // v1.0.89：详情页只显示一句摘要，完整诊断进日志，
                    // 不再整屏红字（接口跳过/失败原因逐条倒出来）。
                    try {
                        android.util.Log.e(
                            "ResolveDiag",
                            CrashLog.sanitizeUrlsInText(reasons.joinToString("；")),
                        )
                    } catch (_: Exception) {
                    }
                    // v1.0.97：手动选线失败如实报所选线与原因，旧流
                    // 继续播，不静默换回其他线假装切换成功。
                    val pickedIdx = lineIdx
                    if (restoreLineIdxOnFail != null) lineIdx = restoreLineIdxOnFail
                    info = if (manualLineOnly) {
                        val pickedName = remoteLines.getOrNull(pickedIdx)?.from
                            ?.ifEmpty { "线路${pickedIdx + 1}" } ?: "线路${pickedIdx + 1}"
                        "线路「$pickedName」解析失败：${reasons.firstOrNull()?.substringAfter("：") ?: "未知原因"}，未切换，可换其他线路"
                    } else {
                        DiagLog.summarizeResolveFailure(reasons)
                    }
                }
            }
            } finally {
                withContext(Dispatchers.Main + NonCancellable) {
                    if (gen == resolveGeneration) resolving = false
                }
            }
        }
    }

    // v1.0.46：历史解析片入口（autoPlay）——详情拉完（detailDone）即按
    // 断点续播自动开播一次（resolveAndPlay 内按 resumeStartMs 算起播
    // 位置）；只在内嵌还没播、没在解析时触发，解析失败不循环重试。
    // 放 resolveAndPlay 声明之后（Kotlin 本地函数不能先用后定义）。
    // v1.0.56：自动续播判定接回 shouldAutoResume。
    // v1.0.69：“收起播放器”按钮已删，主动收起标记不再有写方，恒传 false。
    LaunchedEffect(autoPlay, detailRefreshDone) {
        if (shouldAutoResume(autoPlay, detailRefreshDone, inlinePlaying, resolving, false)) resolveAndPlay(epSel)
    }

    // v1.0.9：详情页滚动位置按影片 id 存在 ScrollMemory（App 级），
    // 播放页返回时位置不变；换片重开回顶部。
    val detailScrollState = ScrollMemory.detailScroll(id)
    // v1052 part4 P2-01：内嵌打开才滚回顶部，且只认同一组合内 false→true
    // 的跳变——以前 LaunchedEffect(inlinePlaying) 无上一值比较，全屏返回
    // 重挂时 inlinePlaying 由恢复快照初始化为 true、首跑即 scrollTo(0)，
    // 每次全屏返回都被拽回顶部、丢选集区滚动位置。
    var wasInlinePlaying by remember(id) { mutableStateOf(inlineRestore != null) }
    LaunchedEffect(inlinePlaying) {
        if (inlinePlaying && !wasInlinePlaying) detailScrollState.scrollTo(0)
        wasInlinePlaying = inlinePlaying
    }
    // v1.0.46：全屏返回恢复失败的兜底——详情还没拉完时 epSel 会被夹到 1，
    // 内嵌先不挂（等详情拉完、epSel 回到恢复的集再挂）；详情拉完仍对不上
    // （集号真变了）就释放保留的引擎、清掉内嵌态，不让它无画面出声。
    // resolving 时不动（换集中，inlineEpPlayed 还没跟上是正常的）。
    // v1052 part4 P2-03：只在“同一线路下”判失配——换线到集数更少的线路时
    // epSel 会被新线路夹小，旧判定会把正在播的旧流一起杀掉；换线成功时
    // resolveAndPlay 已把 lineIdx 同步成实际播出的线路（见下），那时
    // inlineTarget.lineIdx == lineIdx 才判，不等则是不换线造成的夹小、不杀。
    LaunchedEffect(detailRefreshSucceeded, epSel, resolving, inlinePlaying, lineIdx) {
        if (inlinePlaying && inlineTarget != null && detailRefreshSucceeded && !resolving && inlineTarget?.lineIdx == lineIdx && inlineEpPlayed != epSel) {
            SharedEngineHolder.releaseActiveEngine()
            // v1.0.49：恢复失败时快照还在持有者里（peek 没消费、挂载没发生），
            // 不清会粘到下次进详情页。
            SharedEngineHolder.clearInlineRestore(id)
            inlinePlaying = false
            inlineTarget = null
            inlineEpPlayed = null
        }
    }
    // v1.0.54 A：画中画只留视频（直播页同款口径）——inPip 时外层不再滚动、
    // 只铺黑底；内嵌在播时下面只画播放器（全窗），头图/简介/选集/猜你喜欢
    // 一律不画；未在播时只留黑底。退出小窗后 isInPip 翻回 false，内容原样回来。
    val inPip = PipController.isInPip
    Column(
        if (inPip) mod.fillMaxSize().background(Color.Black)
        else mod.fillMaxSize().verticalScroll(detailScrollState),
    ) {
        // 详情头图：有海报就用 Coil 真加载，没有才用渐变占位（v1.0.1 全是渐变块）
        // v1.0.9 第 7 点第 5 条：正常 App 只有顶部返回 + 系统返回——头图左上
        // 加返回箭头，底部那个“返回”大按钮删掉（三处重复只留两处）。
        val headerPic = normalizePicUrl(remoteDetail?.pic ?: v.pic)
        // v1.0.49：详情头图改横排——左 115dp 竖版海报小图（正方向、Fit
        // 不裁剪），右标题/副标题/简介/主演/导演/线路 pill；下面通栏播放
        // 按钮行。v1.0.48 的竖海报 + 模糊背景彻底去掉；只留左上白色圆形
        // 返回键。v1.0.13 的真实比例探高随固定高头图一并去掉。
        // v1.0.45：内嵌播放中时海报区域原地变成 16:9 竖屏内嵌播放器（复用
        // 同一个 PlayerScreen，embedded=true；手机保持竖屏，不强制横屏）。
        // key 按影片 + 地址 + 线路 + 集：换集/换线路重建播放器（新地址从
        // inlineStartMs 起播，旧引擎释放时按现有规则存断点）；同集同线路
        // 点按不重建。
        // v1.0.46：控制层浮在画面上——顶栏（返回/标题/投屏/画中画/全屏）
        // 与底栏（进度条 + 时间、播放/暂停、下一集、选集、线路、倍速、
        // 画面、字幕）全部是 24dp 图标 + 40dp 热区的小图标按钮（倍速只留
        // 小字“1.0x”），不画大 pill；3 秒无操作自动隐藏，点画面呼出/隐藏；
        // 断点续播从断点位置起播。选集/线路面板点开后浮在画面上，详情页
        // 下方的选集网格照旧保留，两处都能换（线路 chip 已随新版式删掉，
        // 线路只在播放器里换）。
        val inlineTargetSnapshot = inlineTarget
        // v1.0.54 A：画中画显示模式（纯函数 detailPipMode）——PLAYER_ONLY 时
        // 下面只画播放器（全窗），BLACK 时什么都不画，FULL 时走老路。
        val pipMode = detailPipMode(inPip, inlinePlaying && inlineTargetSnapshot != null && inlineEpPlayed == epSel)
        // v1.0.46：恢复的集必须与当前选集对得上才挂内嵌——详情还没拉完时
        // epSel 会被夹到 1，对不上就先显示海报（等详情拉完再挂；见上面
        // 的恢复失败兜底 effect，拉完仍对不上才释放引擎）。
        if (inlinePlaying && inlineTargetSnapshot != null && inlineEpPlayed == epSel) {
            Column(if (pipMode == DetailPipMode.PLAYER_ONLY) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
            key(id, inlineTargetSnapshot.url, inlineTargetSnapshot.lineIdx, epSel) {
                // v1.0.49：内嵌真正挂载时才消费恢复快照——全屏退出处置发生在
                // 新屏挂载之前（Compose 先组合新屏、后销毁旧屏 effect，处置
                // 在 applyChanges 里跑、挂载 effect 在 commit 后跑），挂载前
                // 消费会让处置看不到待恢复快照而 RELEASE 引擎（回程真重载根因，
                // 见 NOTES §42）；挂载后消费，之后再退出时处置靠 hasOtherOwner
                // （内嵌是拥有者）仍 RETAIN。
                LaunchedEffect(Unit) { SharedEngineHolder.takeInlineRestore(id) }
                PlayerScreen(
                    // v1.0.54 A：小窗里播放器铺满全窗（窗口本身就是视频比例，
                    // pipAspectRatio 在 enterPip 时已按视频原始尺寸定好）；
                    // 平时保持 16:9 内嵌。
                    if (pipMode == DetailPipMode.PLAYER_ONLY) Modifier.fillMaxSize()
                    else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(24.dp)).background(Color.Black),
                    v, epSel, inlineStartMs, inlineTargetSnapshot.url,
                    sourceApi = detailSourceApi,
                    sourceName = detailSourceName,
                    lineIdx = inlineTargetSnapshot.lineIdx,
                    initialReferer = inlineTargetSnapshot.referer,
                    initialHeaders = inlineTargetSnapshot.headers,
                    // v1.0.77：本次解析嗅探到的其它直链（重试阶梯第一步用）。
                    initialCandidates = inlineTargetSnapshot.candidates,
                    initialPanel = inlineInitialPanel,
                    embedded = true,
                    // v1.0.70 (4)：总时长读出后回填 inlineDurMs（播放中下方
                    // 片名信息行里的片长），见上面 inlineDurMs 的声明。
                    onDurationKnown = { inlineDurMs = it },
                    // v1.0.48 修 1：把内嵌屏当时的 PlayTarget 传给
                    // goFullscreenFromInline，不再用 inlineTargetSnapshot
                    //（attemptSwitch 换源后快照是旧地址，见 NOTES §41 真因 1）。
                    onRequestFullscreen = { target, posMs, durMs ->
                        goFullscreenFromInline(target, posMs, durMs, openCast = false, startLandscape = true)
                    },
                    onBack = onBack,
                    onEpChange = { n, li ->
                        // v1.0.45：内嵌里下一集/选集面板/换线切集——只改线路下标、
                        // 解析新集（成功时才改 ep，见 resolveAndPlay），不跳页。
                        // v1.0.97：手动操作不被 resolving 守卫吞掉——以前
                        // 解析中点换线/选集直接丢弃，看着像没换；manual
                        // 立即打断在途解析按新选择重解，旧结果代次丢弃。
                        userPickedEp = true
                        lineIdx = li
                        resolveAndPlay(n, manual = true)
                    },
                    originalVideoId = id,
                )
            }
            } // v1052：内嵌 Column 闭合
        } else if (pipMode == DetailPipMode.FULL) {
        // v1.0.78 B 组（FongMi activity_video.xml）：顶部 220dp 黑色视频区
        // （FongMiVideoHeight），海报满幅 Crop 垫底 + 中央 48dp 圆形播放键
        // （shape_control：黑 30% 圆底 FongMiScrim30；点按即播当前选集，
        // 与 v1.0.69 点海报即播同一路 resolveAndPlay）；顶栏沿 FongMi
        // view_control_vod 顶栏排布：左返回 48dp，右投屏/收藏各 48dp、
        // 白图标（播放前收藏/投屏的入口，播后走播放器顶栏）。
        // v1052 横排头图（120dp 海报 + 右栏标题/三玻璃圆钮）与头图下方
        // 通栏简介已删：字段改按 FongMi 顺序排在视频区下方（见下内容列），
        // 简介进“简介”小节。
        // 海报加载沿用旧逻辑（AsyncImage + 占位垫底、Referer 三档降级、
        // @-后缀显式头；失败只留黑底 + 底部重试文案，不再占满 PosterFailed
        // 的 errorContainer 色块——点按重试仍在）。
        val (cleanHeaderPic, headerPicHeaders) = remember(headerPic) { stripPicUrlSuffixes(headerPic) }
        val headerExplicitReferer = headerPicHeaders["Referer"].orEmpty()
        var headerFailed by remember(cleanHeaderPic) { mutableStateOf(false) }
        var headerRetryTick by remember(cleanHeaderPic) { mutableStateOf(0) }
        var headerRefererAttempt by remember(cleanHeaderPic) { mutableStateOf(0) }
        Box(
            Modifier.fillMaxWidth().height(FongMiVideoHeight)
                .background(Color.Black)
                .clickable { if (epNames.isNotEmpty()) resolveAndPlay(epSel) },
        ) {
            if (cleanHeaderPic.isNotEmpty() && !headerFailed) {
                key(cleanHeaderPic, headerRetryTick, headerRefererAttempt) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(cleanHeaderPic)
                            .withPicExtraHeaders(headerPicHeaders)
                            .withPosterReferer(cleanHeaderPic, v.picReferer, headerRefererAttempt, headerExplicitReferer)
                            .size(Size(720, 440))
                            .memoryCacheKey(normalizedPosterCacheKey(cleanHeaderPic))
                            .diskCacheKey(normalizedPosterCacheKey(cleanHeaderPic))
                            .diskCachePolicy(CachePolicy.ENABLED)
                            .crossfade(120)
                            .build(),
                        contentDescription = v.title,
                        contentScale = ContentScale.Crop,
                        onError = {
                            val hasNext = headerExplicitReferer.isEmpty() &&
                                posterRefererAttempt(cleanHeaderPic, v.picReferer, headerRefererAttempt + 1) != null
                            Repo.recordPosterError(cleanHeaderPic, it.result.throwable, headerRefererAttempt, !hasNext)
                            if (hasNext) headerRefererAttempt++ else headerFailed = true
                        },
                        onSuccess = { headerFailed = false },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // 中央 48dp 圆形播放键（预览 .bigplay.vglass：深色玻璃圆钮）。
            Box(
                Modifier.align(Alignment.Center).size(FongMiPlayIconSize)
                    .clip(CircleShape)
                    .background(VideoGlassFill)
                    .border(1.dp, VideoGlassBorder, CircleShape)
                    .clickable { if (epNames.isNotEmpty()) resolveAndPlay(epSel) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.PlayArrow, "播放第 $epSel 集",
                    tint = FongMiTextWhite.copy(
                        alpha = if (resolving || detailLoading || epNames.isEmpty()) 0.4f else 1f,
                    ),
                    modifier = Modifier.size(24.dp),
                )
            }
            if (headerFailed) {
                Text(
                    "图片加载失败，点按重试",
                    color = FongMiTextWhite, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                        .clickable { headerRetryTick++; headerFailed = false; headerRefererAttempt = 0 },
                )
            }
            // 顶栏：返回（左）/ 投屏 + 收藏（右），各 48dp、白图标；钮是深色玻璃圆
            // （预览 .vbtn.vglass），不再是透明底直接压在海报上。
            Row(
                Modifier.fillMaxWidth().align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(FongMiControlIconSize)
                        .clip(CircleShape).background(VideoGlassFill)
                        .border(1.dp, VideoGlassBorder, CircleShape),
                ) {
                    Icon(Icons.Filled.ArrowBack, "返回", tint = FongMiTextWhite)
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        if (!resolving) {
                            castAfterResolve = true
                            resolveAndPlay(epSel)
                        }
                    },
                    modifier = Modifier.size(FongMiControlIconSize)
                        .clip(CircleShape).background(VideoGlassFill)
                        .border(1.dp, VideoGlassBorder, CircleShape),
                ) {
                    Icon(
                        AppIcons.Cast, "投屏",
                        tint = FongMiTextWhite.copy(alpha = if (resolving) 0.4f else 1f),
                    )
                }
                IconButton(
                    onClick = { Repo.toggleFav(id, v.title, v.pic) },
                    modifier = Modifier.size(FongMiControlIconSize)
                        .clip(CircleShape).background(VideoGlassFill)
                        .border(1.dp, VideoGlassBorder, CircleShape),
                ) {
                    Icon(
                        if (fav) Icons.Filled.Favorite else AppIcons.FavoriteOutlined,
                        if (fav) "已收藏，点一下取消" else "收藏",
                        tint = FongMiTextWhite,
                    )
                }
            }
        }
        } // v1.0.78 B 组：视频区闭合——内嵌播放中时上面那块是播放器不是视频区
        // v1.0.54 A：画中画只留视频——上面已画完播放器（PLAYER_ONLY）或黑底
        // （BLACK），选集/猜你喜欢一律不画，直接截断（直播页同款 return@Column）。
        if (pipMode != DetailPipMode.FULL) return@Column
        // v1.0.78 B 组（FongMi activity_video.xml）：视频区下方曾有一条 4dp
        // 黑渐变阴影条（@drawable/shadow）；v1.0.82 玻璃：阴影一律 0，删掉，
        // 视频区与下方内容直接相接（预览详情屏无此阴影条）。
        // v1.0.78 B 组（FongMi activity_video.xml）：视频区下方字段按原版
        // 顺序与字阶：片名 20sp 最多 3 行、备注、站源、年份/地区/类型、
        // 导演、演员各 14sp，间距 8dp、左右边距 16dp（FongMiPagePadding，
        // 内容列本身已给）；播中/未播同一套字段（FongMi 滚动内容不随播放变）。
        // v1.0.70 (4) 的播中片名信息块（playingTitleInfoLine）已删——片名
        // 与状态已由这套字段覆盖，选集 pill 标出正在播的集。
        Column(Modifier.padding(horizontal = 16.dp)) {
        val pal = LocalFongMi.current
        // v1.0.82 玻璃：信息收进玻璃卡（预览详情屏第一张卡：片名/备注/
        // 站源/年份·地区·类型/导演/演员）。
        Column(
            Modifier.fillMaxWidth().padding(top = 16.dp)
                .glassSurface(RoundedCornerShape(GlassCardRadius))
                .padding(16.dp),
        ) {
            Text(
                v.title, fontSize = FongMiDetailNameSize,
                color = pal.text,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            if (v.status.isNotEmpty()) {
                Text(
                    v.status, fontSize = FongMiBodySize, color = pal.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (detailSourceName.isNotEmpty()) {
                Text(
                    "站源：$detailSourceName", fontSize = FongMiBodySize, color = pal.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            // 年份/地区/类型：有哪项写哪项（FongMi other 行：“年份：2022
            // 地區：台灣 類型：科幻”；类型取 genre，v.type 是分类）。
            val otherParts = listOfNotNull(
                v.year.takeIf { it > 0 }?.let { "年份：$it" },
                v.region.trim().ifEmpty { null }?.let { "地区：$it" },
                v.genre.trim().ifEmpty { null }?.let { "类型：$it" },
            )
            if (otherParts.isNotEmpty()) {
                Text(
                    otherParts.joinToString(" "), fontSize = FongMiBodySize, color = pal.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            remoteDetail?.let { d ->
                if (d.director.isNotEmpty()) {
                    Text(
                        "导演：${d.director}", fontSize = FongMiBodySize, color = pal.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                if (d.actor.isNotEmpty()) {
                    Text(
                        "演员：${d.actor}", fontSize = FongMiBodySize, color = pal.text,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
        if (detailLoading) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("正在加载线路…", fontSize = 13.sp)
            }
        }
        // v1.0.82 玻璃：线路 + 选集收进一张玻璃卡（预览详情屏第二张卡）；
        // 两节都没有时整张卡不画，不占位。
        if (lineNames.isNotEmpty() || epNames.size > 1) {
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .glassSurface(RoundedCornerShape(GlassCardRadius))
                .padding(16.dp),
        ) {
        // v1.0.78 B 组：线路小节（FongMi detail_flag“线路”16sp + 横向
        // flag 列表；有线路才画）。
        // v1.0.85：点线路即按当前集解析播放（用户点 4K 线期待直接播，
        // 以前未播时只改选中、画面仍黑底播放钮）；解析中点线立即打断
        // 在途解析按新线重解（manual 代次）。
        if (lineNames.isNotEmpty()) {
            val onPickLine: (Int) -> Unit = { idx ->
                val prevLineIdx = lineIdx
                lineIdx = idx
                // v1.0.97：手动选线真换——只解析所选线，失败如实
                // 报错保留旧流，不顺试其他线播回去。
                // v1.0.116：同集换线保留当前进度（InlineHandover 快照，
                // 不等 history 落盘），失败恢复原线路下标。
                val keepPos = if (inlinePlaying && inlineEpPlayed == epSel) {
                    InlineHandover.positionFor(id, epSel)?.takeIf { it > 0L }
                } else null
                resolveAndPlay(
                    epSel, startMsOverride = keepPos, manual = true,
                    manualLineOnly = true, restoreLineIdxOnFail = prevLineIdx,
                )
            }
            Text(
                "线路", fontSize = FongMiSectionSize, color = pal.text,
            )
            val lineRowState = rememberLazyListState()
            LaunchedEffect(lineIdx, lineNames) {
                if (lineIdx in lineNames.indices) {
                    // 实时滚到被选线路，负偏移让它离左缘留一段准确落位。
                    runCatching { lineRowState.animateScrollToItem(lineIdx, -160) }
                }
            }
            LazyRow(
                state = lineRowState,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(lineNames.size) { idx ->
                    FongMiChip(lineNames[idx], selected = idx == lineIdx) { onPickLine(idx) }
                }
            }
        }
        // v1.0.69：单集（含电影）整个选集区不显示（集数 ≤ 1 时连“正片”pill
        // 也不用显示，播放入口是视频区中央播放键）；条件渲染、不占位，
        // 下面内容直接顶上来。连续剧（> 1 集）照旧。
        // v1.0.78 B 组：选集白卡已拆（FongMi 选集列表没有卡底）；标题行按
        // FongMi activity_video.xml：“选集”16sp + 倒序钮 20dp（marginStart
        // 8dp）+ 更多钮（右端）；“正序/倒序”文字已删，只留倒序图标。
        // 更多钮 = 展开/收起切换（FongMi 更多开选集弹窗；咱们的展开 FlowRow
        // 是既有行为，不另起弹窗）；展开态标题行仍出“收起”。
        if (epNames.size > 1) {
        // v1.0.37：静态稿选集标题行已按 FongMi 重排（见上）。
        // v1.0.82 玻璃：选集是卡内第二节，有线路时与线路隔 16dp（预览
        // .d-sec margin-top:16px），没线路时它是卡内首节、不另留空。
        Row(Modifier.fillMaxWidth().padding(top = if (lineNames.isNotEmpty()) 16.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("选集", fontSize = FongMiSectionSize, color = pal.text)
            Icon(
                FongMiReverseIcon, if (epDesc) "正序" else "倒序",
                tint = pal.text,
                modifier = Modifier.padding(start = 8.dp).size(20.dp)
                    .clickable { epDesc = !epDesc },
            )
            Spacer(Modifier.weight(1f))
            if (epExpanded) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { epExpanded = false }.padding(4.dp),
                ) {
                    Text(
                        "收起",
                        color = LocalGlass.current.sub, fontSize = 12.sp,
                    )
                    Icon(
                        Icons.Filled.KeyboardArrowUp, "收起",
                        tint = LocalGlass.current.sub, modifier = Modifier.size(16.dp),
                    )
                }
            }
            Icon(
                AppIcons.MoreVert, if (epExpanded) "收起选集" else "更多选集",
                tint = pal.text,
                modifier = Modifier.size(24.dp)
                    .clickable { epExpanded = !epExpanded },
            )
        }
        // v1.0.15 阶段 7：选集每 50 集分组 + 正序/倒序（只在超过 50 集时
        // 出现；50 集以下保持原样）。倒序是把全部集倒过来再分组，药丸
        // 编号仍是真实集号（点第 100 集就是第 100 集，不是倒数第 1 集）。
        val orderedEps: List<Pair<Int, String>> = remember(epNames, epDesc) {
            orderedEpisodeNumbers(epNames.size, epDesc).map { it to epNames[it - 1] }
        }
        val epGroups = remember(epNames, epDesc) {
            val ranges = episodeGroupRanges(epNames.size).let { if (epDesc) it.reversed() else it }
            ranges.map { range -> orderedEps.filter { it.first in range } }
        }
        val groupIdx = epGroup.coerceIn(0, (epGroups.size - 1).coerceAtLeast(0))
        val shownEps = epGroups.getOrNull(groupIdx).orEmpty()
        // v1.0.47 P1-3：选集分组跟随选中集——断点集在第二组及以后时，
        // 网格还显示第一组、选中药丸不可见；epSel 变化时把 epGroup 设到
        // epSel 所在组（找不到时保持原值）。用户手动切分组浏览时 epSel
        // 不变，不会被拽回。key 里另加 epDesc：正倒序切换会反转分组顺序，
        // 不加它时切完正倒序仍停在旧下标的组、选中集又不可见。
        LaunchedEffect(epSel, epNames.size, epDesc) {
            val idx = episodeGroupIndexFor(epSel, epGroups)
            if (idx >= 0) epGroup = idx
        }
        if (epNames.size > 50) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                epGroups.forEachIndexed { gi, g ->
                    val lo = g.minOf { it.first }
                    val hi = g.maxOf { it.first }
                    // v1.0.78 B 组：分组 chip 与选集 pill 同款 FongMiChip。
                    FongMiChip("$lo–$hi 集", selected = gi == groupIdx) { epGroup = gi }
                }
            }
        }
        // v1.0.8 / v1.0.43 P1-12 / v1.0.45：点集数直接播（选中 + 开播一次
        // 完成）；解析中只改选中、记 pending，解析结束自动补播；ep 不在这里
        // 改——解析成功后 resolveAndPlay 里才改。收起/展开两态共用同一路。
        // v1.0.13：有断点的那集画进度条（progress），一眼认出“上次看到这集”；
        // 点它就是断点续播（startMs 逻辑在 MainActivity 的 onPlay 里，按集数取位置）。
        val onPickEp: (Int) -> Unit = { n ->
            userPickedEp = true
            resolveAndPlay(n, manual = true)
        }
        val progFor: (Int) -> Float? = { n ->
            if (resumeHist != null && resumeHist.ep == n && resumeHist.durMs > 0) {
                resumeHist.posMs.toFloat() / resumeHist.durMs
            } else null
        }
        // v1.0.55：选集收起横滑 + 展开（用户 2026-12-09 21:27 已批预览）——
        // 收起态默认一行横滑（LazyRow）；展开态全部集数流式排布（FlowRow），
        // pill 按内容宽，长集名完整显示、不再切成“...”。
        // v1.0.80：行尾“展开”药丸删掉（用户要求：标题行右上角 ⋮ 已是展开/
        // 收起切换，药丸多余）；收起态只剩 LazyRow 横滑。
        // >50 集时分组 chip 保留，展开显示当前分组的全部集数（同样自适应宽）。
        // v1.0.54 的 episodeGridColumns 随网格一起删，不留两套排布逻辑；
        // 播放器里的选集面板不动。
        val epRowState = rememberLazyListState()
        LaunchedEffect(shownEps, epSel) {
            val idx = episodeScrollIndex(shownEps, epSel)
            if (idx >= 0) runCatching { epRowState.animateScrollToItem(idx, -160) }
        }
        if (!epExpanded) {
            LazyRow(
                state = epRowState,
                // v1.0.70：clipToBounds——LazyRow 默认不把内容裁剪到自身边界，
                // 横滑到边缘时半个 pill 会按完整宽度画出右边界；裁剪后半个 pill
                // 在行边缘即被切断。
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).clipToBounds(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(shownEps, key = { it.first }) { (n, name) ->
                    // v1.0.78 B 组：选集 pill 改 FongMiChip（shape_item，
                    // 与线路 chips 同款）。
                    FongMiChip(name, selected = n == epSel, progress = progFor(n)) { onPickEp(n) }
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                shownEps.forEach { (n, name) ->
                    FongMiChip(name, selected = n == epSel, progress = progFor(n)) { onPickEp(n) }
                }
            }
        }
        } // v1.0.69：单集不画选集区闭合
        } // v1.0.82 玻璃：线路 + 选集卡闭合
        } // v1.0.82 玻璃：线路/选集卡外层条件闭合
        if (info.isNotEmpty()) {
            Text(info, color = if (resolving) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f) else MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
        }
        // v1.0.9 第 7 点第 6 条：断点续播——上次看到第几集的哪个位置，
        // 点那集从那里继续（不是每次都从 0 开始）。位置由播放页退出时
        // 存进观看历史（带集数，见 Repo.saveHistory），MainActivity 里
        // 进播放页时按集数取出来当 startMs。
        // v1.0.13：文案改成“点第 X 集继续播放”（立即播放按钮已删，旧文案
        // 就错了）；提示只在选中的就是断点那集时出现——打开页默认就选中
        // 断点那集，所以一打开就显示，不用先点药丸。
        if (resumeHist != null && resumeHist.ep == epSel) {
            Text(
                "上次看到第${resumeHist.ep}集 ${fmt(resumeHist.posMs)} / ${fmt(resumeHist.durMs)}，点第${resumeHist.ep}集继续播放",
                color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        // v1.0.78 B 组：简介小节（FongMi detail_content“简介”16sp +
        // content 14sp 最多 3 行、行距 +4dp；原在头图行下方通栏，现按
        // FongMi 顺序移到选集之后）。展开/收起沿用旧逻辑（descExpanded，
        // 顶层状态）；小节标题与正文间距 8dp（FongMi content marginTop）。
        // v1.0.82 玻璃：简介收进玻璃卡（预览详情屏第三张卡）。
        if (v.desc.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .glassSurface(RoundedCornerShape(GlassCardRadius))
                .padding(16.dp),
        ) {
            Text(
                "简介", fontSize = FongMiSectionSize, color = pal.text,
            )
            Text(
                v.desc, fontSize = FongMiBodySize, lineHeight = 18.sp,
                color = pal.text,
                maxLines = if (descExpanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp),
            )
            if (v.desc.length > 120) {
                TextButton(onClick = { descExpanded = !descExpanded }) {
                    Text(
                        if (descExpanded) "收起" else "展开",
                        fontSize = 13.sp,
                        color = pal.text,
                    )
                }
            }
        }
        } // v1.0.82 玻璃：简介卡闭合
        // v1.0.13 第 5 点：底部的“立即播放 + 收藏”一行删掉——点集数就是
        // 直接播，立即播放是重复功能；收藏在播放按钮旁边（v1.0.18，
        // 海报右上角星标已删）。
        // 删后这一行不留空，布局收紧（下面只剩 24dp 底边距）。
        // v1.0.9 第 7 点第 5 条：底部“返回”大按钮删掉——正常 App 只有顶部
        // 返回（头图左上箭头）+ 系统返回，三处重复只留两处。
        // v1.0.18：猜你喜欢——同类型影片（Repo.remoteVideos 里同 type、
        // 排除本片，取 6 部；没有就不画卡片，绝不回退演示片，见下）。
        // v1052 part7 P2-02：similar 用 derivedStateOf 缓存——以前每次重组都
        // filter + distinctBy 全表；影片/类型不变时复用。
        // v1.0.47 P1-4：第二道防线——similar 按 id 去重（源站列表本身含
        // 重复条目时，行 key 即使加下标也不会闪退，但去重后不重复显示）。
        // v1.0.69 审计：去掉演示片回退——Repo.videos 就是 DEMO_VIDEOS，
        // 远程同类为空时旧代码会把演示片顶进“猜你喜欢”（v1.0.66 已记为
        // 已知限制；与 v1.0.47 P0-1 首屏不再静默回退演示片同款问题）。
        // 无同类远程影片时 similar 为空，下面的 isNotEmpty 守卫直接不画卡片。
        // v1.0.70：改个性化排序（rankSimilarVideos：本片同 type +10、用户历史
        // 里候选 type 的观看亲密度（频次 + 新近度，上限 20）+ 与本片同 genre +3，
        // 排除已看过的片子；历史为空或老记录全无 type 时退化为旧版同 type 原顺序），
        // 并改两排网格展示（每排 3 张、共 6 张一屏可见，不再横滑藏一半）。
        val similar by remember(v.type, v.id) {
            derivedStateOf {
                Repo.rankSimilarVideos(v, Repo.remoteVideos, Repo.history.values)
            }
        }
        if (v.type.isNotEmpty() && similar.isNotEmpty()) {
        // v1.0.82 玻璃：猜你喜欢收进玻璃卡（与简介同款；预览详情屏只画了
        // 前三张卡，猜你喜欢按同一套语言收卡，不留扁平段）。
        Column(
            Modifier.fillMaxWidth().padding(top = 12.dp)
                .glassSurface(RoundedCornerShape(GlassCardRadius))
                .padding(16.dp),
        ) {
            // v1.0.78 B 组：白卡已拆（FongMi quick 列表没有卡底、没有小节
            // 标题，左右边距 8dp；标题“猜你喜欢”16sp 是咱们既有的小节
            // label，保留）；两排 3×2 网格保留（v1.0.70）。v1.0.82 玻璃：
            // 白卡不回，但按预览语言收进玻璃卡（见上）。
            Text(
                "猜你喜欢", fontSize = FongMiSectionSize, color = pal.text,
            )
            // v1.0.81：网格与标题间距 8dp，与线路/选集/简介三块的标题→
            // 内容间距一致（以前 2dp，网格贴标题太紧、留白不匀）。
            Column(Modifier.padding(top = 8.dp)) {
                similar.chunked(3).forEach { row ->
                    PosterRow(row, onOpen = { onOpenDetail(it) })
                }
            }
        }
        } // v1.0.82 玻璃：猜你喜欢卡闭合
        Spacer(Modifier.height(24.dp))
        } // 内层内容 Column（v1.0.37：头图全幅，以下内容 16dp 边距）
    }
}
