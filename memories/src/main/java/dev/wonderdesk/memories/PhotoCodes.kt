package dev.wonderdesk.memories

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.PersistableBundle
import android.provider.ContactsContract
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import dev.wonderdesk.shared.ListRow
import dev.wonderdesk.shared.Panel
import dev.wonderdesk.shared.PanelDivider
import dev.wonderdesk.shared.WonderDialog
import dev.wonderdesk.shared.WonderIcons
import dev.wonderdesk.shared.launchSafely
import java.util.concurrent.TimeUnit

/** QR codes (and the square codes on tickets and parcels) in a photo, read on the phone by a reader that ships inside the app. */
object PhotoCodes {
    /**
     * [at] is the code's place as parts (0 to 1) of the picture. [label] says in a few words what is in it, [link] is set for web pages.
     * [go] is what the main button does, or null for plain text. [secret] is a password or key to copy on its own.
     */
    class Code(val raw: String, val at: Rect, val label: String, val kind: String, val action: String?, val icon: ImageVector, val link: Uri?, val secret: String?, val go: Intent?)

    /** Blocking. Reads the picture whole, then in four overlapping parts when nothing was found in a large one: a code can be small in a photo. */
    fun find(b: Bitmap): List<Code> {
        val reader = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE, Barcode.FORMAT_AZTEC, Barcode.FORMAT_DATA_MATRIX).build())
        try {
            fun read(part: Bitmap, dx: Int, dy: Int) = Tasks.await(reader.process(InputImage.fromBitmap(part, 0)), 20, TimeUnit.SECONDS).mapNotNull { q ->
                val r = q.boundingBox ?: return@mapNotNull null; val raw = q.rawValue ?: return@mapNotNull null
                code(q, raw, Rect((r.left + dx) / b.width.toFloat(), (r.top + dy) / b.height.toFloat(), (r.right + dx) / b.width.toFloat(), (r.bottom + dy) / b.height.toFloat())) }
            val whole = read(b, 0, 0)
            if (whole.isNotEmpty() || maxOf(b.width, b.height) < 1400) return whole
            val out = ArrayList<Code>(); val pw = (b.width * .56f).toInt(); val ph = (b.height * .56f).toInt()
            for (x in intArrayOf(0, b.width - pw)) for (y in intArrayOf(0, b.height - ph)) {
                val part = Bitmap.createBitmap(b, x, y, pw, ph)
                try { read(part, x, y).forEach { n -> if (out.none { it.raw == n.raw && it.at.overlaps(n.at) }) out += n } } finally { if (part !== b) part.recycle() }
            }
            return out
        } finally { reader.close() }
    }

    private fun view(s: String) = Intent(Intent.ACTION_VIEW, Uri.parse(s))
    private fun short(s: String, n: Int = 44) = s.replace(Regex("\\s+"), " ").trim().let { if (it.length > n) it.take(n - 1) + "…" else it }

    private fun code(q: Barcode, raw: String, at: Rect): Code {
        val wifi = q.wifi; val mail = q.email; val sms = q.sms; val geo = q.geoPoint; val who = q.contactInfo; val tel = q.phone
        val scheme = raw.substringBefore(':', "").lowercase()
        return when {
            (scheme == "http" || scheme == "https") && !Uri.parse(raw.trim()).host.isNullOrBlank() -> {
                val u = Uri.parse(raw.trim()).normalizeScheme()
                // The site it really goes to, never a name placed before an @ in the address.
                Code(raw, at, short(u.host!!.removePrefix("www.")), "Web page", "Open the page", WonderIcons.Language, u, null, Intent(Intent.ACTION_VIEW, u))
            }
            wifi != null && wifi.ssid != null -> Code(raw, at, short("Wi-Fi: ${wifi.ssid}"), "Wi-Fi network", if (Build.VERSION.SDK_INT >= 30) "Join this network" else "Open Wi-Fi settings", WonderIcons.Wifi, null, wifi.password?.takeIf { it.isNotEmpty() }, join(wifi))
            tel?.number != null -> Code(raw, at, short(tel.number!!), "Phone number", "Call", WonderIcons.Phone, null, null, Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", tel.number, null)))
            sms?.phoneNumber != null -> Code(raw, at, short("Message to ${sms.phoneNumber}"), "Text message", "Write the message", WonderIcons.Phone, null, null, Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", sms.phoneNumber, null)).putExtra("sms_body", sms.message))
            mail?.address != null -> Code(raw, at, short(mail.address!!), "Email address", "Write an email", WonderIcons.Language, null, null, Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", mail.address, null)).putExtra(Intent.EXTRA_SUBJECT, mail.subject).putExtra(Intent.EXTRA_TEXT, mail.body))
            geo != null -> Code(raw, at, "A place on the map", "Place", "Show on map", WonderIcons.LocationOn, null, null, view("geo:${geo.lat},${geo.lng}?q=${geo.lat},${geo.lng}"))
            who != null -> { val name = who.name?.formattedName.orEmpty().ifBlank { who.organization.orEmpty() }.ifBlank { "Contact" }
                Code(raw, at, short(name), "Contact", "Add to contacts", WonderIcons.Info, null, null, Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.RawContacts.CONTENT_TYPE)
                    .putExtra(ContactsContract.Intents.Insert.NAME, name).putExtra(ContactsContract.Intents.Insert.COMPANY, who.organization).putExtra(ContactsContract.Intents.Insert.JOB_TITLE, who.title)
                    .putExtra(ContactsContract.Intents.Insert.PHONE, who.phones.firstOrNull()?.number).putExtra(ContactsContract.Intents.Insert.SECONDARY_PHONE, who.phones.getOrNull(1)?.number)
                    .putExtra(ContactsContract.Intents.Insert.EMAIL, who.emails.firstOrNull()?.address)) }
            scheme == "otpauth" || scheme == "otpauth-migration" -> Code(raw, at, "Sign-in code key", "Two-factor key", "Add to an authenticator", WonderIcons.Lock, null, raw, view(raw))
            // Other apps' own links (payments, tickets). "intent" and "file" links could reach into apps, so those stay text.
            scheme.matches(Regex("[a-z][a-z0-9+.-]{1,20}")) && scheme !in setOf("intent", "file", "content", "javascript", "data", "android-app") && !raw.contains(' ') && !raw.contains('\n') -> Code(raw, at, short(raw), "Link for an app", "Open with an app", WonderIcons.OpenInNew, null, null, view(raw))
            else -> Code(raw, at, short(raw), "Text", null, WonderIcons.Info, null, null, null)
        }
    }

    private fun join(w: Barcode.WiFi): Intent {
        if (Build.VERSION.SDK_INT < 30) return Intent(Settings.ACTION_WIFI_SETTINGS)
        // Android shows its own question with the network's name before anything is saved. WEP networks can't be added this way.
        return runCatching {
            val n = WifiNetworkSuggestion.Builder().setSsid(w.ssid!!).apply { if (w.encryptionType == Barcode.WiFi.TYPE_WPA && !w.password.isNullOrEmpty()) setWpa2Passphrase(w.password!!) }.build()
            Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(n))
        }.getOrElse { Intent(Settings.ACTION_WIFI_SETTINGS) }
    }

    fun copy(c: Context, text: String, secret: Boolean) {
        val clip = ClipData.newPlainText("Code", text)
        if (secret) clip.description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
        c.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }
}

