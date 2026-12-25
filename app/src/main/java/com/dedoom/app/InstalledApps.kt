package com.dedoom.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.compose.runtime.mutableIntStateOf

/** What an app install, update or removal changes. Plain Kotlin, unit-tested in InstalledAppsTest. */
object InstalledAppsCore {
    const val ADDED = "android.intent.action.PACKAGE_ADDED"
    const val REMOVED = "android.intent.action.PACKAGE_REMOVED"
    const val REPLACED = "android.intent.action.PACKAGE_REPLACED"
    const val CHANGED = "android.intent.action.PACKAGE_CHANGED"

    /**
     * Whether to read the app list again. An update sends "removed" and "added" first, marked [replacing],
     * then "replaced": only the last one counts, so the app never drops out of a list for a moment.
     */
    fun refresh(action: String?, pkg: String?, replacing: Boolean, own: String): Boolean = when {
        pkg.isNullOrBlank() || pkg == own -> false
        action == ADDED || action == REMOVED -> !replacing
        else -> action == REPLACED || action == CHANGED
    }

    /** [apps] whose name has [q] in it; only when no name does, those whose technical name has. Order kept. */
    fun <T> search(apps: List<T>, q: String, label: (T) -> String, pkg: (T) -> String): List<T> =
        apps.filter { label(it).contains(q, ignoreCase = true) }.ifEmpty { apps.filter { pkg(it).contains(q, ignoreCase = true) } }

    /** Icons are kept as "package@pixels": is [key] one of [pkg]'s? */
    fun iconOf(key: String, pkg: String): Boolean = key.substringBeforeLast('@') == pkg
}

/**
 * Watches for apps installed, updated or removed while de-doom runs. What was remembered about that app is
 * dropped and [version] goes up, so the open app lists load again in place (search and scroll stay).
 */
object InstalledApps {
    val version = mutableIntStateOf(0)
    private var watching = false

    /** Once per process: from the app's screens and from the guard, whichever starts first. Main thread. */
    fun watch(c: Context) {
        if (watching) return
        val app = c.applicationContext
        val f = IntentFilter().apply {
            addAction(InstalledAppsCore.ADDED)
            addAction(InstalledAppsCore.REMOVED)
            addAction(InstalledAppsCore.REPLACED)
            addAction(InstalledAppsCore.CHANGED)
            addDataScheme("package")
        }
        watching = runCatching {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, f)
        }.isSuccess
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val pkg = i.data?.schemeSpecificPart
            if (!InstalledAppsCore.refresh(i.action, pkg, i.getBooleanExtra(Intent.EXTRA_REPLACING, false), c.packageName)) return
            Locks.appChanged(pkg!!)
            forgetIcons(pkg)
            PartnerLocks.appsChanged()
            version.intValue++
        }
    }
}
