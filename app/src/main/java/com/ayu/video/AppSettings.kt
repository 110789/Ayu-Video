package com.ayu.video

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.datastore.preferences.core.MutablePreferences

/**
 * v1.0.15 阶段 2/7：设置存 DataStore Preferences（改完立即生效，界面层
 * collectAsState 订阅，不重启）。旧的源/收藏/历史/缓存等数据仍在
 * SharedPreferences（Store.kt），不迁移，避免丢用户数据。
 *
 * 注意：DataStore 首次读是异步的——界面先用缺省值（跟随系统）
 * 画第一帧，读到持久值后 StateFlow 更新、界面实时纠正，不重启。
 * v1.0.18：动态取色已删（见 Theme.kt），只剩跟随系统 / 浅色 / 深色。
 */

enum class ThemeMode { SYSTEM, LIGHT, DARK }

// v1.0.71 ⑦：解码方式三档（默认自动）——v1.0.32 删掉的那套是死开关
//（播放器与 Engines 从不读它），本版重建的 plumbing 是活的：
// PlayerScreen 选引擎读它（软解跳过系统内核），Exo 的
// DecodeModeSelector 每次解码器初始化时读它（见 ExoEngine.kt）。
enum class DecodeMode { AUTO, HARDWARE, SOFTWARE }

/** v1.0.71 ⑦：解码方式的设置页文案（纯函数，可单测）。 */
fun decodeModeLabel(mode: DecodeMode): String = when (mode) {
    DecodeMode.AUTO -> "自动"
    DecodeMode.HARDWARE -> "硬解"
    DecodeMode.SOFTWARE -> "软解"
}

// v1.0.78：第四档核心已移除（用户 2026-12-10 23:52 决定）——核心只剩
// 自动/系统/Exo 三档。
enum class EngineMode { AUTO, SYSTEM, EXO }

/** v1.0.71 ⑧：播放器核心的设置页文案（纯函数，可单测）。 */
fun engineModeLabel(mode: EngineMode): String = when (mode) {
    EngineMode.AUTO -> "自动"
    EngineMode.SYSTEM -> "系统"
    EngineMode.EXO -> "Exo"
}

// v1.0.81：后台播放三档（默认后台音频）——以前固定画中画（按 Home 就进
// 小窗），用户要求能选：画中画 / 后台音频（只留声音、不弹悬浮窗）/
// 关闭（离开就停）。PlayerScreen 的离开路径（onLeaveHint、ON_PAUSE/
// ON_STOP 守卫、全屏返回）读它；默认不是画中画。
enum class BackgroundMode { PIP, AUDIO, OFF }

/** v1.0.81：后台播放档位的设置页文案（纯函数，可单测）。 */
fun backgroundModeLabel(mode: BackgroundMode): String = when (mode) {
    BackgroundMode.PIP -> "画中画"
    BackgroundMode.AUDIO -> "后台音频"
    BackgroundMode.OFF -> "关闭"
}

/** v1.0.81：离开播放器时的行为（纯函数，可单测）——画中画进小窗、后台
 * 音频只留声音（不进小窗也不停）、关闭就停。 */
enum class BackgroundLeaveAction { ENTER_PIP, KEEP_AUDIO, STOP }

fun backgroundLeaveAction(mode: BackgroundMode): BackgroundLeaveAction = when (mode) {
    BackgroundMode.PIP -> BackgroundLeaveAction.ENTER_PIP
    BackgroundMode.AUDIO -> BackgroundLeaveAction.KEEP_AUDIO
    BackgroundMode.OFF -> BackgroundLeaveAction.STOP
}

// v1.0.47 P2-11：DataStore 损坏处理——settings.preferences_pb 写一半
//（断电）时按空偏好重建，不让 collect 直接抛错、设置永久停在缺省值；
// 损坏记一条 logcat（DiagLog 只有分类函数、没有写日志的入口，
// 记在这里；关于页不显示，见 DiagLog.kt 的 P2-13 已知脆弱）。
private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { e ->
        Log.w("AppSettings", "settings DataStore corrupted, rebuilding empty: ${e.message}")
        emptyPreferences()
    },
)

