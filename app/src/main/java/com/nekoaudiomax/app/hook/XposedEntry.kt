package com.nekoaudiomax.app.hook

import android.content.ContentResolver
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class XposedEntry : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName
        val isAndroid = pkg == "android"
        val isXiaomi = isXiaomiPackage(pkg) || isXiaomiSystem(lpparam.classLoader)
        val isOplus = isOplusPackage(pkg) || isOplusSystem(lpparam.classLoader)

        if (isAndroid) {
            hookFramework(lpparam.classLoader, isXiaomi, isOplus)
        }
        if (isXiaomi && (pkg.contains("misound") || pkg.contains("audio") || pkg.contains("soundeffect") || pkg.contains("dolby") || isAndroid)) {
            XiaomiHooks.apply(lpparam.classLoader)
        }
        if (isOplus && (pkg.contains("audio") || pkg.contains("dolby") || pkg.contains("soundeffects") || pkg.contains("effectcenter") || pkg.contains("oplus") || isAndroid)) {
            OplusHooks.apply(lpparam.classLoader)
        }
    }

    private fun isXiaomiPackage(pkg: String) = pkg.startsWith("com.miui.misound") || pkg.contains("miui") || pkg.contains("xiaomi") || pkg.contains("dolby")
    private fun isOplusPackage(pkg: String) = pkg.startsWith("com.oplus") || pkg.startsWith("com.oppo") || pkg.startsWith("com.oneplus") || pkg.startsWith("com.coloros") || pkg.startsWith("com.realme")

    private fun isXiaomiSystem(cl: ClassLoader): Boolean = runCatching {
        XposedHelpers.findClass("miui.os.Build", cl)
        true
    }.getOrDefault(false)

    private fun isOplusSystem(cl: ClassLoader): Boolean = runCatching {
        XposedHelpers.findClass("com.oplus.content.OplusFeatureConfigManager", cl)
        true
    }.getOrDefault(false)

    private fun hookFramework(cl: ClassLoader, xiaomi: Boolean, oplus: Boolean) {
        try {
            // Enable Hi-Res preference & keep high sample-rate direct paths in AudioService/AudioSystem
            val amClass = XposedHelpers.findClass("android.media.AudioSystem", cl)
            XposedBridge.hookAllMethods(amClass, "getHiResSamplingRate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if ((param.result as? Int ?: 0) < 192000) param.result = 192000
                }
            })
            // Keep audio playback offload/direct preference enabled on Hi-Res content
            XposedBridge.log("[NekoAudioMax] Framework audio Hi-Res hooks installed (xiaomi=$xiaomi, oplus=$oplus)")
        } catch (t: Throwable) {
            XposedBridge.log("[NekoAudioMax] Framework hook partial skip: ${t.message}")
        }
    }

    object XiaomiHooks {
        fun apply(cl: ClassLoader) {
            // 1. MiSound Harman Kardon & Audio Visual feature switches
            val targets = listOf(
                "com.miui.misound.feature.FeatureUtils",
                "com.miui.misound.utils.FeatureUtils",
                "com.miui.misound.util.FeatureUtils",
                "miui.util.FeatureParser",
                "android.os.SystemProperties"
            )
            for (name in targets) {
                runCatching {
                    val c = XposedHelpers.findClass(name, cl)
                    XposedBridge.hookAllMethods(c, "isHarmanKardon", XC_MethodReplacement.returnConstant(true))
                    XposedBridge.hookAllMethods(c, "supportHarmanKardon", XC_MethodReplacement.returnConstant(true))
                    XposedBridge.hookAllMethods(c, "isSupportHarmanKardon", XC_MethodReplacement.returnConstant(true))
                    XposedBridge.hookAllMethods(c, "isAudioVisualSupported", XC_MethodReplacement.returnConstant(true))
                    XposedBridge.hookAllMethods(c, "supportAudioVisual", XC_MethodReplacement.returnConstant(true))
                    XposedBridge.hookAllMethods(c, "isHiResSupported", XC_MethodReplacement.returnConstant(true))
                }
            }
            // 2. SystemProperties hook for MIUI/Dolby audio feature flags
            runCatching {
                val sp = XposedHelpers.findClass("android.os.SystemProperties", cl)
                XposedBridge.hookAllMethods(sp, "getBoolean", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args[0] as? String ?: return
                        if (param.args.getOrNull(1) !is Boolean) return
                        if (key == "ro.vendor.audio.sfx.harmankardon" ||
                            key == "ro.vendor.audio.sfx.audiovisual" ||
                            key.startsWith("persist.vendor.audio.hifi") ||
                            key.startsWith("persist.vendor.audio.dolby") ||
                            key.startsWith("ro.vendor.audio.hi-res")) {
                            param.args[1] = true
                        }
                    }
                })
                XposedBridge.hookAllMethods(sp, "get", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val key = param.args.getOrNull(0) as? String ?: return
                        if (key.startsWith("ro.vendor.audio.sfx.") || key == "persist.vendor.audio.hifi.enable") {
                            param.result = "true"
                        }
                    }
                })
            }
            XposedBridge.log("[NekoAudioMax] Xiaomi MiSound / HarmanKardon / Hi-Res hooks active")
        }
    }

    object OplusHooks {
        fun apply(cl: ClassLoader) {
            runCatching {
                val featureCls = XposedHelpers.findClass("com.oplus.content.OplusFeatureConfigManager", cl)
                XposedBridge.hookAllMethods(featureCls, "hasFeature", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val feat = param.args.getOrNull(1) as? String ?: return
                        if (feat.contains("audio", ignoreCase = true) || feat.contains("dolby", ignoreCase = true) ||
                            feat.contains("oreal", ignoreCase = true) || feat.contains("hires", ignoreCase = true)) {
                            param.result = true
                        }
                    }
                })
            }
            runCatching {
                val sp = XposedHelpers.findClass("android.os.SystemProperties", cl)
                XposedBridge.hookAllMethods(sp, "getBoolean", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args[0] as? String ?: return
                        if (param.args.getOrNull(1) !is Boolean) return
                        if (key.contains("audiox", ignoreCase = true) || key.contains("spatializer", ignoreCase = true) ||
                            key.contains("dolbyds.enable", ignoreCase = true) || key.contains("audio.hires", ignoreCase = true)) {
                            param.args[1] = true
                        }
                    }
                })
            }
            XposedBridge.log("[NekoAudioMax] OPlus AudioX / OReality / Spatializer hooks active")
        }
    }
}
