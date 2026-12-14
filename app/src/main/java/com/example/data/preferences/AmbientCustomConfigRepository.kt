package com.example.data.preferences

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Compact cache-backed persistence for Ambient Mode customization.
 * Stored inside [Context.getCacheDir] as minified JSON with short keys and quantized integers
 * so the entire layout + gesture profile typically occupies under 1 KB.
 */
object AmbientCustomConfigCodec {

    private const val FORMAT_VERSION = 1

    fun encodeCompactJson(config: AmbientCustomConfig): String {
        val root = JSONObject()
        root.put("v", FORMAT_VERSION)

        val els = JSONObject()
        AmbientElementId.entries.forEach { id ->
            val el = config.element(id).clamped()
            val item = JSONObject()
                .put("x", (el.xNorm * 1000f).roundToInt())
                .put("y", (el.yNorm * 1000f).roundToInt())
                .put("s", (el.scale * 100f).roundToInt())
                .put("b", if (el.visible) 1 else 0)
                .put("a1", el.primaryAction.code)
            if (el.secondaryAction != AmbientAction.NONE) {
                item.put("a2", el.secondaryAction.code)
            }
            els.put(id.code, item)
        }
        root.put("el", els)
        root.put("t1", if (config.autoTiltPromptEnabled) 1 else 0)
        root.put("t2", if (config.autoEnterOnLandscape) 1 else 0)
        root.put("t3", if (config.portraitDoubleTapEnter) 1 else 0)
        root.put("sn", config.gestureSensitivity.code)
        root.put("rm", config.ringMode.code)
        root.put("g0", config.headerDoubleTapAction.code)
        root.put("g1", config.headerSwipeDownAction.code)
        root.put("g2", config.discSwipeLeftAction.code)
        root.put("g3", config.discSwipeRightAction.code)
        root.put("g4", config.lyricsTapAction.code)
        root.put("tb", if (config.showTouchboxesInAmbient) 1 else 0)

        if (config.customGestures.isNotEmpty()) {
            val arr = JSONArray()
            config.customGestures.forEach { g ->
                val pts = JSONArray()
                g.points.forEach { p ->
                    pts.put(p.x.roundToInt().coerceIn(0, 100))
                    pts.put(p.y.roundToInt().coerceIn(0, 100))
                }
                val gj = JSONObject()
                    .put("i", g.id)
                    .put("n", g.name)
                    .put("a", g.action.code)
                    .put("b", if (g.enabled) 1 else 0)
                    .put("p", pts)
                arr.put(gj)
            }
            root.put("cg", arr)
        }
        return root.toString()
    }

    fun decodeCompactJson(raw: String): AmbientCustomConfig {
        if (raw.isBlank()) return AmbientCustomConfig()
        return runCatching {
            val root = JSONObject(raw)
            val defaults = AmbientCustomConfig.defaultElements().toMutableMap()
            val elsObj = root.optJSONObject("el")
            if (elsObj != null) {
                val keys = elsObj.keys()
                while (keys.hasNext()) {
                    val code = keys.next()
                    val elId = AmbientElementId.fromCode(code) ?: continue
                    val item = elsObj.optJSONObject(code) ?: continue
                    val def = defaults.getValue(elId)
                    defaults[elId] = AmbientElementConfig(
                        xNorm = (item.optInt("x", (def.xNorm * 1000f).roundToInt()) / 1000f),
                        yNorm = (item.optInt("y", (def.yNorm * 1000f).roundToInt()) / 1000f),
                        scale = (item.optInt("s", (def.scale * 100f).roundToInt()) / 100f),
                        visible = item.optInt("b", if (def.visible) 1 else 0) != 0,
                        primaryAction = if (item.has("a1")) {
                            AmbientAction.fromCode(item.optString("a1", def.primaryAction.code))
                        } else {
                            def.primaryAction
                        },
                        secondaryAction = if (item.has("a2")) {
                            AmbientAction.fromCode(item.optString("a2", def.secondaryAction.code))
                        } else {
                            def.secondaryAction
                        }
                    ).clamped()
                }
            }

            val gestures = mutableListOf<AmbientCustomGesture>()
            val cgArr = root.optJSONArray("cg")
            if (cgArr != null) {
                for (i in 0 until cgArr.length()) {
                    val gj = cgArr.optJSONObject(i) ?: continue
                    val ptsArr = gj.optJSONArray("p") ?: continue
                    val pts = mutableListOf<AmbientPoint>()
                    var j = 0
                    while (j + 1 < ptsArr.length()) {
                        pts.add(
                            AmbientPoint(
                                x = ptsArr.optInt(j, 0).toFloat().coerceIn(0f, 100f),
                                y = ptsArr.optInt(j + 1, 0).toFloat().coerceIn(0f, 100f)
                            )
                        )
                        j += 2
                    }
                    if (pts.size >= 4) {
                        gestures.add(
                            AmbientCustomGesture(
                                id = gj.optString("i", "g_$i"),
                                name = gj.optString("n", "Gesto ${i + 1}"),
                                action = AmbientAction.fromCode(gj.optString("a", AmbientAction.PLAY_PAUSE.code)),
                                points = pts,
                                enabled = gj.optInt("b", 1) != 0
                            )
                        )
                    }
                }
            }

            AmbientCustomConfig(
                elements = defaults,
                autoTiltPromptEnabled = root.optInt("t1", 1) != 0,
                autoEnterOnLandscape = root.optInt("t2", 0) != 0,
                portraitDoubleTapEnter = root.optInt("t3", 1) != 0,
                gestureSensitivity = AmbientGestureSensitivity.fromCode(root.optString("sn", "n")),
                ringMode = AmbientRingMode.fromCode(root.optString("rm", "sk")),
                headerDoubleTapAction = AmbientAction.fromCode(root.optString("g0", AmbientAction.TOGGLE_EQ.code)),
                headerSwipeDownAction = AmbientAction.fromCode(root.optString("g1", AmbientAction.TOGGLE_EQ.code)),
                discSwipeLeftAction = AmbientAction.fromCode(root.optString("g2", AmbientAction.NEXT_TRACK.code)),
                discSwipeRightAction = AmbientAction.fromCode(root.optString("g3", AmbientAction.PREV_TRACK.code)),
                lyricsTapAction = AmbientAction.fromCode(root.optString("g4", AmbientAction.TOGGLE_LYRICS.code)),
                showTouchboxesInAmbient = root.optInt("tb", 0) != 0,
                customGestures = gestures
            )
        }.getOrDefault(AmbientCustomConfig())
    }
}

