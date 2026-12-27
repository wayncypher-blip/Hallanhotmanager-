package com.hallan.hotmanager

import android.content.Context
import android.net.VpnService
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Reflection bridge to embedded Xray/V2Ray core (`libv2ray.aar` from AndroidLibXrayLite).
 *
 * Compatible with ALL libv2ray.aar variants:
 *  - Calls go.Seq.setContext(applicationContext) via reflection
 *  - Supports 2-arg & 1-arg initCoreEnv / initV2Env
 *  - Supports 1-arg & 0-arg newCoreController
 *  - Supports 2-arg startLoop(config, Int/Long tunFd), 1-arg startLoop(config) + setTunFd,
 *    or 1-arg startLoop(config) falling back cleanly to Android 10+ HTTP Proxy VPN mode
 *    (so MWCvpn will NEVER throw the missing libtun2socks.so error).
 */
object MwcV2RayCoreBridge {

    enum class StartMode { TUN_AAR, HTTP_PROXY }

    private var activeController: Any? = null
    private var envInitialized = false

    fun isCorePresent(): Boolean = try {
        Class.forName("libv2ray.Libv2ray")
        true
    } catch (_: Throwable) {
        false
    }

    fun coreVersion(): String {
        if (!isCorePresent()) return "Core AAR not bundled (app/libs/libv2ray.aar)"
        return try {
            val cls = Class.forName("libv2ray.Libv2ray")
            val m = cls.methods.firstOrNull {
                (it.name == "checkVersionX" || it.name == "checkVersion") && it.parameterTypes.isEmpty()
            }
            val v = m?.invoke(null)?.toString()
            if (!v.isNullOrBlank()) "Xray-core $v" else "libv2ray ready"
        } catch (_: Throwable) {
            "libv2ray detected"
        }
    }

    @Synchronized
    fun ensureEnv(c: Context) {
        if (!isCorePresent()) return
        try {
            // Initialize gomobile Context
            runCatching {
                val seqCls = Class.forName("go.Seq")
                val setCtx = seqCls.methods.firstOrNull { it.name == "setContext" && it.parameterTypes.size == 1 }
                setCtx?.invoke(null, c.applicationContext)
            }
            if (envInitialized) return

            val cls = Class.forName("libv2ray.Libv2ray")
            val assetsDir = c.filesDir.absolutePath
            val methods = cls.methods
            val m2 = methods.firstOrNull {
                (it.name == "initCoreEnv" || it.name == "initV2Env") && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == String::class.java && it.parameterTypes[1] == String::class.java
            }
            val m1 = methods.firstOrNull {
                (it.name == "initCoreEnv" || it.name == "initV2Env") && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == String::class.java
            }
            when {
                m2 != null -> m2.invoke(null, assetsDir, "mwcvpn-key")
                m1 != null -> m1.invoke(null, assetsDir)
            }
            envInitialized = true
        } catch (e: Throwable) {
            val cause = (e as? InvocationTargetException)?.targetException?.message ?: e.message
            MwcVpnEngine.addLog("V2Ray Core", "ERROR", "initCoreEnv: $cause")
        }
    }

    @Synchronized
    fun startCore(
        vpnService: VpnService,
        configJson: String,
        tunFd: Int,
        onStatus: (String) -> Unit
    ): Result<StartMode> {
        if (!isCorePresent()) {
            return Result.failure(
                IllegalStateException(
                    "Place libv2ray.aar into app/libs/ and rebuild in Android Studio to enable built-in V2Ray core."
                )
            )
        }
        stopCore()
        ensureEnv(vpnService)

        val libCls = try {
            Class.forName("libv2ray.Libv2ray")
        } catch (e: Throwable) {
            return Result.failure(IllegalStateException(e.message ?: "Failed to load libv2ray"))
        }
        val cbCls = try {
            Class.forName("libv2ray.CoreCallbackHandler")
        } catch (_: Throwable) {
            try {
                Class.forName("libv2ray.V2RayVPNServiceSupportsSet")
            } catch (e: Throwable) {
                return Result.failure(IllegalStateException(e.message ?: "Callback interface missing in libv2ray"))
            }
        }

        val callback = Proxy.newProxyInstance(
            cbCls.classLoader,
            arrayOf(cbCls)
        ) { _, method, args ->
            when (method.name) {
                "protect" -> {
                    val fdNum = (args?.firstOrNull() as? Number)?.toInt() ?: -1
                    if (fdNum >= 0) runCatching { vpnService.protect(fdNum) }.getOrDefault(false)
                    else false
                }
                "onEmitStatus" -> {
                    val msg = args?.getOrNull(1)?.toString().orEmpty()
                    if (msg.isNotBlank()) onStatus(msg)
                    0L
                }
                "startup" -> {
                    onStatus("Xray-core startup complete")
                    0L
                }
                "shutdown" -> {
                    onStatus("Xray-core shutdown")
                    0L
                }
                "prepare" -> 0L
                "setup" -> 0L
                else -> defaultReturn(method.returnType)
            }
        }

        var currentJson = MwcV2RayConfig.normalizeOutboundShadowsocks(configJson)
        var lastError = "Failed to start V2Ray core"
        for (attempt in 0 until 4) {
            val res = launchCoreOnce(libCls, callback, currentJson, tunFd)
            if (res.isSuccess) return res
            lastError = res.exceptionOrNull()?.message ?: lastError
            stopCore()
            val adapted = MwcV2RayConfig.adaptConfigForCoreError(currentJson, lastError)
            if (adapted == null || adapted == currentJson) break
            onStatus("Auto-adapted config schema for installed Xray-core")
            currentJson = adapted
        }
        return Result.failure(IllegalStateException(lastError))
    }