object AppSettings {
    private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
    // 阶段 7 预留键（界面缩放），阶段 2 不画 UI，先占位。
    private val KEY_UI_SCALE = floatPreferencesKey("ui_scale")
    // 阶段 3 播放设置键（阶段 7 的设置页 UI 再画，播放器先读缺省/已存值）。
    private val KEY_PLAY_SPEED = floatPreferencesKey("play_speed")
    private val KEY_PLAY_ASPECT = stringPreferencesKey("play_aspect")
    private val KEY_PLAY_AUTO_NEXT = booleanPreferencesKey("play_auto_next")
    // v1.0.77：自动换线路/换源开关（TVBoxOS AUTO_SWITCH_LINE 同款，默认开）。
    private val KEY_PLAY_AUTO_SWITCH_LINE = booleanPreferencesKey("play_auto_switch_line")
    private val KEY_PLAY_REMEMBER = booleanPreferencesKey("play_remember_progress")
    private val KEY_PLAY_SKIP = intPreferencesKey("play_skip_seconds")
    // v1.0.71 ⑦：解码方式（存 DecodeMode.name，默认自动）。
    private val KEY_PLAY_DECODE_MODE = stringPreferencesKey("play_decode_mode")
    // v1.0.71 ⑧：播放器核心（存 EngineMode.name，默认自动）。
    private val KEY_PLAY_ENGINE_MODE = stringPreferencesKey("play_engine_mode")
    // v1.0.81：后台播放档位（存 BackgroundMode.name，默认后台音频，
    // 不是画中画；旧存量没有这项，读不到即默认）。
    private val KEY_BACKGROUND_MODE = stringPreferencesKey("background_mode")

    // v1.0.15 阶段 4：JS 扩展开关（默认关，阶段 7 的设置页再画 UI 与确认弹窗）。
    private val KEY_JS_ENABLED = booleanPreferencesKey("js_enabled")

    // v1.0.61：Python 蜘蛛开关（默认开——py 蜘蛛与 jar 蜘蛛同级，
    // 默认可用；关时不启动解释器、不加载任何 py 蜘蛛，py 站显示未启用）。
    private val KEY_PY_ENABLED = booleanPreferencesKey("py_enabled")
    private val KEY_NODE_ENABLED = booleanPreferencesKey("node_enabled")
    // v1.0.106：模块源清单地址（可配置，默认空=未配置）+ Thunder 开关。
    private val KEY_THUNDER_ENABLED = booleanPreferencesKey("thunder_enabled")
    private val KEY_MODULE_AUTO_CHECK = booleanPreferencesKey("module_auto_check")
    private val KEY_UPSTREAM_URLS = stringPreferencesKey("upstream_urls")

    // v1.0.71 S4：慢 DNS 竞速 DoH 开关（默认开；关时 AppDns 回到旧行为：
    // 系统 DNS 慢只异步预热、失败才同步回退 DoH）。
    private val KEY_DOH_RACE = booleanPreferencesKey("doh_race_enabled")

    // v1.0.80：DoH 服务商选择（存 DohProvider.id；默认阿里，保住 v1.0.79
    // 之前的实际行为；未知存值归一化到阿里）。
    private val KEY_DOH_PROVIDER = stringPreferencesKey("doh_provider")