class AmbientCustomConfigRepository(context: Context) {

    private val cacheFile = File(context.applicationContext.cacheDir, CACHE_FILE_NAME)

    private val _state: MutableStateFlow<AmbientCustomConfig>
    val state: StateFlow<AmbientCustomConfig>

    private val _cacheSizeBytes: MutableStateFlow<Int>
    val cacheSizeBytes: StateFlow<Int>

    init {
        val loaded = readFromCache()
        _state = MutableStateFlow(loaded)
        state = _state.asStateFlow()
        _cacheSizeBytes = MutableStateFlow(
            if (cacheFile.exists()) cacheFile.length().toInt() else AmbientCustomConfigCodec.encodeCompactJson(loaded).toByteArray(Charsets.UTF_8).size
        )
        cacheSizeBytes = _cacheSizeBytes.asStateFlow()
    }

    fun current(): AmbientCustomConfig = _state.value

    fun update(transform: (AmbientCustomConfig) -> AmbientCustomConfig): AmbientCustomConfig {
        val next = transform(_state.value)
        _state.value = next
        writeToCache(next)
        return next
    }

    fun updateElementPosition(id: AmbientElementId, xNorm: Float, yNorm: Float): AmbientCustomConfig =
        update { cfg ->
            cfg.withUpdatedElement(id) { el -> el.copy(xNorm = xNorm, yNorm = yNorm) }
        }

    fun updateElementConfig(
        id: AmbientElementId,
        transform: (AmbientElementConfig) -> AmbientElementConfig
    ): AmbientCustomConfig = update { cfg -> cfg.withUpdatedElement(id, transform) }

    fun addCustomGesture(
        name: String,
        action: AmbientAction,
        normalizedPoints: List<AmbientPoint>
    ): AmbientCustomConfig {
        val cleanName = name.trim().ifBlank { "Gesto ${_state.value.customGestures.size + 1}" }.take(28)
        val gesture = AmbientCustomGesture(
            id = UUID.randomUUID().toString().take(8),
            name = cleanName,
            action = action,
            points = normalizedPoints,
            enabled = true
        )
        return update { cfg ->
            cfg.copy(customGestures = (cfg.customGestures + gesture).takeLast(MAX_CUSTOM_GESTURES))
        }
    }

    fun toggleCustomGesture(id: String, enabled: Boolean): AmbientCustomConfig = update { cfg ->
        cfg.copy(
            customGestures = cfg.customGestures.map { g ->
                if (g.id == id) g.copy(enabled = enabled) else g
            }
        )
    }

    fun deleteCustomGesture(id: String): AmbientCustomConfig = update { cfg ->
        cfg.copy(customGestures = cfg.customGestures.filterNot { it.id == id })
    }

    fun resetToDefaults(): AmbientCustomConfig {
        val def = AmbientCustomConfig()
        _state.value = def
        writeToCache(def)
        return def
    }

    private fun readFromCache(): AmbientCustomConfig {
        return runCatching {
            if (!cacheFile.exists()) return AmbientCustomConfig()
            val text = cacheFile.readText(Charsets.UTF_8)
            AmbientCustomConfigCodec.decodeCompactJson(text)
        }.getOrDefault(AmbientCustomConfig())
    }

    private fun writeToCache(config: AmbientCustomConfig) {
        runCatching {
            val json = AmbientCustomConfigCodec.encodeCompactJson(config)
            cacheFile.parentFile?.mkdirs()
            cacheFile.writeText(json, Charsets.UTF_8)
            _cacheSizeBytes.value = json.toByteArray(Charsets.UTF_8).size
        }
    }

    companion object {
        const val CACHE_FILE_NAME = "vixy_amb_cfg.min.json"
        const val MAX_CUSTOM_GESTURES = 16
    }
}
