// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.MainActivity
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.ports.AppKindLookup
import dev.quantumbagel.autobahn.assistant.port.AppKind as KindOfApp
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.home.LaunchableApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Android's share sheet with one layout in it. */
object LayoutShareSheet {
    private const val DIRECTORY = "shared-layouts"

    /** Call on the main thread. The file stays in the app's cache until the next one is shared. */
    suspend fun open(context: Context, sharing: LayoutSharing, name: String) {
        val file = sharing.export(name) ?: return
        val uri = try {
            withContext(Dispatchers.IO) { write(context, file) }
        } catch (e: IOException) {
            Toast.makeText(context, R.string.profiles_io_problem, Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser reads the grant from here.
        send.clipData = ClipData.newRawUri(null, uri)
        val title = context.getString(R.string.layout_share_title, name)
        try {
            context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, R.string.profiles_io_problem, Toast.LENGTH_LONG).show()
        }
    }

    private fun write(context: Context, file: SharedFile): Uri {
        val directory = File(context.cacheDir, DIRECTORY)
        directory.listFiles()?.forEach(File::delete)
        directory.mkdirs()
        val target = File(directory, file.fileName)
        target.writeBytes(file.bytes)
        return FileProvider.getUriForFile(context, "${context.packageName}.shared", target)
    }
}

/**
 * Where another app hands a layout to Autobahn. Only this activity may read the file it was given, so it reads it (a
 * bounded amount) and leaves the rest to [LayoutSharing] and the Layouts page. It shows nothing itself.
 */
class LayoutImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharing = (application as AutobahnApplication).container.layoutSharing
        val uri = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) { uri?.let(::read) }
            sharing.open(bytes, fromOutside = true)
            startActivity(
                Intent(this@LayoutImportActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            )
            finish()
        }
    }

    /** Content from another app only: a path, or this app's own provider, would read what the sender may not. */
    private fun read(uri: Uri): ByteArray? {
        if (uri.scheme != "content" || uri.authority.orEmpty().startsWith(packageName)) return null
        return try {
            ProfileFiles.readCapped(contentResolver, uri, LayoutFileCodec.MAX_BYTES)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }
}

/** Maps and music, as the assistant tells them, too. */
class AndroidAppKinds(private val context: Context, private val launchable: LaunchableApps) : AppKinds {
    private val packages: PackageManager get() = context.packageManager
    private val location = Intent(Intent.ACTION_VIEW, "geo:0,0?q=0,0".toUri())

    override fun kindOf(packageName: String): AppKind? = kinds(listOf(packageName))[packageName]

    private fun kinds(packageNames: List<String>): Map<String, AppKind?> = AppKindLookup(packages).of(packageNames).mapValues { (_, kind) ->
        when (kind) {
            KindOfApp.MAPS -> AppKind.MAPS
            KindOfApp.MUSIC -> AppKind.MUSIC
            else -> null
        }
    }

    override fun apps(kind: AppKind): List<LaunchableApp> {
        val usual = if (kind == AppKind.MAPS) {
            packages.resolveActivity(location, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        } else null
        val all = launchable.list()
        val kinds = kinds(all.map { it.packageName })
        return all.filter { kinds[it.packageName] == kind }
            .sortedWith(compareBy({ it.packageName != usual }, { it.label.lowercase() }))
    }
}