    private fun launchCoreOnce(
        libCls: Class<*>,
        callback: Any,
        configJson: String,
        tunFd: Int
    ): Result<StartMode> {
        return try {
            val factory1 = libCls.methods.firstOrNull { it.name == "newCoreController" && it.parameterTypes.size == 1 }
            val factory0 = libCls.methods.firstOrNull { it.name == "newCoreController" && it.parameterTypes.isEmpty() }

            if (factory1 != null || factory0 != null) {
                val controller = if (factory1 != null) factory1.invoke(null, callback) else factory0!!.invoke(null)
                activeController = controller
                val ctrlCls = controller.javaClass

                val start2 = ctrlCls.methods.firstOrNull {
                    it.name == "startLoop" && it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == String::class.java &&
                        isIntOrLong(it.parameterTypes[1])
                }
                val start1 = ctrlCls.methods.firstOrNull {
                    it.name == "startLoop" && it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == String::class.java
                }
                when {
                    start2 != null -> {
                        start2.invoke(controller, configJson, castIntOrLong(start2.parameterTypes[1], tunFd))
                        Result.success(StartMode.TUN_AAR)
                    }
                    start1 != null -> {
                        start1.invoke(controller, configJson)
                        val fdSetter = ctrlCls.methods.firstOrNull {
                            it.name in setOf("setTunFd", "setTun", "setVpnFd", "setTunFD") &&
                                it.parameterTypes.size == 1 && isIntOrLong(it.parameterTypes[0])
                        }
                        if (fdSetter != null) {
                            fdSetter.invoke(controller, castIntOrLong(fdSetter.parameterTypes[0], tunFd))
                            Result.success(StartMode.TUN_AAR)
                        } else {
                            Result.success(StartMode.HTTP_PROXY)
                        }
                    }
                    else -> throw IllegalStateException("Compatible startLoop method not found on CoreController")
                }
            } else {
                val ptFactory = libCls.methods.firstOrNull {
                    it.name == "newV2RayPoint" && it.parameterTypes.isNotEmpty()
                } ?: throw IllegalStateException("No compatible factory in libv2ray.Libv2ray")

                val point = if (ptFactory.parameterTypes.size == 2) {
                    ptFactory.invoke(null, callback, false)
                } else {
                    ptFactory.invoke(null, callback)
                }
                activeController = point
                val ptCls = point.javaClass
                ptCls.methods.firstOrNull { it.name == "setConfigureFileContent" }?.invoke(point, configJson)
                ptCls.methods.firstOrNull { it.name == "runLoop" }?.invoke(point, false)
                Result.success(StartMode.HTTP_PROXY)
            }
        } catch (e: Throwable) {
            activeController = null
            val unwrapped = (e as? InvocationTargetException)?.targetException ?: e
            val cause = unwrapped.message ?: e.message ?: "Failed to start V2Ray core"
            Result.failure(IllegalStateException(cause))
        }
    }

    @Synchronized
    fun stopCore() {
        val ctrl = activeController ?: return
        activeController = null
        try {
            val stop = ctrl.javaClass.methods.firstOrNull {
                (it.name == "stopLoop" || it.name == "stop") && it.parameterTypes.isEmpty()
            }
            stop?.invoke(ctrl)
        } catch (_: Throwable) {
        }
    }

    fun isRunning(): Boolean {
        val ctrl = activeController ?: return false
        return try {
            val m = ctrl.javaClass.methods.firstOrNull {
                (it.name == "getIsRunning" || it.name == "isRunning") && it.parameterTypes.isEmpty()
            }
            (m?.invoke(ctrl) as? Boolean) == true
        } catch (_: Throwable) {
            false
        }
    }

    fun measureDelay(configJson: String): Long {
        if (!isCorePresent()) return -1L
        return try {
            val libCls = Class.forName("libv2ray.Libv2ray")
            val m = libCls.methods.firstOrNull {
                it.name == "measureOutboundDelay" && it.parameterTypes.size == 2
            }
            if (m != null) {
                (m.invoke(null, MwcV2RayConfig.normalizeOutboundShadowsocks(configJson), "https://www.gstatic.com/generate_204") as? Number)?.toLong() ?: -1L
            } else -1L
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun isIntOrLong(cls: Class<*>): Boolean =
        cls == Int::class.javaPrimitiveType ||
            cls == Long::class.javaPrimitiveType ||
            cls == java.lang.Integer::class.java ||
            cls == java.lang.Long::class.java

    private fun castIntOrLong(cls: Class<*>, value: Int): Any =
        if (cls == Long::class.javaPrimitiveType || cls == java.lang.Long::class.java) value.toLong()
        else value

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> false
        Long::class.javaPrimitiveType, java.lang.Long::class.java -> 0L
        Int::class.javaPrimitiveType, java.lang.Integer::class.java -> 0
        else -> null
    }
}
