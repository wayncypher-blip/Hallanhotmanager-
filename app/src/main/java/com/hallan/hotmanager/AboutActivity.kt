package com.hallan.hotmanager

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** About the app / developer and contact links. Edit the constants below to change the text. */
class AboutActivity : BaseActivity() {
    private companion object {
        const val DEV_NAME = "Musa Wayn"
        const val BRAND = "Wayncypher"
        const val LOCATION = "Mbale, Uganda"
        const val ABOUT_ME = "Hi, I'm Musa Wayn, the developer behind Wayncypher in Mbale, Uganda. I build Hallan Hot Manager to give you a fast, private " +
            "file manager with USB/OTG support, a media player and a private BABY BOX (PIN or pattern). Questions, bug reports and ideas are always welcome: " +
            "reach me on any of the channels below."
        const val EMAIL = "wayncypher@gmail.com"
        const val WHATSAPP_NUMBER = "+256781838308"
        const val WHATSAPP_CHANNEL = "https://whatsapp.com/channel/0029Vb9rCUY5Ejy3R0juxQ1r"
        const val BASE_NAME = "Kila Road Tec"
        const val WEBSITE = "https://wayncypher.infinityfreeapp.com"
        const val TELEGRAM = "https://t.me/wayncyphertec"
        const val FACEBOOK_NAME = "Musa Wayn"
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val t = Th.cur
        val root = newRoot("About & Contact")
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(U.dp(context, 16), U.dp(context, 12), U.dp(context, 16), U.dp(context, 28))
        }
        root.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(col) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        when (intent.getStringExtra("open_section")) {
            "licenses" -> showLicenses()
            "privacy" -> showPrivacyPolicy()
        }

