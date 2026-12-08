package com.potatomeet.app.ui.face

import android.content.Context
import android.content.Intent
import android.net.Uri

object PrivacyLinks {
    const val URL = "https://oranganman.site/privacy"

    fun open(context: Context) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(URL)))
    }
}