    // v1.0.16 P0-3：scope 原来是 Dispatchers.Main.immediate——这个 scope
    // 只做 dataStore.edit 持久化（DataStore 线程安全；各 setter 都是先同步
    // 改 StateFlow 再 launch，界面行为不变），没必要占主线程；而且 Main
    // dispatcher 在 JVM 单元测试里不存在，AppSettings 的开关往返测试根本
    // 跑不起来。改成 Default，行为不变、测试可跑。
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // v1.0.85：写盘串行队列——以前每次 persistEdit 都在 Default 多线程
    // launch，连点循环设置（如跳过片头片尾连点到 300 秒）时各次
    // ds.edit 的执行顺序不保证，旧值可能后落盘、collect 再把旧值回写
    // 界面，值就像自己变来变去、最终还可能停在中间值。写盘改单线程
    // FIFO（limitedParallelism(1)），setter 调用顺序即落盘顺序；init 的
    // collect 仍走 scope，不占这条队列（占了会把写盘全堵死）。
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val persistScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default.limitedParallelism(1),
    )
    @Volatile
    private var dataStore: DataStore<Preferences>? = null

    // v1.0.101：初始化竞态串行队列——init 前/初始化中的 setter 与
    // init 的待写入补写、collect 启动全部排进同一条 persistScope
    // FIFO：补写任务先入队，collect 等它完成才启动；此后 setter
    // 的写盘也按调用顺序落盘，collect 的首帧不会再用旧值覆盖
    // init 前刚改的内存值。
    private val dataStoreReady =
        kotlinx.coroutines.CompletableDeferred<DataStore<Preferences>>()

    /** 持久化一次设置：一律进 persistScope 串行队列；init 前的写
     * 在队列里等 dataStoreReady（init 完成）后按序落盘，不再走
     * pendingEdits 旁路（旁路补写与直写之间没有顺序保证）。 */
    private fun persistEdit(write: (MutablePreferences) -> Unit) {
        persistScope.launch {
            try {
                val ds = dataStoreReady.await()
                ds.edit { write(it) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w("AppSettings", "settings persist failed: ${e.message}")
            }
        }
    }

    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _uiScale = MutableStateFlow(1.0f)
    val uiScale: StateFlow<Float> = _uiScale.asStateFlow()

    /** 阶段 3：默认倍速（0.5/0.75/1.0/1.25/1.5/2.0/3.0，见 PlayerScreen.SPEEDS）。 */
    private val _playSpeed = MutableStateFlow(1.0f)
    val playSpeed: StateFlow<Float> = _playSpeed.asStateFlow()

    /** 阶段 3：默认画面比例（v1.0.21：原始尺寸/铺满屏幕/拉伸铺满/16:9/4:3/21:9，
     * 见 PlayerScreen.ASPECTS；旧存量“裁剪铺满”/“9:16”读到时映射到新名字）。 */
    private val _playAspect = MutableStateFlow("原始尺寸")
    val playAspect: StateFlow<String> = _playAspect.asStateFlow()

    /** v1052 part5 P2-12：画面比例合法值表（与 PlayerScreen.ASPECTS 同一套
     * 6 个选项；归一化收到数据层，PlayerScreen 反过来调这里）。 */
    val PLAY_ASPECTS = listOf("原始尺寸", "铺满屏幕", "拉伸铺满", "16:9", "4:3", "21:9")

    /** 旧存量迁移：v1.0.19 及以前存的“裁剪铺满”/“9:16”映射到新名字，
     * 不在新表里的值回落到“原始尺寸”。（原 PlayerScreen.normalizeAspect，
     * v1052 part5 P2-12 移到数据层——数据层不再依赖 UI 层。） */
    fun normalizeAspect(mode: String): String = when (mode) {
        "裁剪铺满" -> "铺满屏幕"
        "9:16" -> "原始尺寸"
        else -> mode
    }.takeIf { it in PLAY_ASPECTS } ?: "原始尺寸"

    /** v1.0.71 ⑦：解码方式归一化——存量/脏值（null、空串、非法名字）
     * 一律回落到自动；写侧 setPlayDecodeMode 只写枚举名，读盘侧也
     * 经这里归一化，双保险。 */
    fun normalizeDecodeMode(raw: String?): DecodeMode = try {
        if (raw.isNullOrBlank()) DecodeMode.AUTO else DecodeMode.valueOf(raw)
    } catch (_: Exception) {
        DecodeMode.AUTO
    }

    /** v1.0.71 ⑧：播放器核心归一化——与 normalizeDecodeMode 同款：
     * 存量/脏值（null、空串、非法名字）一律回落到自动；写侧
     * setPlayEngineMode 只写枚举名，读盘侧也经这里归一化，双保险。 */
    fun normalizeEngineMode(raw: String?): EngineMode = try {
        if (raw.isNullOrBlank()) EngineMode.AUTO else EngineMode.valueOf(raw)
    } catch (_: Exception) {
        EngineMode.AUTO
    }

    /** v1.0.81：后台播放档位归一化——与 normalizeEngineMode 同款：
     * 存量/脏值（null、空串、非法名字）一律回落到默认后台音频；写侧
     * setBackgroundMode 只写枚举名，读盘侧也经这里归一化，双保险。 */
    fun normalizeBackgroundMode(raw: String?): BackgroundMode = try {
        if (raw.isNullOrBlank()) BackgroundMode.AUDIO else BackgroundMode.valueOf(raw)
    } catch (_: Exception) {
        BackgroundMode.AUDIO
    }

    /** 阶段 3：自动播放下一集（默认开）。 */
    private val _playAutoNext = MutableStateFlow(true)
    val playAutoNext: StateFlow<Boolean> = _playAutoNext.asStateFlow()

    /** v1.0.77：自动换线路/换源（TVBoxOS HawkConfig.AUTO_SWITCH_LINE 同款，默认开）——
     * 关了自动换线/换源都不走（嗅探直链重试与换播放器一步不受影响）；手动换线不受影响。 */
    private val _playAutoSwitchLine = MutableStateFlow(true)
    val playAutoSwitchLine: StateFlow<Boolean> = _playAutoSwitchLine.asStateFlow()

    /** 阶段 3：记住播放进度（默认开；关了则不存断点、不续播）。 */
    private val _playRememberProgress = MutableStateFlow(true)
    val playRememberProgress: StateFlow<Boolean> = _playRememberProgress.asStateFlow()

    /** 阶段 3：跳过片头/片尾秒数（默认 90 秒；0 = 不显示跳过按钮）。 */
    private val _playSkipSeconds = MutableStateFlow(90)
    val playSkipSeconds: StateFlow<Int> = _playSkipSeconds.asStateFlow()

    /** v1.0.71 ⑦：解码方式（默认自动；非法存值读盘时归一化回自动，
     * 见 normalizeDecodeMode）。 */
    private val _playDecodeMode = MutableStateFlow(DecodeMode.AUTO)
    val playDecodeMode: StateFlow<DecodeMode> = _playDecodeMode.asStateFlow()

    /** v1.0.71 ⑧：播放器核心（默认自动；非法存值读盘时归一化回自动，
     * 见 normalizeEngineMode）。 */
    private val _playEngineMode = MutableStateFlow(EngineMode.AUTO)
    val playEngineMode: StateFlow<EngineMode> = _playEngineMode.asStateFlow()

    /** v1.0.81：后台播放档位（默认后台音频，不是画中画；非法存值读盘
     * 时归一化回后台音频，见 normalizeBackgroundMode）。 */
    private val _backgroundMode = MutableStateFlow(BackgroundMode.AUDIO)
    val backgroundMode: StateFlow<BackgroundMode> = _backgroundMode.asStateFlow()

    private val _jsEnabled = MutableStateFlow(false)
    val jsEnabled: StateFlow<Boolean> = _jsEnabled.asStateFlow()

    // v1.0.61：Python 蜘蛛开关（默认开）。
    private val _pyEnabled = MutableStateFlow(true)
    val pyEnabled: StateFlow<Boolean> = _pyEnabled.asStateFlow()

    // v1.0.103：猫爪 Node 蜘蛛开关（默认开；关时不启动 Node 进程）。
    private val _nodeEnabled = MutableStateFlow(true)
    val nodeEnabled: StateFlow<Boolean> = _nodeEnabled.asStateFlow()

    private val _thunderEnabled = MutableStateFlow(true)
    val thunderEnabled: StateFlow<Boolean> = _thunderEnabled.asStateFlow()
    private val _moduleAutoCheck = MutableStateFlow(false)
    val moduleAutoCheck: StateFlow<Boolean> = _moduleAutoCheck.asStateFlow()
    private val _upstreamUrls = MutableStateFlow<Map<String, String>>(emptyMap())
    val upstreamUrls: StateFlow<Map<String, String>> = _upstreamUrls.asStateFlow()

    // v1.0.71 S4：慢 DNS 竞速 DoH 开关（默认开）。
    private val _dohRaceEnabled = MutableStateFlow(true)
    val dohRaceEnabled: StateFlow<Boolean> = _dohRaceEnabled.asStateFlow()

    // v1.0.80：DoH 服务商选择（默认阿里；AppSettings 唯一写盘处，
    // AppDns.dohProvider 与它同步）。
    private val _dohProvider = MutableStateFlow(AppDns.DohProvider.ALIDNS)
    val dohProvider: StateFlow<AppDns.DohProvider> = _dohProvider.asStateFlow()

    // v1.0.47 P2-11：init 防重入的双重检查锁——以前 `if (dataStore != null)
    // return` + 随后赋值两步之间无锁，并发调会起两个收集器。
    private val initLock = Any()

    fun init(ctx: Context) {
        // v1.0.43 P2-22：防重复订阅——init 调两次以前会起两个收集器同时
        // 写 StateFlow；已初始化直接返回。
        val ds = synchronized(initLock) {
            if (dataStore != null) return
            ctx.applicationContext.settingsDataStore.also { dataStore = it }
        }
        // v1.0.101：先放行串行队列里等着的写（init 前 setter），
        // 再等队列排空才启动 collect——collect 首帧读到的就是
        // 补写后的值，不覆盖内存新值。排空标记任务排在所有已
        // 入队写之后（FIFO），await 它即等全部补写落盘。
        dataStoreReady.complete(ds)
        scope.launch {
            try {
                persistScope.async { }.await()
            } catch (_: Exception) {
            }
            // v1.0.47 P2-11：collect 外包 try/catch + 重试一次——DataStore
            // 文件损坏时 collect 抛错，旧写法是 launch 的子协程直接结束，
            // 此后设置永久停在缺省值、无任何提示；现在记一条 log、重新
            // collect 一次（corruptionHandler 兜底后这里一般走不到，
            // 属于第二道防线）。注意不要用 flow.catch { emit(..) }——
            // emit 后流直接完成，后续设置更新就收不到了。
            var attempt = 0
            while (attempt < 2) {
                try {
                    ds.data.collect { prefs ->
                val mode = try {
                    ThemeMode.valueOf(prefs[KEY_THEME_MODE] ?: ThemeMode.SYSTEM.name)
                } catch (_: Exception) {
                    ThemeMode.SYSTEM
                }
                _themeMode.value = mode
                _uiScale.value = (prefs[KEY_UI_SCALE] ?: 1.0f).coerceIn(0.9f, 1.3f)
                _playSpeed.value = (prefs[KEY_PLAY_SPEED] ?: 1.0f).coerceIn(0.5f, 3.0f)
                _playAspect.value = normalizeAspect(prefs[KEY_PLAY_ASPECT] ?: "原始尺寸")
                _playAutoNext.value = prefs[KEY_PLAY_AUTO_NEXT] ?: true
                _playAutoSwitchLine.value = prefs[KEY_PLAY_AUTO_SWITCH_LINE] ?: true
                _playRememberProgress.value = prefs[KEY_PLAY_REMEMBER] ?: true
                _playSkipSeconds.value = (prefs[KEY_PLAY_SKIP] ?: 90).coerceIn(0, 300)
                // v1.0.71 ⑦：解码方式读盘即归一化（非法存值回自动）。
                _playDecodeMode.value = normalizeDecodeMode(prefs[KEY_PLAY_DECODE_MODE])
                // v1.0.71 ⑧：播放器核心读盘即归一化（非法存值回自动）。
                _playEngineMode.value = normalizeEngineMode(prefs[KEY_PLAY_ENGINE_MODE])
                // v1.0.81：后台播放档位读盘即归一化（非法存值回后台音频）。
                _backgroundMode.value = normalizeBackgroundMode(prefs[KEY_BACKGROUND_MODE])
                _jsEnabled.value = prefs[KEY_JS_ENABLED] ?: false
                _pyEnabled.value = prefs[KEY_PY_ENABLED] ?: true
                _nodeEnabled.value = prefs[KEY_NODE_ENABLED] ?: true
                _thunderEnabled.value = prefs[KEY_THUNDER_ENABLED] ?: true
                _moduleAutoCheck.value = prefs[KEY_MODULE_AUTO_CHECK] ?: false
                _upstreamUrls.value = (prefs[KEY_UPSTREAM_URLS] ?: "").lines()
                    .mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 } }
                    .associate { it[0] to it[1] }
                // v1.0.71 S4：竞速开关读盘后同步给 AppDns.lookup 用（lookup
                // 只读 AppDns.dohRaceEnabled，不直接读这里）。
                _dohRaceEnabled.value = prefs[KEY_DOH_RACE] ?: true
                AppDns.dohRaceEnabled = _dohRaceEnabled.value
                // v1.0.80：服务商读盘即归一化（未知存值回阿里），同步给
                // AppDns.lookupViaDoh 用。
                _dohProvider.value = AppDns.DohProvider.fromId(prefs[KEY_DOH_PROVIDER])
                AppDns.dohProvider = _dohProvider.value
                    }
                    break
                } catch (e: Exception) {
                    // 取消不吞：协程取消必须原样抛出，否则 scope 取消后
                    // 这里还会再 collect 一次。
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    attempt++
                    Log.w("AppSettings", "settings collect failed (attempt $attempt): ${e.message}")
                    if (attempt >= 2) break
                }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        persistEdit { it[KEY_THEME_MODE] = mode.name }
    }

    fun setUiScale(scale: Float) {
        val v = scale.coerceIn(0.9f, 1.3f)
        _uiScale.value = v
        persistEdit { it[KEY_UI_SCALE] = v }
    }

    fun setPlaySpeed(speed: Float) {
        val v = speed.coerceIn(0.5f, 3.0f)
        _playSpeed.value = v
        persistEdit { it[KEY_PLAY_SPEED] = v }
    }

    fun setPlayAspect(aspect: String) {
        // v1052 part5 P2-12：写侧同样归一化——以前只读侧归一化，脏值
        //（旧名“裁剪铺满”/“9:16”）会永久留在 DataStore 里。
        val v = normalizeAspect(aspect)
        _playAspect.value = v
        persistEdit { it[KEY_PLAY_ASPECT] = v }
    }

    fun setPlayAutoNext(enabled: Boolean) {
        _playAutoNext.value = enabled
        persistEdit { it[KEY_PLAY_AUTO_NEXT] = enabled }
    }

    fun setPlayAutoSwitchLine(enabled: Boolean) {
        _playAutoSwitchLine.value = enabled
        persistEdit { it[KEY_PLAY_AUTO_SWITCH_LINE] = enabled }
    }

    fun setPlayRememberProgress(enabled: Boolean) {
        _playRememberProgress.value = enabled
        persistEdit { it[KEY_PLAY_REMEMBER] = enabled }
    }

    fun setPlaySkipSeconds(seconds: Int) {
        val v = seconds.coerceIn(0, 300)
        _playSkipSeconds.value = v
        persistEdit { it[KEY_PLAY_SKIP] = v }
    }

    fun setJsEnabled(enabled: Boolean) {
        _jsEnabled.value = enabled
        persistEdit { it[KEY_JS_ENABLED] = enabled }
    }

    // v1.0.61：Python 蜘蛛开关（默认开；关时 Store.spiderFor 的 py 分支
    // 直接拦下，不启动解释器、不加载 py 蜘蛛）。
    fun setPyEnabled(enabled: Boolean) {
        _pyEnabled.value = enabled
        persistEdit { it[KEY_PY_ENABLED] = enabled }
    }

    fun setNodeEnabled(enabled: Boolean) {
        _nodeEnabled.value = enabled
        persistEdit { it[KEY_NODE_ENABLED] = enabled }
    }

    fun setThunderEnabled(enabled: Boolean) {
        _thunderEnabled.value = enabled
        persistEdit { it[KEY_THUNDER_ENABLED] = enabled }
    }

    fun setModuleAutoCheck(enabled: Boolean) {
        _moduleAutoCheck.value = enabled
        persistEdit { it[KEY_MODULE_AUTO_CHECK] = enabled }
    }

    /** v1.0.116：上游地址校验（纯函数）——只认 http(s) 公网地址，
     * id 只认字母数字下划线连字符；备份还原的脏 upstream 不落库。 */
    internal fun validUpstream(id: String, url: String): Boolean {
        if (!id.matches(Regex("[A-Za-z0-9_-]{1,64}"))) return false
        val u = url.trim()
        return u.isEmpty() || PageParser.validRemoteUrl(u)
    }

    /** 每插件自定义上游地址；空串恢复内置默认。 */
    fun setUpstreamUrl(id: String, url: String) {
        if (!validUpstream(id, url)) return
        val next = _upstreamUrls.value.toMutableMap()
        if (url.isBlank()) next.remove(id) else next[id] = url.trim()
        _upstreamUrls.value = next
        persistEdit { it[KEY_UPSTREAM_URLS] = next.entries.joinToString("\n") { e -> "${e.key}=${e.value}" } }
    }

    // v1.0.71 S4：慢 DNS 竞速 DoH 开关（默认开）。内存值与 AppDns 的
    // lookup 开关同步改（init 前拨动也立即生效，不等 DataStore 回读）。
    fun setDohRaceEnabled(enabled: Boolean) {
        _dohRaceEnabled.value = enabled
        AppDns.dohRaceEnabled = enabled
        persistEdit { it[KEY_DOH_RACE] = enabled }
    }

    // v1.0.80：DoH 服务商选择。选了服务商即开竞速（与设置页“慢 DNS 并行
    // 查 DoH”开关是同一状态）；内存值与 AppDns.dohProvider 同步改，
    // init 前拨动也立即生效，不等 DataStore 回读。
    fun setDohProvider(provider: AppDns.DohProvider) {
        _dohProvider.value = provider
        AppDns.dohProvider = provider
        _dohRaceEnabled.value = true
        AppDns.dohRaceEnabled = true
        persistEdit {
            it[KEY_DOH_PROVIDER] = provider.id
            it[KEY_DOH_RACE] = true
        }
    }

    // v1.0.71 ⑦：解码方式（默认自动）。内存值立即改，播放器下一次
    // 选引擎/初始化解码器时读到新值；正在播的本集是否重建见
    // PlayerScreen（只有引擎种类翻转时才重建）。
    fun setPlayDecodeMode(mode: DecodeMode) {
        _playDecodeMode.value = mode
        persistEdit { it[KEY_PLAY_DECODE_MODE] = mode.name }
    }

    // v1.0.71 ⑧：播放器核心（默认自动）。内存值立即改，PlayerScreen
    // 的 useExoEngine 是 collectAsState 的纯派生值，改档后重算：
    // 引擎种类翻转（系统 ⇄ Exo）时 remember 重建引擎，同种引擎内
    // 改档（自动 ⇄ 系统档下的系统内核）不重建，下次起播才生效。
    fun setPlayEngineMode(mode: EngineMode) {
        _playEngineMode.value = mode
        persistEdit { it[KEY_PLAY_ENGINE_MODE] = mode.name }
    }

    // v1.0.81：后台播放档位（默认后台音频）。内存值立即改，PlayerScreen
    // 的离开路径（onLeaveHint、ON_PAUSE/ON_STOP 守卫、全屏返回）下次
    // 离开时读到新值；正在后台音频中改档不追溯已发生的离开。
    fun setBackgroundMode(mode: BackgroundMode) {
        _backgroundMode.value = mode
        persistEdit { it[KEY_BACKGROUND_MODE] = mode.name }
    }

    /** v1.0.101：备份用——全部设置打成 JSON 对象串（当前内存值）。 */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        o.put("theme_mode", _themeMode.value.name)
        o.put("ui_scale", _uiScale.value.toDouble())
        o.put("play_speed", _playSpeed.value.toDouble())
        o.put("play_aspect", _playAspect.value)
        o.put("play_auto_next", _playAutoNext.value)
        o.put("play_auto_switch_line", _playAutoSwitchLine.value)
        o.put("play_remember_progress", _playRememberProgress.value)
        o.put("play_skip_seconds", _playSkipSeconds.value)
        o.put("play_decode_mode", _playDecodeMode.value.name)
        o.put("play_engine_mode", _playEngineMode.value.name)
        o.put("background_mode", _backgroundMode.value.name)
        o.put("js_enabled", _jsEnabled.value)
        o.put("py_enabled", _pyEnabled.value)
        o.put("node_enabled", _nodeEnabled.value)
        o.put("thunder_enabled", _thunderEnabled.value)
        o.put("module_auto_check", _moduleAutoCheck.value)
        o.put("upstream_urls", _upstreamUrls.value.entries.joinToString("\n") { "${it.key}=${it.value}" })
        o.put("doh_race_enabled", _dohRaceEnabled.value)
        o.put("doh_provider", _dohProvider.value.id)
        return o.toString()
    }

    /** v1.0.101：备份还原用——逐项经 setter 应用（归一化 + 串行
     * 落盘同正常改设置）；缺项保持现状，脏值走各 setter 的归一化。
     * 返回实际应用的项数；JSON 坏返回 -1。 */
    fun applyJson(json: String): Int {
        val o = try {
            org.json.JSONObject(json)
        } catch (_: Exception) {
            return -1
        }
        var applied = 0
        fun has(k: String) = o.has(k) && !o.isNull(k)
        if (has("theme_mode")) {
            runCatching { ThemeMode.valueOf(o.optString("theme_mode")) }
                .getOrNull()?.let { setThemeMode(it); applied++ }
        }
        if (has("ui_scale")) {
            val v = o.optDouble("ui_scale", 1.0)
            if (v.isFinite()) { setUiScale(v.toFloat()); applied++ }
        }
        if (has("play_speed")) {
            val v = o.optDouble("play_speed", 1.0)
            if (v.isFinite()) { setPlaySpeed(v.toFloat()); applied++ }
        }
        if (has("play_aspect")) { setPlayAspect(o.optString("play_aspect")); applied++ }
        if (has("play_auto_next")) { setPlayAutoNext(o.optBoolean("play_auto_next", true)); applied++ }
        if (has("play_auto_switch_line")) {
            setPlayAutoSwitchLine(o.optBoolean("play_auto_switch_line", true)); applied++
        }
        if (has("play_remember_progress")) {
            setPlayRememberProgress(o.optBoolean("play_remember_progress", true)); applied++
        }
        if (has("play_skip_seconds")) { setPlaySkipSeconds(o.optInt("play_skip_seconds", 90)); applied++ }
        if (has("play_decode_mode")) {
            setPlayDecodeMode(normalizeDecodeMode(o.optString("play_decode_mode"))); applied++
        }
        if (has("play_engine_mode")) {
            setPlayEngineMode(normalizeEngineMode(o.optString("play_engine_mode"))); applied++
        }
        if (has("background_mode")) {
            setBackgroundMode(normalizeBackgroundMode(o.optString("background_mode"))); applied++
        }
        if (has("js_enabled")) { setJsEnabled(o.optBoolean("js_enabled", false)); applied++ }
        if (has("py_enabled")) { setPyEnabled(o.optBoolean("py_enabled", true)); applied++ }
        if (has("node_enabled")) { setNodeEnabled(o.optBoolean("node_enabled", true)); applied++ }
        if (has("thunder_enabled")) { setThunderEnabled(o.optBoolean("thunder_enabled", true)); applied++ }
        if (has("module_auto_check")) { setModuleAutoCheck(o.optBoolean("module_auto_check", false)); applied++ }
        if (has("upstream_urls")) {
            o.optString("upstream_urls").lines().forEach { l ->
                val kv = l.split("=", limit = 2)
                if (kv.size == 2 && validUpstream(kv[0].trim(), kv[1].trim())) {
                    setUpstreamUrl(kv[0].trim(), kv[1].trim())
                }
            }
            applied++
        }
        if (has("doh_provider")) {
            setDohProvider(AppDns.DohProvider.fromId(o.optString("doh_provider"))); applied++
        }
        // doh_race 在 provider 之后应用（选 provider 会开竞速，
        // 备份里明确关着的要以备份为准）。
        if (has("doh_race_enabled")) {
            setDohRaceEnabled(o.optBoolean("doh_race_enabled", true)); applied++
        }
        return applied
    }
}