/** What is in a code, in full, and what can be done with it. */
@Composable
fun CodeDialog(q: PhotoCodes.Code, onDismiss: () -> Unit) {
    val context = LocalContext.current
    fun toast(s: String) = android.widget.Toast.makeText(context, s, android.widget.Toast.LENGTH_LONG).show()
    WonderDialog(onDismissRequest = onDismiss, title = { Text(q.kind) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SelectionContainer { Text(if (q.secret != null) q.label else q.raw.take(1500), style = MaterialTheme.typography.bodyMedium) }
            Panel {
                if (q.go != null) { ListRow(q.action ?: "Open", icon = q.icon, tint = Color(0xFF1E7FE8), onClick = { onDismiss(); context.launchSafely(q.go) { toast("No app on this phone can open this") } }); PanelDivider() }
                if (q.secret != null) { ListRow(if (q.kind == "Wi-Fi network") "Copy the password" else "Copy the key", icon = WonderIcons.Key, tint = Color(0xFFE39A12), onClick = { PhotoCodes.copy(context, q.secret, true); onDismiss() }) }
                else { ListRow("Copy", icon = WonderIcons.ContentCopy, tint = Color(0xFF2E9E44), onClick = { PhotoCodes.copy(context, q.raw, false); onDismiss() }); PanelDivider()
                    ListRow("Share", icon = WonderIcons.Share, tint = Color(0xFF8E44AD), onClick = { onDismiss(); context.launchSafely(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, q.raw), "Share")) { toast(it) } }) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}
