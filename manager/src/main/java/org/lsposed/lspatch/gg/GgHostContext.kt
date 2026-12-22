package org.lsposed.lspatch.gg

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.view.LayoutInflater
import java.io.File

/**
 * Context wrapper hosting `assets/lspatch/gg.apk` inside `org.expirt.lspatch:gg`.
 *
 * <p>Deliberately preserves the real Android package name (`org.expirt.lspatch`),
 * real [android.content.pm.PackageManager], and real `Service` [android.view.WindowManager]
 * so `TYPE_APPLICATION_OVERLAY` passes Android's calling-UID checks natively, while isolating
 * GG's assets, resources, FixTheme, DexClassLoader, preferences, and working files.</p>
 */
class GgHostContext(
    base: Context,
    private val ggApkPath: String,
    private val ggAssets: AssetManager,
    private val ggResources: Resources,
    private val ggClassLoader: ClassLoader,
    private val ggThemeResId: Int,
) : ContextWrapper(base) {

    private var theme: Resources.Theme? = null
    private var inflater: LayoutInflater? = null
    private var ggFilesDir: File? = null
    private var ggCacheDir: File? = null

    override fun getAssets(): AssetManager = ggAssets

    override fun getResources(): Resources = ggResources

    override fun getTheme(): Resources.Theme {
        var t = theme
        if (t == null) {
            t = ggResources.newTheme()
            if (ggThemeResId != 0) {
                t.applyStyle(ggThemeResId, true)
            }
            theme = t
        }
        return t
    }

    override fun getClassLoader(): ClassLoader = ggClassLoader

    override fun getApplicationContext(): Context = this

    override fun getPackageCodePath(): String = ggApkPath

    override fun getPackageResourcePath(): String = ggApkPath

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        val safeName = if (name.isNullOrEmpty()) "gg_default" else "gg_$name"
        return super.getSharedPreferences(safeName, mode)
    }

    override fun getFilesDir(): File {
        var dir = ggFilesDir
        if (dir == null) {
            dir = File(super.getFilesDir(), "gg").apply { mkdirs() }
            ggFilesDir = dir
        }
        return dir
    }

    override fun getCacheDir(): File {
        var dir = ggCacheDir
        if (dir == null) {
            dir = File(super.getCacheDir(), "gg").apply { mkdirs() }
            ggCacheDir = dir
        }
        return dir
    }

    override fun getSystemService(name: String): Any? {
        if (LAYOUT_INFLATER_SERVICE == name) {
            var inf = inflater
            if (inf == null) {
                inf = LayoutInflater.from(baseContext).cloneInContext(this)
                inflater = inf
            }
            return inf
        }
        return super.getSystemService(name)
    }

    override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
        val cfgCtx = super.createConfigurationContext(overrideConfiguration)
        val cfgRes = Resources(ggAssets, ggResources.displayMetrics, cfgCtx.resources.configuration)
        return GgHostContext(cfgCtx, ggApkPath, ggAssets, cfgRes, ggClassLoader, ggThemeResId)
    }
}