        // header
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        col.addView(ImageView(this).apply { setImageResource(R.mipmap.ic_launcher) },
            LinearLayout.LayoutParams(U.dp(this, 84), U.dp(this, 84)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = U.dp(this@AboutActivity, 8) })
        col.addView(U.text(this, "Hallan Hot Manager", 22f).apply { gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); setPadding(0, U.dp(context, 10), 0, 0) })
        col.addView(U.text(this, "Version $version  \u00b7  by $BRAND", 13f, t.sub).apply { gravity = Gravity.CENTER })

        // about me
        col.addView(U.eyebrow(this, "About the Developer", t.accent).apply { setPadding(U.dp(context, 4), U.dp(context, 22), 0, U.dp(context, 8)) })
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = U.cardBg(context, t.surface, 18)
            setPadding(U.dp(context, 16), U.dp(context, 14), U.dp(context, 16), U.dp(context, 14))
            addView(U.text(context, DEV_NAME, 17f).apply { setTypeface(typeface, Typeface.BOLD) })
            addView(U.text(context, "Developer \u00b7 $BRAND \u00b7 $BASE_NAME \u00b7 $LOCATION", 12f, t.sub).apply { setPadding(0, U.dp(context, 2), 0, U.dp(context, 8)) })
            addView(U.text(context, ABOUT_ME, 14f))
        })

        // contact
        col.addView(U.eyebrow(this, "Direct Contact & Channels", t.accent).apply { setPadding(U.dp(context, 4), U.dp(context, 22), 0, U.dp(context, 8)) })
        contact(col, "mail", 0xFFEA4335.toInt(), "Email", EMAIL, EMAIL) {
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$EMAIL")).putExtra(Intent.EXTRA_SUBJECT, "Hallan Hot Manager")
        }
        contact(col, "chat", 0xFF25D366.toInt(), "WhatsApp", WHATSAPP_NUMBER, WHATSAPP_NUMBER) {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + WHATSAPP_NUMBER.filter { it.isDigit() }))
        }
        contact(col, "channel", 0xFF128C7E.toInt(), "WhatsApp Channel", "Follow $BRAND updates", WHATSAPP_CHANNEL) { Intent(Intent.ACTION_VIEW, Uri.parse(WHATSAPP_CHANNEL)) }
        contact(col, "globe", 0xFF42A5F5.toInt(), "Website", WEBSITE.removePrefix("https://"), WEBSITE) { Intent(Intent.ACTION_VIEW, Uri.parse(WEBSITE)) }
        contact(col, "send", 0xFF29B6F6.toInt(), "Telegram", "t.me/wayncyphertec", TELEGRAM) { Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM)) }
        contact(col, "users", 0xFF1877F2.toInt(), "Facebook", FACEBOOK_NAME, FACEBOOK_NAME) {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/search/top?q=" + Uri.encode(FACEBOOK_NAME)))
        }
        contact(col, "pin", 0xFFFFA726.toInt(), "Location", BASE_NAME, BASE_NAME) {
            Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("$BASE_NAME, $LOCATION")))
        }
        col.addView(U.eyebrow(this, "Legal & Open-Source Notices", t.accent).apply { setPadding(U.dp(context, 4), U.dp(context, 22), 0, U.dp(context, 8)) })
        contact(col, "doc", 0xFF5C6BC0.toInt(), "Open-Source Licenses", "Media3, Commons Compress, Zip4j, Junrar, JSch, ZXing & Fonts", "Open-Source Licenses") {
            showLicenses(); Intent()
        }
        contact(col, "info", 0xFF26A69A.toInt(), "Privacy Policy", "On-device files, BABY BOX vault & AdMob disclosure", WEBSITE) {
            showPrivacyPolicy(); Intent()
        }
        col.addView(U.eyebrow(this, "Typography Credits", t.accent).apply { setPadding(U.dp(context, 4), U.dp(context, 22), 0, U.dp(context, 8)) })
        col.addView(U.text(this, "Inter (Rasmus Andersson), Space Grotesk (Florian Karsten), and JetBrains Mono (JetBrains) are licensed under the SIL Open Font License 1.1.", 12f, t.sub).apply {
            background = U.cardBg(context, t.surface, 16); setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12))
        })
        col.addView(U.text(this, "Tap to launch \u00b7 Long-press to copy", 12f, t.sub).apply { gravity = Gravity.CENTER; setPadding(0, U.dp(context, 14), 0, 0) })
    }

    private fun contact(col: LinearLayout, icon: String, color: Int, label: String, value: String, copy: String, intent: () -> Intent) {
        val t = Th.cur
        col.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = U.ripple(context, U.round(context, t.surface, 16), (t.accent and 0xFFFFFF) or 0x33000000)
            setPadding(U.dp(context, 14), U.dp(context, 12), U.dp(context, 14), U.dp(context, 12)); Anim.press(this, 0.98f)
            addView(U.iconTile(context, icon, color, 42, 13), LinearLayout.LayoutParams(U.dp(context, 42), U.dp(context, 42)).apply { rightMargin = U.dp(context, 12) })
            val c = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            c.addView(U.text(context, label, 12f, t.sub))
            c.addView(U.text(context, value, 15f).apply { setTypeface(typeface, Typeface.BOLD) })
            addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            addView(U.text(context, "\u203a", 22f, t.sub))
            setOnClickListener { val i = intent(); if (i.action != null || i.data != null || i.component != null) runCatching { startActivity(i) }.onFailure { toast("No app can open this") } }
            setOnLongClickListener {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, copy))
                toast("$label copied"); true
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = U.dp(this@AboutActivity, 8) })
    }

    private fun showLicenses() {
        val text = """
            Hallan Hot Manager uses the following open-source components:

            • AndroidX Core KTX & Media3 (ExoPlayer, Transformer, Effect, Session, UI)
              Apache License 2.0

            • Apache Commons Compress & Apache Commons Net
              Apache License 2.0

            • Zip4j (net.lingala.zip4j)
              Apache License 2.0

            • ZXing Core (com.google.zxing)
              Apache License 2.0

            • XZ for Java (org.tukaani:xz)
              Public Domain

            • JSch (com.github.mwiede:jsch)
              BSD-style License

            • Junrar (com.github.junrar)
              Freeware UnRAR License (extraction only)

            • Bundled Fonts: Inter, Space Grotesk, JetBrains Mono
              SIL Open Font License 1.1 (assets/fonts/LICENSE-*)
        """.trimIndent()
        android.app.AlertDialog.Builder(this).setTitle("Open-Source Licenses").setMessage(text).setPositiveButton("Close", null).show()
    }

    private fun showPrivacyPolicy() {
        val text = """
            • Local Storage & USB/OTG: All browsing, editing, and archive jobs happen strictly on your device. No file list or file contents are sent to any developer server.
            • MWC SHARE: Transfers run directly between devices over your local Wi-Fi/hotspot using plain HTTP.
            • BABY BOX: Stored in private app storage; PIN/pattern and recovery codes are stored only as salted hashes. Biometric checks are handled by Android.
            • Remote & Cloud: FTP/FTPS/SFTP passwords are encrypted via Android Keystore. Google Drive sign-in uses Google's official OAuth screen.
            • Advertising: Google AdMob SDK may use your Advertising ID and approximate IP location per your consent choice.

            Contact: $EMAIL · $WEBSITE
        """.trimIndent()
        android.app.AlertDialog.Builder(this)
            .setTitle("Privacy Policy")
            .setMessage(text)
            .setNeutralButton("Open Website") { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WEBSITE))) } }
            .setPositiveButton("Close", null)
            .show()
    }

}